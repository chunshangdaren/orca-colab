import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { login, openExternalUrl, resolveClientSecretPath, readJsonFile, writeJsonAtomic } from './oauth.mjs';
import { colab_panel_balance, colabRequest, normalizeShape, resolveWatcherPaths, runWatcher, publicRuntime } from './watcher.mjs';
import { DEFAULT_NTFY_EVENTS, sendNtfyNotification } from './ntfy.mjs';
import { runForward } from './forward.mjs';

const root = path.dirname(fileURLToPath(import.meta.url));
const page = fs.readFileSync(path.join(root,'ui.html'));
const inlineHash = tag => createHash('sha256').update(page.toString().split('<'+tag+'>')[1].split('</'+tag+'>')[0]).digest('base64');
const htmlScriptHash = inlineHash('script');
const htmlStyleHash = inlineHash('style');
const numeric = value => value != null && Number.isFinite(Number(value)) ? Number(value) : null;
const safeShape = (raw, accelerator) => {
  try { return normalizeShape(raw, accelerator); }
  catch { return accelerator === 'A100' ? 'SHAPE_HIGHMEM' : 'SHAPE_STANDARD'; }
};
export function sanitizeErrorMessage(err, fallback = 'Request failed.') {
  const raw = String(err?.message || '').replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g, '').trim();
  if (!raw || /-----BEGIN [A-Z ]*PRIVATE KEY/i.test(raw)) return fallback;
  const cleaned = raw
    .replace(/https?:\/\/\S+|wss?:\/\/\S+/gi, '[URL]')
    .replace(/\b(?:ya29\.[A-Za-z0-9._-]+|1\/\/[A-Za-z0-9._-]+|GOCSPX-[A-Za-z0-9._-]+|AIza[A-Za-z0-9._-]+)\b/g, '[REDACTED]')
    .replace(/\bBearer\s+\S+/gi, 'Bearer [REDACTED]')
    .replace(/\bAuthorization\s*:\s*\S+(?:\s+\S+)?/gi, 'Authorization: [REDACTED]')
    .replace(/\b(token|secret|password|passwd|api[_-]?key)\s*([:=])\s*\S+/gi, '$1$2[REDACTED]');
  return cleaned.slice(0, 500) || fallback;
}
const projectState = (state, active = false) => state && ({
  phase: state.phase, running: Boolean(active || state.running), active: Boolean(active), request_pending: Boolean(state.request_pending),
  round: numeric(state.round), attempts: numeric(state.total_attempts), next_request_at: numeric(state.next_request_at),
  runtime: state.acquired_runtime ? {name:state.acquired_runtime.name, accelerator:state.acquired_runtime.runtimeSpec?.accelerator} : null,
});
const legacyPending = state => state?.running && state.request_pending === undefined && ['primary','fallback','allocating'].includes(state.phase);
function parseWatchInput(input) {
  if (!Array.isArray(input.targets) || !input.targets.length || input.targets.length > 4) {
    throw new Error('Invalid GPU targets.');
  }
  const targets = input.targets.map(t => {
    if (!t || typeof t !== 'object' || !['G4','A100','L4','T4'].includes(t.accelerator) ||
        !Number.isInteger(t.attempts) || t.attempts < 1 || t.attempts > 20 ||
        (t.shape !== undefined && t.shape !== null && typeof t.shape !== 'string')) {
      throw new Error('Invalid GPU targets.');
    }
    return { accelerator: t.accelerator, shape: normalizeShape(t.shape, t.accelerator), attempts: t.attempts };
  });
  if (!Number.isInteger(input.interval) || input.interval < 15 || input.interval > 300 || !Number.isInteger(input.rounds) || input.rounds < 0) {
    throw new Error('Invalid watcher timing.');
  }
  return { targets, interval: input.interval, rounds: input.rounds };
}
function parseNtfyInput(input) {
  if (typeof input.server !== 'string' || typeof input.topic !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(input.topic)) {
    throw new Error('Invalid ntfy server or Topic.');
  }
  const url = new URL(input.server);
  if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) {
    throw new Error('Invalid ntfy URL.');
  }
  if (input.token && url.protocol !== 'https:') throw new Error('Use HTTPS with an ntfy token.');
  let events;
  if (input.events !== undefined) {
    if (!Array.isArray(input.events) || input.events.some(e => !DEFAULT_NTFY_EVENTS.includes(e))) {
      throw new Error('Invalid ntfy_events.');
    }
    events = [...new Set(input.events)];
  }
  return {
    ntfy_server: url.href,
    ntfy_topic: input.topic,
    ...(events !== undefined ? { ntfy_events: events } : {}),
    ...(input.token ? { ntfy_token: String(input.token) } : {}),
  };
}
async function body(req) {
  let text = '';
  for await (const chunk of req) {
    text += chunk;
    if (text.length > 65536) throw new Error('Request body too large.');
  }
  const value = JSON.parse(text || '{}');
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Expected JSON object.');
  return value;
}

export async function startUi({port=8787,noOpen=false,configPath}) {
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid port.');
  const token = randomBytes(16).toString('hex');
  const host = '127.0.0.1:'+port;
  const origin = 'http://'+host;
  const config = () => readJsonFile(configPath,{});
  let watcher, forward, oauth, deployment;
  let fingerprint;
  let forwardAddress = '';
  const listeners = new Set();
  const emit = (type,data) => {
    const line = 'event: '+type+'\ndata: '+JSON.stringify(data)+'\n\n';
    for (const res of listeners) if (!res.write(line)) { listeners.delete(res); res.end(); }
  };
  const update = patch => writeJsonAtomic(configPath,{...config(),...patch},{pretty:true});
  const getState = () => readJsonFile(resolveWatcherPaths(config()).statePath,null);
  let lastState;
  const tick = setInterval(() => {
    if (!listeners.size) { lastState=undefined; return; }
    try {
      const rawState = getState();
      const current = projectState(rawState, Boolean(watcher));
      if (legacyPending(rawState) && current) current.request_pending = true;
      const encoded = JSON.stringify(current);
      if (encoded !== lastState) { lastState=encoded; emit('watch',current); }
    } catch {}
  },1000);
  tick.unref();

  const routes = {
    async summary() {
      const [account,specs,runtimes,balance] = await Promise.allSettled([
        colabRequest('/v1beta/subscription'),colabRequest('/v1beta/runtimespecs'),colabRequest('/v1beta/runtimes'),colab_panel_balance(),
      ]);
      const raw = result => result.status === 'fulfilled' ? result.value : {};
      let state = getState();
      const local = projectState(state, Boolean(watcher));
      if (legacyPending(state) && local) local.request_pending = true;
      const opts = config();
      const eligibleSpecs = {};
      for (const item of raw(specs).runtimeSpecs || []) {
        const acc = item.key?.accelerator;
        if (!item.eligible || !['G4','A100','L4','T4'].includes(acc)) continue;
        const sh = String(item.key?.shape || '').replace(/^SHAPE_/, '');
        if (!eligibleSpecs[acc]) eligibleSpecs[acc] = [];
        if (sh && !eligibleSpecs[acc].includes(sh)) eligibleSpecs[acc].push(sh);
      }
      return { account:raw(account).tier ?? null, authorized:account.status==='fulfilled',
        cu:numeric(raw(balance).balance), rate:numeric(raw(balance).hourly_rate),
        eligible:Object.keys(eligibleSpecs), eligible_specs:eligibleSpecs,
        runtimes:(raw(runtimes).runtimes||[]).map(publicRuntime).map(rt=>({name:rt.name,accelerator:rt.runtimeSpec.accelerator})),
        local, forward:forwardAddress, vps:Boolean(opts.vps_fingerprint), settings:{
          ntfy_server:/^https?:\/\/[A-Za-z0-9.:[\]-]+\/?$/.test(opts.ntfy_server || '') ? opts.ntfy_server : '',
          ntfy_topic:opts.ntfy_topic || '',
          ntfy_events:Array.isArray(opts.ntfy_events) ? opts.ntfy_events.filter(e=>DEFAULT_NTFY_EVENTS.includes(e)) : DEFAULT_NTFY_EVENTS,
          targets:(opts.targets||[]).map(t=>({accelerator:t.accelerator,shape:safeShape(t.shape,t.accelerator),attempts:t.attempts})),
          interval_sec:opts.interval_sec ?? 30,max_rounds:opts.max_rounds ?? 0,
          vps_host:opts.vps_host || '',vps_port:opts.vps_port ?? 22,vps_user:opts.vps_user || 'root'
        }};
    },
    client(input) {
      if (typeof input.installed?.client_id !== 'string' || !input.installed.client_id.trim() ||
          typeof input.installed?.client_secret !== 'string' || !input.installed.client_secret.trim()) {
        throw new Error('Choose a Desktop OAuth client JSON with client_id and client_secret.');
      }
      writeJsonAtomic(resolveClientSecretPath(),{installed:input.installed}); return {};
    },
    login() {
      if (!oauth) oauth = login({openBrowser:true}).then(()=>emit('notice','Google 已授权'),err=>emit('notice','Google 登录失败：'+sanitizeErrorMessage(err,'登录失败或超时'))).finally(()=>{oauth=null;});
      return {};
    },
    'watch/save'(input) {
      const { targets, interval, rounds } = parseWatchInput(input);
      update({targets,interval_sec:interval,max_rounds:rounds});
      return { targets };
    },
    'watch/start'(input) {
      if (watcher) throw new Error('Local watcher already running.');
      const prior = getState();
      const ack = input.ack === true;
      if (!ack && (prior?.phase === 'unconfirmed' || prior?.request_pending || legacyPending(prior))) throw new Error('请先在 Colab 核对实例并确认解锁。');
      const { targets, interval, rounds } = parseWatchInput(input);
      update({targets,interval_sec:interval,max_rounds:rounds});
      watcher = new AbortController();
      runWatcher(config(),{signal:watcher.signal,ackUnconfirmed:ack})
        .then(result=>emit('watch',projectState(result.state,false)),()=>emit('notice','守候失败，请查看本机日志'))
        .finally(()=>{watcher=null;const s=getState();if(s)emit('watch',projectState(s,false));});
      return {};
    },
    'watch/stop'() { const active=Boolean(watcher); watcher?.abort(); return { stopping: active }; },
    async 'vps/probe'(input) {
      const {probeHost} = await import('./vps-deploy.mjs');
      const options = {host:input.host,port:input.port,user:input.user};
      const info = await probeHost(options);
      fingerprint = {options,value:info.fingerprint,expires:Date.now()+300000};
      return { fingerprint:info.fingerprint };
    },
    async 'vps/deploy'(input) {
      if (deployment) throw new Error('Deployment is already running.');
      const pending = fingerprint;
      if (!pending || pending.expires<Date.now() || input.fingerprint!==pending.value) throw new Error('Probe and confirm the VPS fingerprint first.');
      const {deployVps} = await import('./vps-deploy.mjs');
      if (deployment || fingerprint!==pending) throw new Error('Deployment confirmation expired.');
      fingerprint=null;
      const password = typeof input.password==='string' ? input.password : undefined;
      delete input.password;
      deployment=deployVps(pending.options,{password,expectedFingerprint:pending.value,configPath,
        progress:(step,message)=>emit('deploy',{step,message})})
        .then(()=>emit('deploy',{done:true}),err=>emit('deploy',{failed:true,message:sanitizeErrorMessage(err,'Deployment failed.')}))
        .finally(()=>{deployment=null;});
      return {};
    },
    async 'vps/sync'() {
      if (deployment) throw new Error('Deployment is already running.');
      const cfg = config();
      if (!cfg.vps_host || !cfg.vps_user || !cfg.vps_fingerprint || !cfg.vps_ssh_key) {
        throw new Error('Deploy the VPS first.');
      }
      const {deployVps} = await import('./vps-deploy.mjs');
      if (deployment) throw new Error('Deployment is already running.');
      deployment=deployVps({host:cfg.vps_host,port:cfg.vps_port ?? 22,user:cfg.vps_user},{
        password:undefined,expectedFingerprint:cfg.vps_fingerprint,configPath,
        progress:(step,message)=>emit('deploy',{step,message}),
      })
        .then(()=>emit('deploy',{done:true}),err=>emit('deploy',{failed:true,message:sanitizeErrorMessage(err,'Sync failed.')}))
        .finally(()=>{deployment=null;});
      return {};
    },
    async 'vps/service'(input) {
      const {serviceAction} = await import('./vps-deploy.mjs');
      // The browser receives only watcher journal lines. Drop entries carrying credentials or URLs.
      const result = await serviceAction(config(),input.action);
      return input.action==='state' ? {state:projectState(result)} : input.action==='logs' ?
        {logs:String(result).split(/\r?\n/).filter(line=>line.includes(' [colab-watcher] ') && !/(https?:\/\/|wss?:\/\/|token|secret|authorization|bearer|ya29\.|1\/\/)/i.test(line)).join('\n')} : {};
    },
    'forward/start'(input) {
      if (forward) throw new Error('Forward is already running.');
      if (![input.local,input.remote].every(n=>Number.isInteger(n)&&n>0&&n<65536)) throw new Error('Invalid ports.');
      const cfg = config();
      forward = new AbortController();
      runForward(input.vps===true ? cfg : {...cfg,vps_host:''}, {
        bindPort:input.local, remotePort:input.remote, runtimeName:input.runtime,
        waitVps:!input.runtime && input.vps===true, notifyNtfy:true, signal:forward.signal,
        onStatus(report) {forwardAddress=report ? 'http://'+report.bind : ''; emit('forward',forwardAddress);},
      }).catch(()=>emit('notice','SSH 转发失败，请查看本机日志'))
        .finally(()=>{forward=null;forwardAddress='';emit('forward','');});
      return {};
    },
    'forward/stop'() { forward?.abort(); return {}; },
    'ntfy/save'(input) {
      if (input.topic === '' && Array.isArray(input.events)) {
        if (input.events.some(e => !DEFAULT_NTFY_EVENTS.includes(e))) throw new Error('Invalid ntfy_events.');
        update({ ntfy_events: [...new Set(input.events)] });
        return { saved: true };
      }
      update(parseNtfyInput(input));
      return { saved: true };
    },
    async 'ntfy/test'(input) {
      update(parseNtfyInput(input));
      const result=await sendNtfyNotification(config(),{title:'Orca Colab',message:'通知测试'});
      return {sent:result.ok};
    },
    mcp() { return {mcpServers:{'orca-colab':{command:process.execPath,args:[path.join(root,'mcp-server.mjs')]}}}; },
  };
  const server = http.createServer(async (req,res) => {
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Cache-Control','no-store');
    res.setHeader('Referrer-Policy','no-referrer');
    if (req.headers.host!==host) {res.writeHead(403).end(); return;}
    if (req.method==='GET' && req.url==='/') {
      res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'sha256-"+htmlScriptHash+"'; style-src 'sha256-"+htmlStyleHash+"'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'");
      res.writeHead(200,{'Content-Type':'text/html; charset=utf-8'}).end(page); return;
    }
    if (!req.url.startsWith('/api/')) { res.writeHead(404).end(); return; }
    const given = Buffer.from(String(req.headers['x-orca-token']||''));
    const expected = Buffer.from(token);
    if (req.method!=='POST'||req.headers.origin!==origin||given.length!==expected.length||!timingSafeEqual(given,expected)) {
      res.writeHead(403).end(); return;
    }
    const key = req.url.slice(5);
    if (key==='events') {
      res.writeHead(200,{'Content-Type':'text/event-stream; charset=utf-8'}); res.write(': connected\n\n');
      listeners.add(res); res.once('close',()=>listeners.delete(res)); return;
    }
    if (!Object.hasOwn(routes,key)) {res.writeHead(404).end(); return;}
    res.setHeader('Content-Type','application/json; charset=utf-8');
    try {res.end(JSON.stringify(await routes[key](await body(req))));}
    catch (err) {
      res.statusCode=400;
      res.end(JSON.stringify({error:sanitizeErrorMessage(err,'Request failed.')}));
    }
  });
  await new Promise((resolve,reject)=>{server.once('error',reject);server.listen(port,'127.0.0.1',resolve);});
  const url=origin+'/#token='+token;
  console.log('Orca Colab UI '+(noOpen ? url : origin+'/'));
  if (!noOpen) openExternalUrl(url);
  const shutdown=()=>{ watcher?.abort(); forward?.abort(); for(const res of listeners) res.end(); server.close(); };
  process.once('SIGINT',shutdown);
  process.once('SIGTERM',shutdown);
  return server;
}
