// Multi-round Google Colab GPU watcher daemon with state persistence and ntfy alerts. See LICENSE and README.md.
import { createHash, randomUUID } from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { sendNtfyNotification, resolveNtfyConfig } from './ntfy.mjs';
import { authHeaders, fetchWithProxy, readJsonFile, resolveDataDir, writeJsonAtomic } from './oauth.mjs';

export const EXIT_OK = 0;
export const EXIT_PERMANENT_STOP = 2;

const COLAB_API_BASE = 'https://colaboratory.googleapis.com';
const MIN_INTERVAL_SEC = 15;
const MAX_INTERVAL_SEC = 300;
const MIN_ROUND_PAUSE_SEC = 15;
const MAX_ROUND_PAUSE_SEC = 3600;
const MAX_BACKOFF_MS = 300000;
const MAX_CONSECUTIVE_TRANSIENT_ERRORS = 12;

function clampInt(value, fallback, min, max) {
  const n = Number(value);
  if (!Number.isFinite(n)) return fallback;
  return Math.max(min, Math.min(max, Math.round(n)));
}

export function normalizeAccelerator(raw) {
  const clean = String(raw || '')
    .trim()
    .toUpperCase()
    .replace(/^ACCELERATOR_/, '')
    .replace(/^NVIDIA_/, '');
  if (!/^[A-Z0-9_-]{1,32}$/.test(clean)) {
    throw new Error('Invalid accelerator specification: ' + String(raw || ''));
  }
  return clean;
}

export function normalizeShape(raw, accelerator) {
  const s = String(raw || (accelerator === 'A100' ? 'SHAPE_HIGHMEM' : 'SHAPE_STANDARD'))
    .trim()
    .toUpperCase()
    .replace(/^SHAPE_/, '');
  if (s === 'HIGHMEM' || s === 'HIGH_MEM' || s === 'HIGH') return 'SHAPE_HIGHMEM';
  if (s === 'STANDARD') return 'SHAPE_STANDARD';
  throw new Error('Unsupported shape: ' + String(raw || '') + ' (expected SHAPE_STANDARD or SHAPE_HIGHMEM)');
}

export function normalizeTargets(cfg = {}) {
  if (Array.isArray(cfg.targets) && cfg.targets.length > 0) {
    return cfg.targets.map((entry, idx) => {
      const accelerator = normalizeAccelerator(entry.accelerator);
      const shape = normalizeShape(entry.shape, accelerator);
      const variant = String(entry.variant || 'VARIANT_GPU').trim().toUpperCase();
      const normalizedVariant = variant.startsWith('VARIANT_') ? variant : 'VARIANT_' + variant;
      const attempts = clampInt(entry.attempts ?? entry.maxAttempts, 2, 1, 20);
      return {
        role: idx === 0 ? 'primary' : 'fallback',
        attempts,
        spec: { variant: normalizedVariant, accelerator, shape },
      };
    });
  }
  const g4Attempts = clampInt(cfg.g4_attempts, 4, 1, 20);
  const a100Attempts = clampInt(cfg.a100_attempts, 2, 0, 20);
  const list = [
    { role: 'primary', attempts: g4Attempts, spec: { variant: 'VARIANT_GPU', accelerator: 'G4', shape: 'SHAPE_STANDARD' } },
  ];
  if (a100Attempts > 0) {
    list.push({
      role: 'fallback',
      attempts: a100Attempts,
      spec: { variant: 'VARIANT_GPU', accelerator: 'A100', shape: 'SHAPE_HIGHMEM' },
    });
  }
  return list;
}

export function publicRuntime(rt) {
  if (!rt || typeof rt !== 'object') return null;
  const spec = rt.runtimeSpec || {};
  const endpoint = rt.connectionInfo?.endpoint || String(rt.name || '').replace(/^runtimes\//, '');
  let host = '';
  try {
    if (rt.connectionInfo?.url) host = new URL(rt.connectionInfo.url).hostname;
  } catch {}
  return {
    name: String(rt.name || (endpoint ? 'runtimes/' + endpoint : '')),
    endpoint: String(endpoint || ''),
    ...(host ? { host } : {}),
    runtimeSpec: {
      variant: spec.variant || '',
      accelerator: spec.accelerator || '',
      shape: spec.shape || '',
    },
  };
}

export function resolveEligibleTargets(targets, availableSpecs) {
  const eligible = [];
  const skipped = [];
  for (const t of targets) {
    const exact = availableSpecs.find(
      (s) =>
        s.eligible &&
        s.variant === t.spec.variant &&
        s.accelerator === t.spec.accelerator &&
        s.shape === t.spec.shape
    );
    if (exact) {
      eligible.push(t);
    } else {
      const otherShapes = availableSpecs
        .filter((s) => s.eligible && s.variant === t.spec.variant && s.accelerator === t.spec.accelerator)
        .map((s) => s.shape);
      skipped.push({ target: t, otherShapes });
    }
  }
  return { eligible, skipped };
}

export function matchesTargetSpec(rt, targets) {
  const spec = rt?.runtimeSpec || {};
  const acc = String(spec.accelerator || '').toUpperCase();
  const sh = String(spec.shape || '').toUpperCase();
  const vr = String(spec.variant || '').toUpperCase();
  return targets.some(
    (t) =>
      t.spec.accelerator === acc &&
      t.spec.shape === sh &&
      (!vr || t.spec.variant === vr)
  );
}

export function apiError(status, detail = {}) {
  const label = status >= 100 ? 'HTTP ' + status : 'code ' + status;
  const err = new Error('Colab API rejected the request (' + label + ').');
  const reasons = (detail.details || []).map((entry) => entry.reason || '').join(' ');
  const message = reasons + ' ' + (detail.message || '');
  err.status = status;
  const throttled = status === 429 || /RATE_LIMIT_EXCEEDED|TOO_MANY_REQUESTS/i.test(message);
  err.fatal =
    status === 401 ||
    status === 403 ||
    status === 7 ||
    status === 16 ||
    /UNAUTHENTICATED|PERMISSION_DENIED|insufficient authentication scopes|billing|usage.limit|too.many.active/i.test(message) ||
    (!throttled && /quota/i.test(message));
  err.capacity =
    !err.fatal &&
    !throttled &&
    (status === 4 ||
      status === 8 ||
      status === 14 ||
      /insufficient.capacity|capacity.unavailable|no.available.(gpu|accelerator)|deadline.exceeded|generic::resource_exhausted.*assignWithRetry/i.test(message));
  err.rateLimit = !err.fatal && throttled;
  return err;
}

export async function colabRequest(
  apiPath,
  {
    body,
    signal,
    apiBase = COLAB_API_BASE,
    getAuthHeaders = authHeaders,
    fetchImpl = fetchWithProxy,
    timeoutMs = 25000,
  } = {}
) {
  const runOnce = async (forceRefresh) => {
    const headers = await getAuthHeaders({ forceRefresh });
    headers['Content-Type'] = 'application/json';
    const timeout = AbortSignal.timeout(timeoutMs);
    const combined = signal ? AbortSignal.any([signal, timeout]) : timeout;
    const res = await fetchImpl(apiBase + apiPath, {
      method: body ? 'POST' : 'GET',
      headers,
      redirect: 'error',
      body: body ? JSON.stringify(body) : undefined,
      signal: combined,
    });
    const text = await res.text();
    let data = {};
    if (text) {
      try {
        data = JSON.parse(text);
      } catch {
        if (res.ok) throw new Error('Colab API returned non-JSON response.');
      }
    }
    if (!res.ok) {
      const err = apiError(res.status, data?.error || {});
      const retry = res.headers?.get?.('retry-after');
      if (retry) {
        err.retryMs = /^\d+$/.test(retry) ? Number(retry) * 1000 : Math.max(0, Date.parse(retry) - Date.now());
      }
      throw err;
    }
    return data;
  };

  try {
    return await runOnce(false);
  } catch (err) {
    if (err.status === 401 && !signal?.aborted) {
      return await runOnce(true);
    }
    throw err;
  }
}

export function resolveWatcherPaths(cfg = {}, cliOpts = {}) {
  const dataDir = resolveDataDir();
  const statePath =
    cliOpts.statePath ||
    process.env.COLAB_OPS_STATE ||
    cfg.state_path ||
    path.join(dataDir, 'state.json');
  return { dataDir, statePath };
}

function logStderr(level, message) {
  process.stderr.write(`[${new Date().toISOString()}] [colab-watcher] [${level}] ${message}\n`);
}

function probeUnixSocket(address, timeoutMs = 1000) {
  return new Promise((resolve) => {
    let settled = false;
    const done = (live) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      client.destroy();
      resolve(live);
    };
    const client = net.createConnection(address);
    const timer = setTimeout(() => done(true), timeoutMs);
    client.once('connect', () => done(true));
    client.once('error', (err) => {
      if (err.code === 'ECONNREFUSED' || err.code === 'ENOENT') done(false);
      else done(true);
    });
  });
}

function listenSocket(server, address) {
  return new Promise((resolve, reject) => {
    const onError = (err) => { server.off('listening', onListening); reject(err); };
    const onListening = () => { server.off('error', onError); resolve(); };
    server.once('error', onError);
    server.once('listening', onListening);
    server.listen(address);
  });
}

// Only one local watcher may advance a given state file. Linux abstract sockets and
// Windows named pipes auto-release on crash; on macOS/POSIX, probe and unlink stale .sock files.
export async function acquireStateLock(statePath, { platform = process.platform } = {}) {
  fs.mkdirSync(path.dirname(statePath), { recursive: true, mode: 0o700 });
  const canonical = path.join(fs.realpathSync(path.dirname(statePath)), path.basename(statePath));
  const digest = createHash('sha256').update(platform === 'win32' ? canonical.toLowerCase() : canonical).digest('hex').slice(0, 32);
  const name = 'orca-colab-' + digest;
  const isUnixSocketFile = platform !== 'win32' && platform !== 'linux';
  let address = path.join(os.tmpdir(), name + '.sock');
  if (platform === 'win32') address = '\\\\.\\pipe\\' + name;
  if (platform === 'linux') address = '\0' + name;
  const lock = net.createServer(socket => socket.destroy());
  try {
    await listenSocket(lock, address);
  } catch (err) {
    if (err.code !== 'EADDRINUSE') throw err;
    if (!isUnixSocketFile) return null;
    const live = await probeUnixSocket(address);
    if (live) return null;
    try {
      if (fs.lstatSync(address).isSocket()) fs.rmSync(address, { force: true });
      else return null;
    } catch (statErr) {
      if (statErr.code !== 'ENOENT') return null;
    }
    try {
      await listenSocket(lock, address);
    } catch (retryErr) {
      if (retryErr.code === 'EADDRINUSE') return null;
      throw retryErr;
    }
  }
  return async () => {
    await new Promise(resolve => lock.close(resolve));
    if (isUnixSocketFile) {
      try { fs.rmSync(address, { force: true }); } catch {}
    }
  };
}

export async function runWatcher(cfg = {}, options = {}) {
  if (options.dryRun) return watch(cfg, options);
  const { statePath } = resolveWatcherPaths(cfg, options);
  const releaseLock = await acquireStateLock(statePath);
  if (!releaseLock) {
    logStderr('error', 'Another watcher owns this state file.');
    return { exitCode: EXIT_PERMANENT_STOP };
  }
  try {
    return await watch(cfg, options);
  } finally {
    await releaseLock();
  }
}

async function watch(
  cfg = {},
  {
    statePath,
    maxRoundsOverride,
    maxDurationOverride,
    ackUnconfirmed = false,
    dryRun = false,
    signal: externalSignal,
    apiBase = COLAB_API_BASE,
    getAuthHeaders = authHeaders,
    fetchImpl = fetchWithProxy,
    notifyImpl = sendNtfyNotification,
    minIntervalSec = MIN_INTERVAL_SEC,
    minRoundPauseSec = MIN_ROUND_PAUSE_SEC,
    opPollMs = 2500,
    opTimeoutMs,
  } = {}
) {
  const targets = normalizeTargets(cfg);
  const runtimeId = String(cfg.runtime_id || '').trim();
  if (runtimeId && !/^[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(runtimeId)) {
    throw new Error('runtime_id must be 1-63 lowercase letters, digits, or hyphens.');
  }

  const intervalSec = clampInt(cfg.interval_sec, 30, minIntervalSec, MAX_INTERVAL_SEC);
  const roundPauseSec = clampInt(cfg.round_pause_sec, 60, minRoundPauseSec, MAX_ROUND_PAUSE_SEC);
  const effectiveOpTimeoutMs = opTimeoutMs ?? clampInt(cfg.op_timeout_sec, 420, 60, 900) * 1000;
  const maxRounds = Number(maxRoundsOverride ?? cfg.max_rounds ?? 0);
  const maxDurationSec = Number(maxDurationOverride ?? cfg.max_duration_sec ?? 86400);
  if (!Number.isSafeInteger(maxRounds) || maxRounds < 0 || !Number.isSafeInteger(maxDurationSec) || maxDurationSec < 0 || maxDurationSec > 2147483) {
    throw new Error('Invalid watcher limit. Set nonnegative whole rounds and a duration of 0-2147483 seconds.');
  }
  const allowMultipleRuntimes = Boolean(cfg.allow_multiple_runtimes);
  const resolvedPaths = resolveWatcherPaths(cfg, { statePath });
  const finalStatePath = resolvedPaths.statePath;
  const ntfyInfo = resolveNtfyConfig(cfg);
  const policyText = targets.map((t) => `${t.spec.accelerator}/${t.spec.shape} x ${t.attempts}`).join(' -> ');

  if (dryRun) {
    return {
      exitCode: EXIT_OK,
      state: {
        dry_run: true,
        runtime_id: runtimeId,
        state_path: finalStatePath,
        interval_sec: intervalSec,
        round_pause_sec: roundPauseSec,
        max_rounds: maxRounds,
        max_duration_sec: maxDurationSec,
        allow_multiple_runtimes: allowMultipleRuntimes,
        policy: policyText,
        targets,
        ntfy_configured: Boolean(ntfyInfo.topic),
        ntfy_server: ntfyInfo.server,
        ntfy_events: ntfyInfo.events,
      },
    };
  }

  const prevState = readJsonFile(finalStatePath, null);
  const interruptedLegacyRun = prevState?.running && prevState.request_pending === undefined &&
    ['primary', 'fallback', 'allocating'].includes(prevState.phase);
  if ((prevState?.phase === 'unconfirmed' || prevState?.request_pending || interruptedLegacyRun) && !ackUnconfirmed) {
    const msg =
      'Previous watcher run ended in phase=unconfirmed. Verify active runtimes in Colab first, then restart with --ack-unconfirmed.';
    logStderr('error', msg);
    return { exitCode: EXIT_PERMANENT_STOP, state: prevState, error: msg };
  }

  const controller = new AbortController();
  const signals = [controller.signal];
  if (externalSignal) signals.push(externalSignal);
  const deadlineSignal = maxDurationSec > 0 ? AbortSignal.timeout(maxDurationSec * 1000) : null;
  if (deadlineSignal) signals.push(deadlineSignal);
  const signal = signals.length === 1 ? signals[0] : AbortSignal.any(signals);

  const state = {
    mode: 'watcher',
    host: os.hostname(),
    pid: process.pid,
    running: true,
    phase: 'starting',
    round: 0,
    total_attempts: 0,
    request_pending: false,
    next_request_at: prevState?.next_request_at || 0,
    round_attempts: 0,
    round_max_attempts: targets.reduce((sum, t) => sum + t.attempts, 0),
    interval_sec: intervalSec,
    round_pause_sec: roundPauseSec,
    max_rounds: maxRounds,
    max_duration_sec: maxDurationSec,
    policy: policyText,
    targets,
    active_target: null,
    started_at: new Date().toISOString(),
    updated_at: new Date().toISOString(),
    finished_at: '',
    status_text: 'Starting Colab GPU watcher...',
    last_error: '',
    acquired_runtime: null,
    existing_runtimes: [],
    ntfy_notified_runtime: String(prevState?.ntfy_notified_runtime || ''),
    ntfy_last_result: null,
    logs: [],
  };

  const persist = () => {
    state.updated_at = new Date().toISOString();
    writeJsonAtomic(finalStatePath, state, { pretty: true });
  };

  const addLog = (message, level = 'info') => {
    const time = new Date().toISOString();
    state.logs.unshift({ time, level, message });
    if (state.logs.length > 80) state.logs.length = 80;
    logStderr(level, message);
    persist();
  };

  const finish = (phase, statusText, { exitCode = EXIT_OK, lastError = '' } = {}) => {
    state.running = false;
    state.request_pending = phase === 'unconfirmed';
    state.phase = phase;
    state.finished_at = new Date().toISOString();
    state.status_text = statusText;
    if (lastError) state.last_error = lastError;
    if (state.logs[0]?.message !== statusText) {
      addLog(statusText, exitCode === EXIT_OK ? 'info' : 'error');
    } else {
      persist();
    }
    return { exitCode, state };
  };

  const sleepSafe = async (ms) => {
    try {
      const until = Date.now() + ms;
      while (until > Date.now()) await delay(Math.min(86400000, until - Date.now()), undefined, { signal });
      return true;
    } catch {
      return false;
    }
  };

  const onSig = (sigName) => {
    if (!state.running) return;
    state.status_text = `Received ${sigName}; stopping cleanly.`;
    controller.abort(new Error(sigName));
  };
  const sigintHandler = () => onSig('SIGINT');
  const sigtermHandler = () => onSig('SIGTERM');
  process.on('SIGINT', sigintHandler);
  process.on('SIGTERM', sigtermHandler);

  const reqOpts = { signal, apiBase, getAuthHeaders, fetchImpl };

  const notifyAcquired = async (rt, sourceLabel) => {
    const rtName = rt?.name || rt?.endpoint || 'unknown';
    if (state.ntfy_notified_runtime === rtName) return;
    const spec = rt?.runtimeSpec || {};
    const accel = spec.accelerator || state.active_target?.accelerator || 'GPU';
    const shape = spec.shape || state.active_target?.shape || '';
    const lines = [
      `Status: ${sourceLabel}`,
      `Spec: ${accel} (${shape})`,
      `Runtime: ${rtName}`,
      ...(rt?.host ? [`Host: ${rt.host}`] : []),
      `Progress: round ${state.round}, total attempts ${state.total_attempts}`,
      `Time: ${new Date().toISOString()}`,
      'Reminder: acquired runtimes consume Compute Units until released in Colab.',
    ];
    const res = await notifyImpl(cfg, {
      event: 'gpu_acquired',
      title: `Colab GPU acquired: ${accel} (${shape})`,
      message: lines.join('\n'),
      priority: 5,
      tags: ['tada', 'zap'],
    });
    if (res.ok) state.ntfy_notified_runtime = rtName;
    state.ntfy_last_result = { event: 'gpu_acquired', ...res };
    addLog(
      res.ok
        ? `ntfy gpu_acquired sent (HTTP ${res.status})`
        : `ntfy gpu_acquired skipped/failed: ${res.reason || res.error}`,
      res.ok ? 'info' : 'warn'
    );
  };

  const notifyStopError = async (title, message) => {
    const res = await notifyImpl(cfg, {
      event: 'watcher_stopped_error',
      title,
      message,
      priority: 4,
      tags: ['rotating_light'],
    });
    state.ntfy_last_result = { event: 'watcher_stopped_error', ...res };
    persist();
  };

  const pollOperation = async (opName) => {
    const clean = String(opName || '').replace(/^\//, '');
    if (!/^operations\/[A-Za-z0-9._~%-]+$/.test(clean)) {
      throw new Error('Missing or invalid Colab operation name.');
    }
    const started = Date.now();
    const deadline = started + effectiveOpTimeoutMs;
    let pollErrors = 0;
    let lastShape = 'none';
    while (Date.now() < deadline) {
      if (signal.aborted) return { cancelled: true };
      try {
        const op = await colabRequest('/v1/' + clean, reqOpts);
        pollErrors = 0;
        lastShape = `done=${Boolean(op?.done)} keys=${Object.keys(op || {}).join(',')}`;
        if (op.done) return op;
      } catch (err) {
        if (signal.aborted) return { cancelled: true };
        pollErrors++;
        if (err.fatal || (err.status >= 400 && err.status < 500 && !err.rateLimit) || pollErrors >= 3) {
          throw err;
        }
        addLog(`Operation poll transient error (${pollErrors}/3): ${err?.message || err}`, 'warn');
      }
      const stepMs = Date.now() - started >= 30000 ? Math.max(opPollMs, 5000) : opPollMs;
      if (!(await sleepSafe(stepMs))) return { cancelled: true };
    }
    throw new Error(`Timed out waiting for Colab allocation operation (${Math.round(effectiveOpTimeoutMs / 1000)}s; ${lastShape}).`);
  };

  try {
    persist();
    addLog(
      `Watcher started (${policyText}; interval=${intervalSec}s, round_pause=${roundPauseSec}s, max_rounds=${maxRounds || 'unlimited'})`
    );

    // Validate local OAuth configuration before starting rounds.
    try {
      await getAuthHeaders({ forceRefresh: false });
    } catch (err) {
      const msg = err?.message || 'OAuth credentials unavailable.';
      await notifyStopError('Colab watcher stopped: OAuth error', msg);
      return finish('error', msg, { exitCode: EXIT_PERMANENT_STOP, lastError: msg });
    }

    let consecutiveTransientErrors = 0;

    while (!signal.aborted) {
      if (maxRounds > 0 && state.round >= maxRounds) {
        return finish('exhausted', `Reached configured max_rounds (${maxRounds}) without acquiring a GPU.`);
      }

      if (state.next_request_at > Date.now() && !(await sleepSafe(state.next_request_at - Date.now()))) break;
      // 1. Always inspect active runtimes before attempting any allocation.
      let activeRuntimes;
      try {
        const rtList = await colabRequest('/v1beta/runtimes', reqOpts);
        activeRuntimes = Array.isArray(rtList?.runtimes) ? rtList.runtimes : [];
      } catch (err) {
        if (signal.aborted) break;
        const msg = err?.message || String(err);
        if (err.fatal) {
          await notifyStopError('Colab watcher stopped: auth/account error', msg);
          return finish('error', 'Stopped due to auth/account restriction.', {
            exitCode: EXIT_PERMANENT_STOP,
            lastError: msg,
          });
        }
        consecutiveTransientErrors++;
        addLog(`Active runtime check failed (${consecutiveTransientErrors}/${MAX_CONSECUTIVE_TRANSIENT_ERRORS}): ${msg}`, 'warn');
        if (consecutiveTransientErrors >= MAX_CONSECUTIVE_TRANSIENT_ERRORS) {
          await notifyStopError('Colab watcher stopped: repeated API failures', msg);
          return finish('error', 'Too many consecutive runtime-check failures.', {
            exitCode: EXIT_PERMANENT_STOP,
            lastError: msg,
          });
        }
        state.next_request_at = Date.now() + Math.max(intervalSec * 1000, err.retryMs || 0);
        persist();
        continue;
      }

      const matchingExisting = activeRuntimes.find((rt) => matchesTargetSpec(rt, targets));
      if (matchingExisting) {
        const sanitized = publicRuntime(matchingExisting);
        state.acquired_runtime = sanitized;
        state.status_text = `Existing target runtime detected (${sanitized.runtimeSpec.accelerator}/${sanitized.runtimeSpec.shape}); stopping without duplicate allocation.`;
        addLog(state.status_text, 'info');
        await notifyAcquired(sanitized, 'Existing active target GPU detected (no duplicate allocation)');
        return finish('acquired', state.status_text);
      }

      state.ntfy_notified_runtime = ''; // A later allocation can reuse the same logical runtime name.
      if (activeRuntimes.length > 0 && !allowMultipleRuntimes) {
        state.existing_runtimes = activeRuntimes.map(publicRuntime);
        const msg = `Found ${activeRuntimes.length} active runtime(s) on this account; stopping to avoid duplicate allocation (set allow_multiple_runtimes=true to override).`;
        await notifyStopError('Colab watcher stopped: existing runtime active', msg);
        return finish('existing', msg, { exitCode: EXIT_OK });
      }

      // 2. Refresh eligible runtime specs before attempting allocations.
      let availableSpecs;
      try {
        const specRes = await colabRequest('/v1beta/runtimespecs', reqOpts);
        availableSpecs = (specRes?.runtimeSpecs || []).map(({ key, eligible }) => ({
          variant: key?.variant || '',
          accelerator: key?.accelerator || '',
          shape: key?.shape || '',
          eligible: eligible === true,
        }));
      } catch (err) {
        if (signal.aborted) break;
        const msg = err?.message || String(err);
        if (err.fatal) {
          await notifyStopError('Colab watcher stopped: auth/account error', msg);
          return finish('error', 'Stopped due to auth/account restriction.', {
            exitCode: EXIT_PERMANENT_STOP,
            lastError: msg,
          });
        }
        consecutiveTransientErrors++;
        addLog(`Runtime specs check failed (${consecutiveTransientErrors}/${MAX_CONSECUTIVE_TRANSIENT_ERRORS}): ${msg}`, 'warn');
        if (consecutiveTransientErrors >= MAX_CONSECUTIVE_TRANSIENT_ERRORS) {
          await notifyStopError('Colab watcher stopped: repeated specs failures', msg);
          return finish('error', 'Too many consecutive specs-check failures.', {
            exitCode: EXIT_PERMANENT_STOP,
            lastError: msg,
          });
        }
        state.next_request_at = Date.now() + Math.max(intervalSec * 1000, err.retryMs || 0);
        persist();
        continue;
      }

      consecutiveTransientErrors = 0;
      const { eligible: eligibleTargets, skipped: skippedTargets } = resolveEligibleTargets(targets, availableSpecs);

      if (eligibleTargets.length === 0) {
        const msg = `None of the configured targets (${policyText}) are currently eligible on this account.`;
        await notifyStopError('Colab watcher stopped: targets ineligible', msg);
        return finish('ineligible', msg, { exitCode: EXIT_PERMANENT_STOP, lastError: msg });
      }
      for (const { target: skipped, otherShapes } of skippedTargets) {
        const note = otherShapes.length ? ` (account only eligible for: ${otherShapes.join(', ')})` : '';
        addLog(`Skipping ${skipped.spec.accelerator}/${skipped.spec.shape}: ineligible on this account${note}.`, 'warn');
      }

      // 3. Execute one bounded round across eligible targets.
      state.round += 1;
      state.round_attempts = 0;
      addLog(`Starting round ${state.round}: ${eligibleTargets.map((t) => `${t.spec.accelerator}/${t.spec.shape} x ${t.attempts}`).join(' -> ')}`);

      for (let tIdx = 0; tIdx < eligibleTargets.length; tIdx++) {
        if (signal.aborted) break;
        const target = eligibleTargets[tIdx];
        const reqSpec = target.spec;
        state.phase = tIdx === 0 ? 'primary' : 'fallback';
        state.active_target = { ...reqSpec, role: target.role };
        let backoffMs = intervalSec * 1000;

        for (let attemptIdx = 1; attemptIdx <= target.attempts; attemptIdx++) {
          if (signal.aborted) break;
          if (state.next_request_at > Date.now() && !(await sleepSafe(state.next_request_at - Date.now()))) break;
          state.request_pending = true;
          state.round_attempts += 1;
          state.total_attempts += 1;
          const rAtt = state.round_attempts;
          state.status_text = `[Round ${state.round} ${reqSpec.accelerator}/${reqSpec.shape}] Attempt ${rAtt}/${state.round_max_attempts}...`;
          persist();

          const createPath = runtimeId
            ? `/v1beta/runtimes?runtimeId=${runtimeId}&requestId=${randomUUID()}`
            : '/v1beta/runtimes';
          let pending = true;
          let op;

          try {
            op = await colabRequest(createPath, {
              ...reqOpts,
              body: { runtimeSpec: { variant: reqSpec.variant, accelerator: reqSpec.accelerator, shape: reqSpec.shape } },
            });
            if (!op || typeof op !== 'object') throw new Error('Missing allocation response.');
          } catch (err) {
            if (err.status >= 400 && err.status < 500 && err.status !== 408) {
              pending = false;
              state.request_pending = false;
            }
            if (signal.aborted && !pending) break;
            const msg = err?.message || String(err);
            state.last_error = msg;

            if (pending) {
              const warnMsg =
                'Submitted runtime allocation did not receive a definitive response. Stopping with phase=unconfirmed; check Colab runtimes before restarting.';
              state.phase = 'unconfirmed';
              persist();
              await notifyStopError('Colab watcher halted: allocation unconfirmed', `${warnMsg}\nError: ${msg}`);
              return finish('unconfirmed', warnMsg, { exitCode: EXIT_PERMANENT_STOP, lastError: msg });
            }
            if (err.fatal) {
              await notifyStopError('Colab watcher stopped: auth/account error', msg);
              return finish('error', 'Stopped due to auth/account restriction.', {
                exitCode: EXIT_PERMANENT_STOP,
                lastError: msg,
              });
            }
            if (!err.capacity && !err.rateLimit) {
              await notifyStopError('Colab watcher stopped: unexpected API error', msg);
              return finish('error', 'Stopped due to unexpected API error.', {
                exitCode: EXIT_PERMANENT_STOP,
                lastError: msg,
              });
            }
            if (err.rateLimit) {
              backoffMs = Math.max(Math.min(backoffMs * 2, MAX_BACKOFF_MS), intervalSec * 1000, err.retryMs || 0);
              state.next_request_at = Date.now() + backoffMs;
              addLog(`R${state.round}#${rAtt} (${reqSpec.accelerator}) rate-limited; backing off ${Math.round(backoffMs / 1000)}s`, 'warn');
            } else {
              backoffMs = intervalSec * 1000;
              addLog(`R${state.round}#${rAtt} (${reqSpec.accelerator}) unavailable: ${msg}`, 'warn');
            }
            op = null;
          }

          if (op && !op.done) {
            state.phase = 'allocating';
            state.status_text = `[Round ${state.round} ${reqSpec.accelerator}] Waiting for Colab allocation operation...`;
            persist();
            try {
              op = await pollOperation(op.name);
            } catch (err) {
              const msg = err?.message || String(err);
              const warnMsg =
                'Lost confirmation while polling an active Colab allocation operation. Stopping with phase=unconfirmed; check Colab runtimes before restarting.';
              state.phase = 'unconfirmed';
              persist();
              await notifyStopError('Colab watcher halted: allocation unconfirmed', `${warnMsg}\nError: ${msg}`);
              return finish('unconfirmed', warnMsg, { exitCode: EXIT_PERMANENT_STOP, lastError: msg });
            }
            if (op.cancelled) {
              const warnMsg =
                'Stopped while a submitted allocation operation was still in progress. Check Colab runtimes to verify whether an instance was assigned.';
              return finish('unconfirmed', warnMsg, { exitCode: EXIT_PERMANENT_STOP });
            }
          }

          if (op && op.error) {
            pending = false;
            state.request_pending = false;
            const err = apiError(op.error.code || 500, op.error);
            const msg = err.message;
            state.last_error = msg;
            if (err.fatal || (!err.capacity && !err.rateLimit)) {
              await notifyStopError('Colab watcher stopped: allocation error', msg);
              return finish('error', 'Allocation operation returned a non-retryable error.', {
                exitCode: EXIT_PERMANENT_STOP,
                lastError: msg,
              });
            }
            if (err.rateLimit) {
              backoffMs = Math.max(intervalSec * 1000, Math.min(backoffMs * 2, MAX_BACKOFF_MS));
              state.next_request_at = Date.now() + backoffMs;
              addLog(`R${state.round}#${rAtt} (${reqSpec.accelerator}) operation rate-limited; backoff ${Math.round(backoffMs / 1000)}s`, 'warn');
            } else {
              backoffMs = intervalSec * 1000;
              addLog(`R${state.round}#${rAtt} (${reqSpec.accelerator}) capacity unavailable (code ${op.error.code ?? 'unknown'}).`, 'warn');
            }
            op = null;
          }

          if (op) {
            const rtObj = op.response?.runtime ?? op.response ?? op;
            if (!rtObj?.name?.startsWith('runtimes/')) {
              const msg = 'Allocation response succeeded without a valid runtime name.';
              state.phase = 'unconfirmed';
              persist();
              await notifyStopError('Colab watcher halted: unexpected response', msg);
              return finish('unconfirmed', msg, { exitCode: EXIT_PERMANENT_STOP, lastError: msg });
            }
            const sanitized = publicRuntime(rtObj);
            state.acquired_runtime = sanitized;
            state.request_pending = false;
            state.phase = 'acquired';
            const okText = `Acquired ${reqSpec.accelerator} (${reqSpec.shape}) on round ${state.round} attempt ${rAtt}.`;
            addLog(okText, 'info');
            await notifyAcquired(sanitized, `Acquired on round ${state.round}`);
            return finish('acquired', okText);
          }

          const moreInTarget = attemptIdx < target.attempts;
          const moreTargets = tIdx + 1 < eligibleTargets.length;
          if (moreInTarget || moreTargets) {
            const waitMs = backoffMs;
            state.status_text = `[Round ${state.round}] Waiting ${Math.round(waitMs / 1000)}s before next attempt...`;
            persist();
            if (!(await sleepSafe(waitMs))) break;
          }
        }
      }

      if (signal.aborted) break;

      // 4. End of round: send a single summary notification, then pause before next round.
      const finalRound = maxRounds > 0 && state.round >= maxRounds;
      state.phase = finalRound ? 'exhausted' : 'cooling_down';
      state.status_text = finalRound
        ? `Round ${state.round}/${maxRounds} finished with no capacity; stopping.`
        : `Round ${state.round} finished (${state.round_attempts} attempts, no capacity); pausing ${roundPauseSec}s...`;
      addLog(state.status_text, 'info');

      const failNotice = await notifyImpl(cfg, {
        event: 'round_failed',
        title: finalRound
          ? `Colab watcher finished ${state.round} round(s) without GPU`
          : `Colab round ${state.round} unavailable, continuing`,
        message: [
          `Policy: ${policyText}`,
          `Round result: ${state.round_attempts} attempts unavailable (total ${state.total_attempts})`,
          `Last status: ${state.last_error || 'No free capacity'}`,
          finalRound
            ? `Next: reached max_rounds (${maxRounds}), stopping cleanly.`
            : `Next: pausing ${roundPauseSec}s before round ${state.round + 1}.`,
          `Time: ${new Date().toISOString()}`,
        ].join('\n'),
        priority: 3,
        tags: ['arrows_counterclockwise'],
      });
      state.ntfy_last_result = { event: 'round_failed', round: state.round, ...failNotice };
      persist();

      if (finalRound) {
        return finish('exhausted', state.status_text);
      }
      if (!(await sleepSafe(roundPauseSec * 1000))) break;
    }

    const reason = deadlineSignal?.aborted
      ? `Reached max_duration_sec (${maxDurationSec}s); stopping cleanly.`
      : state.status_text || 'Stopped cleanly.';
    return finish(deadlineSignal?.aborted ? 'deadline' : 'stopped', reason);
  } finally {
    process.off('SIGINT', sigintHandler);
    process.off('SIGTERM', sigtermHandler);
  }
}

export async function colab_panel_balance({
  signal,
  getAuthHeaders = authHeaders,
  fetchImpl = fetchWithProxy,
  timeoutMs = 10000,
} = {}) {
  // The optional balance endpoint is also used by the original panel.
  const runOnce = async (forceRefresh) => {
    const { Authorization } = await getAuthHeaders({ forceRefresh });
    const timeout = AbortSignal.timeout(timeoutMs);
    const combined = signal ? AbortSignal.any([signal, timeout]) : timeout;
    const res = await fetchImpl('https://colab.research.google.com/tun/m/ccu-info?authuser=0', {
      headers: { Authorization, Accept: 'application/json', 'X-Colab-Client-Agent': 'colab-cli', 'X-Colab-Tunnel': 'Google' },
      redirect: 'error',
      signal: combined,
    });
    if (!res.ok) {
      const err = new Error('Balance lookup failed (HTTP ' + res.status + ').');
      err.status = res.status;
      throw err;
    }
    const text = (await res.text()).replace(/^\)\]\}'\s*/, '');
    try {
      return JSON.parse(text);
    } catch {
      throw new Error('Balance lookup returned non-JSON response.');
    }
  };

  let data;
  try {
    data = await runOnce(false);
  } catch (err) {
    if (err.status === 401 && !signal?.aborted) {
      data = await runOnce(true);
    } else {
      throw err;
    }
  }

  const numOrNull = (v) => (v !== null && v !== undefined && v !== '' && Number.isFinite(Number(v)) ? Number(v) : null);
  if (Array.isArray(data)) {
    const row = data.length === 1 && Array.isArray(data[0]) ? data[0] : data;
    return {
      balance: numOrNull(row[0]),
      hourly_rate: numOrNull(row[1]),
      assignments_count: numOrNull(row[2]),
    };
  }
  const obj = data && typeof data === 'object' ? data : {};
  return {
    balance: numOrNull(obj.currentBalance ?? obj.paidComputeUnitsBalance ?? obj.paidBalance),
    hourly_rate: numOrNull(obj.consumptionRateHourly),
    assignments_count: numOrNull(obj.assignmentsCount),
  };
}

