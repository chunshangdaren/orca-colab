import ssh2 from 'ssh2';
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { spawnSync } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline/promises';
import { Writable } from 'node:stream';
import { readJsonFile, resolveDataDir, resolveClientSecretPath, resolveTokenPath, writeJsonAtomic } from './oauth.mjs';

const { Client } = ssh2;
const here = path.dirname(fileURLToPath(import.meta.url));
const service = 'colab-gpu-watcher.service';
const q = value => "'" + String(value).replaceAll("'", "'\\''") + "'";
const fingerprint = key => 'SHA256:' + createHash('sha256').update(key).digest('base64').replace(/=+$/, '');
function target({host,port=22,user}) {
  if (typeof host !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9.:-]*$/.test(host) ||
      !/^[A-Za-z_][A-Za-z0-9_.-]*$/.test(user || '') || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error('Invalid SSH host, port or username.');
  }
  return {host,port,username:user,readyTimeout:25000};
}
export function probeHost(options) {
  const config = target(options);
  return new Promise((resolve,reject) => {
    const client = new Client();
    let seen;
    client.on('error', err => seen ? resolve(seen) : reject(err));
    client.on('close', () => seen ? resolve(seen) : reject(new Error('SSH handshake ended before host verification.')));
    client.connect({...config, hostVerifier(key) {
      const length = key.readUInt32BE(0);
      seen = {fingerprint:fingerprint(key),type:key.subarray(4,4+length).toString(),key:key.toString('base64')};
      return false;
    }});
  });
}
function connect(options, auth, expected) {
  return new Promise((resolve,reject) => {
    const client = new Client();
    client.on('error', reject).once('ready', () => resolve(client));
    client.connect({...target(options),...auth,hostVerifier:key => fingerprint(key) === expected});
  });
}
export function sanitizeStderr(raw) {
  const text = String(raw || '')
    .replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/g, '')
    .replace(/\r?\n+/g, ' | ')
    .replace(/\s+/g, ' ')
    .trim();
  if (!text) return '';
  if (/-----BEGIN [A-Z ]*PRIVATE KEY/i.test(text)) return '[REDACTED]';
  return text
    .replace(/https?:\/\/\S+|wss?:\/\/\S+/gi, '[URL]')
    .replace(/\b(?:ya29\.[A-Za-z0-9._-]+|1\/\/[A-Za-z0-9._-]+|GOCSPX-[A-Za-z0-9._-]+|AIza[A-Za-z0-9._-]+)\b/g, '[REDACTED]')
    .replace(/\bBearer\s+\S+/gi, 'Bearer [REDACTED]')
    .replace(/\bAuthorization\s*:\s*\S+(?:\s+\S+)?/gi, 'Authorization: [REDACTED]')
    .replace(/\b(token|secret|password|passwd|api[_-]?key)\s*([:=])\s*\S+/gi, '$1$2[REDACTED]');
}
function exec(client, command) {
  return new Promise((resolve,reject) => {
    client.exec(command, (err, stream) => {
      if (err) return reject(err);
      let output = '';
      let errBuf = Buffer.alloc(0);
      const timer = setTimeout(() => { stream.close(); reject(new Error('Remote step timed out.')); },180000);
      stream.on('data', chunk => { output = (output + chunk).slice(-65536); });
      stream.stderr.on('data', chunk => {
        const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk));
        const combined = Buffer.concat([errBuf, buf]);
        errBuf = combined.length > 512 ? combined.subarray(combined.length - 512) : combined;
      });
      stream.once('error', err => { clearTimeout(timer); reject(err); });
      stream.once('close', code => {
        clearTimeout(timer);
        if (code === 0) resolve(output.trim());
        else {
          const detail = sanitizeStderr(errBuf.toString('utf8'));
          const failErr = new Error('Remote command failed (exit ' + code + ')' + (detail ? ': ' + detail : '.'));
          failErr.code = code;
          failErr.stderr = detail;
          reject(failErr);
        }
      });
    });
  });
}
function upload(client, files) {
  return new Promise((resolve,reject) => client.sftp((err,sftp) => {
    if (err) return reject(err);
    (async () => {
      for (const [file,body] of files) await new Promise((ok,fail) => {
        sftp.writeFile(file,body,{mode:0o600},err => err ? fail(err) : ok());
      });
    })().then(resolve,reject).finally(() => sftp.end());
  }));
}
const nodeInstall = (root,sudo) =>
  'set -eu; for tool in curl tar xz sha256sum; do command -v "$tool" >/dev/null || { echo "Missing required tool: $tool" >&2; exit 127; }; done; '+
  'case "$(uname -m)" in x86_64) arch=x64;; aarch64) arch=arm64;; *) echo "Unsupported architecture: $(uname -m)" >&2; exit 2;; esac; '+
  'tmp=$(mktemp -d); trap \'rm -f "$tmp/SHASUMS256.txt" "$tmp"/node-*.tar.xz; rmdir "$tmp"\' EXIT; cd "$tmp"; '+
  'base=https://nodejs.org/dist/latest-v22.x; curl -fsSL "$base/SHASUMS256.txt" -o SHASUMS256.txt; '+
  'pkg=$(awk -v arch="$arch" \'$2 ~ ("^node-v22[.][0-9]+[.][0-9]+-linux-" arch "[.]tar[.]xz$") {print $2}\' SHASUMS256.txt); test -n "$pkg"; '+
  'curl -fsSL "$base/$pkg" -o "$pkg"; grep -F "  $pkg" SHASUMS256.txt | sha256sum -c - >&2; '+
  sudo+'install -d -m 755 '+q(root)+'; '+sudo+'tar -xJf "$pkg" --strip-components=1 -C '+q(root)+'; '+
  (root.startsWith('/usr/local/') ? sudo+'ln -sfn '+q(root+'/bin/node')+' /usr/local/bin/node; ' : '')+
  'printf "%s\\n" '+q(root+'/bin/node');
export function updateKnownHostsContent(existing, hostName, keyType, keyBase64) {
  const newLine = `${hostName} ${keyType} ${keyBase64}`;
  const rawLines = String(existing || '').replace(/\r\n/g, '\n').split('\n');
  if (rawLines.length && rawLines[rawLines.length - 1] === '') rawLines.pop();
  const kept = [];
  for (const line of rawLines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#') || trimmed.startsWith('@')) {
      kept.push(line);
      continue;
    }
    const match = /^(\S+)(\s+)(\S+)(\s+.*)$/.exec(line);
    if (!match || match[3] !== keyType) {
      kept.push(line);
      continue;
    }
    const hosts = match[1].split(',');
    if (!hosts.includes(hostName)) {
      kept.push(line);
      continue;
    }
    const remaining = hosts.filter(h => h !== hostName);
    if (remaining.length > 0) {
      kept.push(remaining.join(',') + match[2] + match[3] + match[4]);
    }
  }
  kept.push(newLine);
  return kept.join('\n') + '\n';
}
export function buildRemoteConfig(settings = {}, env = process.env) {
  const keys = ['runtime_id','interval_sec','round_pause_sec','op_timeout_sec','max_rounds','max_duration_sec','targets','allow_multiple_runtimes','ntfy_server','ntfy_topic','ntfy_events','ntfy_ipv4_only'];
  const safe = Object.fromEntries(keys.filter(key => Object.hasOwn(settings,key)).map(key => [key,settings[key]]));
  if (safe.targets) safe.targets = safe.targets.map(({accelerator,shape,variant,attempts,maxAttempts}) => ({accelerator,shape,variant,attempts:attempts ?? maxAttempts}));
  if (safe.ntfy_server) {
    const url = new URL(safe.ntfy_server);
    if (!['http:','https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) {
      throw new Error('VPS ntfy server must be an HTTP(S) URL without embedded credentials.');
    }
  }
  const ntfyToken = String(settings.ntfy_token || env.COLAB_NTFY_TOKEN || '').trim();
  if (ntfyToken) {
    const effective = new URL(safe.ntfy_server || 'https://ntfy.sh');
    if (effective.protocol !== 'https:') {
      throw new Error('Use HTTPS with an ntfy token.');
    }
    safe.ntfy_token = ntfyToken;
  }
  return safe;
}
export function renderServiceUnit(template, { root, data, node, mode, user }) {
  if (!['root', 'sudo', 'user'].includes(mode)) throw new Error('Unsupported systemd mode.');
  const userMode = mode === 'user';
  let rendered = String(template)
    .replace(/\r\n/g, '\n')
    .replaceAll('/opt/orca-colab/data', data)
    .replaceAll('/opt/orca-colab', root)
    .replace(/^[ \t]*User=.*(?:\n|$)/gm, '')
    .replace(/^[ \t]*#.*\bUser=.*(?:\n|$)/gm, '')
    .replace(/^[ \t]*ExecStart=.*$/m, () => `ExecStart=${node} ${root}/cli.mjs watch --config ${data}/config.json`)
    .replace(/^[ \t]*WantedBy=.*$/m, () => `WantedBy=${userMode ? 'default.target' : 'multi-user.target'}`);
  if (mode === 'sudo') {
    rendered = rendered.replace(/^\[Service\]$/m, () => `[Service]\nUser=${user}`);
  }
  return rendered;
}
export async function deployVps(options, { password, expectedFingerprint, configPath, progress = () => {} }) {
  const port = options.port ?? 22;
  const conn = { ...options, port };
  const host = await probeHost(conn);
  if (host.fingerprint !== expectedFingerprint) throw new Error('SSH host fingerprint changed or was not confirmed.');
  const clientSecret = await fs.readFile(resolveClientSecretPath());
  const token = await fs.readFile(resolveTokenPath());
  if (!JSON.parse(clientSecret.toString().replace(/^\uFEFF/,'')).installed?.client_id || !JSON.parse(token.toString()).refresh_token) {
    throw new Error('Complete OAuth login before deploying.');
  }
  progress(1,'主机指纹已核对');
  const sshDir = path.join(os.homedir(),'.ssh');
  const identity = path.join(sshDir,'orca_vps_ed25519');
  await fs.mkdir(sshDir,{recursive:true,mode:0o700});
  try { await fs.access(identity); } catch (err) {
    if (err.code !== 'ENOENT') throw err;
    const result = spawnSync('ssh-keygen',['-q','-t','ed25519','-N','','-f',identity],{stdio:'ignore',windowsHide:true});
    if (result.status !== 0) throw new Error('OpenSSH ssh-keygen could not create the dedicated key.');
  }
  await fs.chmod(identity,0o600);
  const publicKey = (await fs.readFile(identity+'.pub','utf8')).trim().split(/\s+/).slice(0,2).join(' ');
  if (!/^ssh-ed25519 [A-Za-z0-9+/=]+$/.test(publicKey)) throw new Error('Invalid dedicated Ed25519 public key.');
  const privateKey = await fs.readFile(identity);
  let client;
  let stage;
  try {
    try { client = await connect(conn,{privateKey},host.fingerprint); }
    catch {
      if (!password) throw new Error('Key authentication failed. Supply the VPS password for initialization.');
      client = await connect(conn,{password},host.fingerprint);
    }
    password = undefined;
    await exec(client,'set -eu; umask 077; mkdir -p "$HOME/.ssh"; chmod 700 "$HOME/.ssh"; f="$HOME/.ssh/authorized_keys"; touch "$f"; chmod 600 "$f"; grep -Fxq '+q(publicKey)+' "$f" || printf "\\n%s\\n" '+q(publicKey)+' >> "$f"');
    const verified = await connect(conn,{privateKey},host.fingerprint);
    client.end();
    client = verified;
    const hostName = port === 22 ? options.host : '['+options.host+']:'+port;
    const known = path.join(sshDir,'known_hosts');
    const existing = await fs.readFile(known,'utf8').catch(err => { if(err.code !== 'ENOENT') throw err; return ''; });
    const updatedKnown = updateKnownHostsContent(existing, hostName, host.type, host.key);
    if (updatedKnown !== existing) {
      const tmpKnown = known + '.' + randomUUID() + '.tmp';
      try {
        await fs.writeFile(tmpKnown, updatedKnown, { mode: 0o600, encoding: 'utf8' });
        await fs.rename(tmpKnown, known);
      } finally {
        await fs.rm(tmpKnown, { force: true }).catch(() => {});
      }
    }
    progress(2,'专用 SSH 密钥已通过认证');
    const environment = (await exec(client,'printf "%s\\n" "$HOME"; if [ "$(id -u)" = 0 ]; then echo root; elif sudo -n true 2>/dev/null; then echo sudo; else echo user; fi')).split('\n');
    const [home,mode] = environment;
    if (!/^\/[A-Za-z0-9_./-]+$/.test(home) || !['root','sudo','user'].includes(mode)) throw new Error('Unsupported remote home or privilege mode.');
    const userMode = mode === 'user';
    const root = userMode ? home+'/.local/share/orca-colab' : '/opt/orca-colab';
    const sudo = mode === 'sudo' ? 'sudo -n ' : '';
    const data = root+'/data';
    const nodeRoot = userMode ? home+'/.local/lib/nodejs' : '/usr/local/lib/nodejs';
    const nodeBin = nodeRoot+'/bin/node';
    try {
      const nodeOut = await exec(client,'set -eu; if command -v node >/dev/null && node -e '+q('process.exit(+process.versions.node.split(".")[0]<22)')+
        '; then command -v node; elif '+q(nodeBin)+' -e '+q('process.exit(+process.versions.node.split(".")[0]<22)')+
        ' 2>/dev/null; then printf "%s\\n" '+q(nodeBin)+'; else '+nodeInstall(nodeRoot,sudo)+'; fi');
      environment[2] = nodeOut.split('\n').at(-1);
    } catch (err) {
      const detail = err?.stderr ? ' (' + err.stderr + ')' : '';
      throw new Error('Node.js 22+ check/install failed. Ensure curl, tar, xz and sha256sum are installed on the VPS' + detail);
    }
    const node = environment[2];
    if (!/^\/[A-Za-z0-9_./+-]+$/.test(node)) throw new Error('Unsupported remote Node executable path.');
    progress(3,'Node.js 22+ 已就绪');
    stage = await exec(client,'mktemp -d /tmp/orca-colab.XXXXXXXX');
    if (!/^\/tmp\/orca-colab\.[A-Za-z0-9]+$/.test(stage)) throw new Error('Invalid staging directory.');
    const modules = ['cli.mjs','watcher.mjs','oauth.mjs','ntfy.mjs'];
    const settings = readJsonFile(configPath,{});
    const safe = buildRemoteConfig(settings);
    const baseFiles = await Promise.all(modules.map(async n => [stage+'/'+n,await fs.readFile(path.join(here,n))]));
    await upload(client,[...baseFiles,[stage+'/package.json','{"type":"module"}'],[stage+'/config.json',JSON.stringify(safe)],[stage+'/client_secret.json',clientSecret],[stage+'/token.json',token]]);
    progress(4,'源码与私有 OAuth 文件已上传');
    const systemctl = userMode ? 'systemctl --user' : sudo+'systemctl';
    const unit = userMode ? home+'/.config/systemd/user/'+service : '/etc/systemd/system/'+service;
    const rawTemplate = await fs.readFile(path.join(here,'systemd',service+'.example'),'utf8');
    const template = renderServiceUnit(rawTemplate,{root,data,node,mode,user:options.user});
    await upload(client,[[stage+'/unit',template]]);
    if (userMode) {
      try {
        await exec(client,'set -eu; loginctl enable-linger '+q(options.user)+'; test -S /run/user/$(id -u)/bus');
      } catch (err) {
        const detail = err?.stderr ? ' (' + err.stderr + ')' : '';
        throw new Error('Failed to enable user linger (loginctl enable-linger) or user D-Bus session. Ask an admin to run "sudo loginctl enable-linger ' + options.user + '" or deploy with a root/sudo account' + detail);
      }
    }
    const prefix = userMode ? 'export XDG_RUNTIME_DIR=/run/user/$(id -u); ' : '';
    await exec(client,'set -eu; '+prefix+
      sudo+'install -d -m 755 '+q(root)+' '+q(path.posix.dirname(unit))+'; '+
      sudo+'install -d -m 700 '+q(data)+'; '+
      'if '+systemctl+' is-active --quiet '+service+'; then '+systemctl+' stop '+service+'; fi; '+
      [...modules,'package.json'].map(n => sudo+'install -m 644 '+q(stage+'/'+n)+' '+q(root+'/'+n)).join('; ')+'; '+
      ['config.json','client_secret.json','token.json'].map(n => sudo+'install -m 600 '+q(stage+'/'+n)+' '+q(data+'/'+n)).join('; ')+'; '+
      (mode === 'sudo' ? sudo+'chown '+q(options.user)+' '+[data,...['config.json','client_secret.json','token.json'].map(n=>data+'/'+n)].map(q).join(' ')+'; ' : '')+
      sudo+'install -m 644 '+q(stage+'/unit')+' '+q(unit)+'; '+systemctl+' daemon-reload; '+systemctl+' enable --now '+service);
    progress(5,'systemd 守候服务已启用');
    const config = {...settings,vps_host:options.host,vps_port:port,vps_user:options.user,vps_ssh_key:identity,
      vps_state_path:data+'/state.json',vps_fingerprint:host.fingerprint,vps_systemd_mode:mode};
    writeJsonAtomic(configPath,config,{pretty:true});
    progress(6,'本机 VPS 配置已保存');
  } finally {
    password = undefined;
    if (client) {
      try {
        if (stage && /^\/tmp\/orca-colab\.[A-Za-z0-9]+$/.test(stage)) {
          try { await exec(client,'find '+q(stage)+' -maxdepth 1 -type f -delete; rmdir '+q(stage)); } catch {}
        }
      } finally { client.end(); }
    }
  }
}
export async function serviceAction(config, action) {
  if (!['start','stop','logs','state','unlock'].includes(action)) throw new Error('Unsupported service operation.');
  if (!config.vps_fingerprint || !config.vps_ssh_key || !config.vps_state_path) throw new Error('Deploy the VPS first.');
  const options = {host:config.vps_host,port:config.vps_port ?? 22,user:config.vps_user};
  const client = await connect(options,{privateKey:await fs.readFile(config.vps_ssh_key)},config.vps_fingerprint);
  const mode = config.vps_systemd_mode;
  const user = mode === 'user';
  const sudo = mode === 'sudo' ? 'sudo -n ' : '';
  const prefix = user ? 'export XDG_RUNTIME_DIR=/run/user/$(id -u); ' : sudo;
  try {
    if (action === 'state') return JSON.parse(await exec(client,sudo+'cat -- '+q(config.vps_state_path)));
    if (action === 'logs') return await exec(client,prefix+'journalctl '+(user?'--user ':'')+'-u '+service+' -n 60 --no-pager');
    if (action === 'unlock') {
      if (!/^\/[A-Za-z0-9_./-]+\/state\.json$/.test(config.vps_state_path)) throw new Error('Invalid remote state path.');
      const sc = prefix + 'systemctl ' + (user ? '--user ' : '');
      await exec(client,'set -eu; '+sc+'stop '+service+' || true; '+sudo+'rm -f -- '+q(config.vps_state_path)+'; '+sc+'start '+service);
      return;
    }
    await exec(client,prefix+'systemctl '+(user?'--user ':'')+action+' '+service);
  } finally { client.end(); }
}
export async function deployInteractive(options) {
  if (!process.stdin.isTTY) throw new Error('Deploy requires an interactive terminal or the local UI.');
  let hidden = false;
  const output = new Writable({write(chunk,encoding,callback) { if (!hidden) process.stdout.write(chunk); callback(); }});
  output.isTTY = true;
  const rl = createInterface({input:process.stdin,output,terminal:true});
  try {
    const info = await probeHost(options);
    console.log(info.fingerprint);
    if ((await rl.question('Confirm VPS host fingerprint (yes/no): ')) !== 'yes') return;
    process.stdout.write('VPS password (empty to use existing key): ');
    hidden = true;
    const password = await rl.question('');
    hidden = false;
    process.stdout.write('\n');
    await deployVps(options,{password,expectedFingerprint:info.fingerprint,configPath:options.configPath,progress:(n,msg)=>console.log(n+'/6 '+msg)});
  } finally { rl.close(); }
}
