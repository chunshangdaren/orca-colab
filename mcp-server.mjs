// Orca adaptation of agy-colab-panel. See LICENSE and README.md.
import readline from 'node:readline';
import { setTimeout as delay } from 'node:timers/promises';
import { authHeaders, fetchWithProxy, login } from './oauth.mjs';
import { colab_panel_balance } from './watcher.mjs';

const version = '0.1.0';
const empty = { type: 'object', properties: {}, additionalProperties: false };
const shape = { type: 'string', enum: ['SHAPE_STANDARD', 'SHAPE_HIGHMEM', 'STANDARD', 'HIGHMEM'] };
const integer = (minimum, maximum, defaultValue) => ({ type: 'integer', minimum, maximum, default: defaultValue });
const options = {
  accelerator: { type: 'string', enum: ['G4', 'A100'], default: 'G4' },
  fallback_accelerator: { type: 'string', enum: ['A100', 'G4', 'NONE', ''] },
  shape, fallback_shape: shape,
  interval: integer(15, 300, 30),
  max_attempts: integer(1, 20, 6),
  primary_attempts: { type: 'integer', minimum: 1, maximum: 20 },
  max_duration_sec: integer(30, 1800, 600),
};
const tools = [
  ['colab_panel_overview', '查看订阅、余额和已分配实例。请在终端完成首次登录。', empty],
  ['colab_panel_specs', '查看账号可申请的规格和资格。', empty],
  ['colab_sniper_start', '开始有限次 GPU 分配，成功后可能持续消耗 CU。默认先申请 G4，再尝试 A100。', { ...empty, properties: options }],
  ['colab_sniper_status', '查看本进程当前或最近一次排队结果。', empty],
  ['colab_sniper_stop', '停止本次排队。已送达 Google 的申请仍可能完成，已分配的实例仍可能计费。', empty],
].map(([name, description, inputSchema]) => ({ name, description, inputSchema }));

function validateArgs(args, schema) {
  if (!args || typeof args !== 'object' || Array.isArray(args)) throw new Error('Expected an arguments object.');
  for (const [key, value] of Object.entries(args)) {
    if (!Object.hasOwn(schema.properties, key)) throw new Error('Unsupported argument: ' + key);
    const field = schema.properties[key];
    if (field.enum && !field.enum.includes(value)) throw new Error('Invalid option: ' + key);
    if (field.type === 'integer' && (!Number.isInteger(value) || value < field.minimum || value > field.maximum)) {
      throw new Error('Integer outside allowed range: ' + key);
    }
  }
}

function apiError(status, detail = {}) {
  // Keep arbitrary response bodies, runtime connection data and account identifiers out of logs.
  const err = new Error('Colab rejected the request (' + status + ').');
  const reasons = (detail.details || []).map(entry => entry.reason || '').join(' ');
  const message = reasons + ' ' + (detail.message || '');
  const throttled = status === 429 || /RATE_LIMIT_EXCEEDED|TOO_MANY_REQUESTS/i.test(message);
  const fatal =
    status === 401 ||
    status === 403 ||
    status === 7 ||
    status === 16 ||
    /UNAUTHENTICATED|PERMISSION_DENIED|billing|usage.limit|too.many.active|permission/i.test(message) ||
    (!throttled && /quota/i.test(message));
  err.capacity =
    !fatal &&
    !throttled &&
    (status === 4 ||
      status === 8 ||
      status === 14 ||
      /insufficient.capacity|capacity.unavailable|no.available.(gpu|accelerator)|deadline.exceeded|generic::resource_exhausted.*assignWithRetry/i.test(message));
  err.rateLimit = !fatal && throttled;
  err.status = status;
  return err;
}

async function colab(path, { body, signal } = {}) {
  const headers = await authHeaders();
  headers['Content-Type'] = 'application/json';
  const timeout = AbortSignal.timeout(25000);
  const res = await fetchWithProxy('https://colaboratory.googleapis.com' + path, {
    method: body ? 'POST' : 'GET', headers, redirect: 'error',
    body: body && JSON.stringify(body), signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
  });
  const raw = await res.text();
  let data;
  try { data = JSON.parse(raw); } catch {}
  if (!res.ok) {
    const err = apiError(res.status, data?.error);
    const retry = res.headers.get('retry-after');
    if (retry) err.retryMs = /^\d+$/.test(retry) ? Number(retry) * 1000 : Math.max(0, Date.parse(retry) - Date.now());
    throw err;
  }
  if (!data) throw new Error('Colab returned an invalid JSON response.');
  return data;
}

async function specs(signal) {
  const data = await colab('/v1beta/runtimespecs', { signal });
  return (data.runtimeSpecs || []).map(({ key, eligible }) => ({
    variant: key.variant, accelerator: key.accelerator, shape: key.shape, eligible: eligible === true,
  }));
}

function publicRuntime({ name, runtimeSpec }) {
  const { variant, accelerator, shape } = runtimeSpec || {};
  return { name, runtimeSpec: { variant, accelerator, shape } };
}

async function runtimes(signal) {
  const data = await colab('/v1beta/runtimes', { signal });
  return (data.runtimes || []).map(publicRuntime);
}

async function overview() {
  const [subscription, active, available, cu] = await Promise.allSettled([
    colab('/v1beta/subscription'), runtimes(), specs(), colab_panel_balance(),
  ]);
  const errors = [];
  function value(result, label) {
    if (result.status === 'fulfilled') return result.value;
    errors.push(label + ': ' + result.reason.message);
    return null;
  }
  const tier = value(subscription, 'subscription')?.tier ?? null;
  return { subscription_tier: tier, runtimes: value(active, 'runtimes'), specs: value(available, 'specs'),
    ccu_info: value(cu, 'balance'), errors, ok: errors.length < 4, queue };
}

let queue = { phase: 'idle', running: false, attempts: 0 };
let controller;
let completion;

function plan(args) {
  const primary = args.accelerator ?? 'G4';
  const fallback = args.fallback_accelerator ?? (primary === 'G4' ? 'A100' : 'NONE');
  const total = args.max_attempts ?? 6;
  const hasFallback = Boolean(fallback && fallback !== 'NONE' && fallback !== primary);
  const first = hasFallback ? Math.min(total, args.primary_attempts ?? (primary === 'G4' && total === 6 ? 4 : Math.ceil(total / 2))) : total;
  function target(accelerator, rawShape, attempts) {
    const value = rawShape || (accelerator === 'A100' ? 'HIGHMEM' : 'STANDARD');
    return { accelerator, shape: 'SHAPE_' + value.replace(/^SHAPE_/, ''), attempts };
  }
  const targets = [target(primary, args.shape, first)];
  if (hasFallback && first < total) targets.push(target(fallback, args.fallback_shape, total - first));
  return targets;
}

async function runQueue(job, args, cancel) {
  const interval = (args.interval ?? 30) * 1000;
  const deadline = AbortSignal.timeout((args.max_duration_sec ?? 600) * 1000);
  const signal = AbortSignal.any([cancel, deadline]);
  let pending = false;
  try {
    const existing = await runtimes(signal);
    if (existing.length) {
      job.phase = 'existing';
      job.runtimes = existing;
      return;
    }
    const available = await specs(signal);
    let nextAt = 0;
    let backoff = interval;
    for (const target of job.targets) {
      const spec = available.find(s => s.eligible && s.variant === 'VARIANT_GPU' && s.accelerator === target.accelerator && s.shape === target.shape);
      if (!spec) continue;
      for (let i = 0; i < target.attempts; i++) {
        if (nextAt > Date.now()) await delay(nextAt - Date.now(), undefined, { signal });
        signal.throwIfAborted();
        job.phase = 'requesting';
        job.active_target = target.accelerator;
        job.attempts++;
        delete job.operation;
        const url = '/v1beta/runtimes';
        pending = true;
        let op;
        try {
          op = await colab(url, { body: { runtimeSpec: { variant: spec.variant, accelerator: spec.accelerator, shape: spec.shape } }, signal });
        } catch (err) {
          // A lost create response can still result in a billable assignment.
          if (err.status >= 400 && err.status < 500 && err.status !== 408) pending = false;
          if (pending || !(err.capacity || err.rateLimit)) throw err;
          backoff = err.rateLimit ? Math.max(Math.min(backoff * 2, 300000), interval, err.retryMs || 0) : interval;
          // Leave very long Retry-After intervals to the deadline, avoiding timer overflow.
          nextAt = Date.now() + Math.min(backoff, 1800001);
          job.phase = 'waiting';
          continue;
        }
        if (!op.done) {
          const name = (op.name || '').replace(/^\//, '');
          if (!/^operations\/[A-Za-z0-9._~%-]+$/.test(name)) throw new Error('Missing or invalid operation name.');
          job.operation = name;
          job.phase = 'allocating';
          while (!op.done) {
            await delay(2500, undefined, { signal });
            op = await colab('/v1/' + name, { signal });
          }
        }
        if (op.error) {
          pending = false;
          const err = apiError(op.error.code, op.error);
          if (!err.capacity && !err.rateLimit) throw err;
          backoff = err.rateLimit ? Math.max(interval, Math.min(backoff * 2, 300000)) : interval;
          nextAt = Date.now() + backoff;
          job.phase = 'waiting';
          continue;
        }
        const rt = op.response?.runtime ?? op.response;
        if (!rt?.name?.startsWith('runtimes/')) throw new Error('Assignment result is missing its runtime name.');
        job.acquired_runtime = publicRuntime(rt);
        job.phase = 'acquired';
        return;
      }
    }
    job.phase = job.attempts ? 'exhausted' : 'ineligible';
  } catch (err) {
    if (pending) {
      job.phase = 'unconfirmed';
      job.message = 'Check your Colab runtimes before another allocation. A submitted request may still complete.';
    } else if (signal.aborted) {
      job.phase = cancel.aborted ? 'stopped' : 'deadline';
    } else {
      job.phase = 'error';
    }
    job.last_error = err.message;
  } finally {
    job.running = false;
    job.finished_at = new Date().toISOString();
  }
}

function start(args) {
  if (queue.running) return { ok: false, error: 'A queue is already running in this process.', queue };
  if (queue.phase === 'unconfirmed') return { ok: false, error: 'Reconcile the previous allocation in Colab, then restart the MCP process.', queue };
  controller = new AbortController();
  queue = { running: true, phase: 'checking', attempts: 0, targets: plan(args), started_at: new Date().toISOString() };
  completion = runQueue(queue, args, controller.signal);
  return { ok: true, queue };
}

function stop() {
  if (queue.running) {
    queue.phase = 'stopping';
    controller.abort();
  }
  return { ok: true, queue };
}

async function call(name, args) {
  const tool = tools.find(t => t.name === name);
  if (!tool) throw new Error('Unknown tool.');
  validateArgs(args, tool.inputSchema);
  switch (name) {
    case 'colab_panel_overview': return overview();
    case 'colab_panel_specs': return { ok: true, specs: await specs() };
    case 'colab_sniper_start': return start(args);
    case 'colab_sniper_status': return { ok: true, queue };
    case 'colab_sniper_stop': return stop();
  }
}

function stdio() {
  const versions = ['2025-11-25', '2025-06-18', '2025-03-26', '2024-11-05'];
  const lines = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
  const send = obj => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...obj }) + '\n');
  lines.on('close', stop);
  lines.on('line', async line => {
    let req;
    try { req = JSON.parse(line); }
    catch { send({ id: null, error: { code: -32700, message: 'Parse error' } }); return; }
    if (!req || req.jsonrpc !== '2.0' || typeof req.method !== 'string') {
      send({ id: req?.id ?? null, error: { code: -32600, message: 'Invalid request' } });
      return;
    }
    const { id, method, params } = req;
    if (id === undefined) return;
    if (method === 'initialize') {
      const requested = params?.protocolVersion;
      send({ id, result: { protocolVersion: versions.includes(requested) ? requested : versions[0],
        capabilities: { tools: {} }, serverInfo: { name: 'orca-colab', version } } });
    } else if (method === 'tools/list') send({ id, result: { tools } });
    else if (method === 'ping') send({ id, result: {} });
    else if (method === 'tools/call') {
      let value;
      try { value = await call(params?.name, params?.arguments ?? {}); }
      catch (err) { value = { ok: false, error: err.message }; }
      send({ id, result: { isError: value.ok === false, content: [{ type: 'text', text: JSON.stringify(value) }] } });
    } else send({ id, error: { code: -32601, message: 'Method not found' } });
  });
}

const args = process.argv.slice(2);
try {
  if (!args.length) stdio();
  else if (args[0] === '--login' && (args.length === 1 || (args.length === 2 && args[1] === '--no-open'))) {
    await login({ openBrowser: !args.includes('--no-open') });
  } else if (args.length === 1 && args[0] === '--acquire') {
    process.once('SIGINT', stop);
    process.once('SIGTERM', stop);
    start({});
    await completion;
    console.log(JSON.stringify(queue));
    if (queue.phase !== 'acquired') process.exitCode = 1;
  } else throw new Error('Usage: node mcp-server.mjs [--login [--no-open] | --acquire]');
} catch (err) {
  console.error(err.message);
  process.exitCode = 1;
}
