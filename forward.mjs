// Official google-colab-cli + OpenSSH local port forwarder with VPS watcher takeover. See LICENSE and README.md.
import { execFile, spawn } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { promisify } from 'node:util';
import { resolveNtfyConfig, sendNtfyNotification } from './ntfy.mjs';
import { readJsonFile, writeJsonAtomic } from './oauth.mjs';
import { colabRequest } from './watcher.mjs';

const MAX_RECONNECT_CAP = 10;
const execFileAsync = promisify(execFile);
function capture(command, args, options) {
  const result = execFileAsync(command, args, options);
  result.child.stdin.end();
  return result;
}

function logStderr(level, tag, message) {
  process.stderr.write(`[${new Date().toISOString()}] [colab-forward] [${level}] [${tag}] ${message}\n`);
}

export function sshNullDevice(platform = process.platform) {
  return platform === 'win32' ? 'nul' : '/dev/null';
}

export function assertSafeSessionName(name) {
  const s = String(name || '').trim();
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(s)) {
    throw new Error('Invalid Colab session name: ' + s);
  }
  return s;
}

export function assertSafePathArg(value, label, platform = process.platform) {
  const s = String(value || '').trim();
  if (!s) throw new Error('Missing required path for ' + label);
  if (/[\0\r\n]/.test(s)) throw new Error('Control character not allowed in ' + label);
  if (s.includes('%') || s.includes('${')) throw new Error('OpenSSH expansion is unsupported in ' + label);
  if (platform === 'win32' && /["&|<>^%!]/.test(s)) {
    throw new Error('Unsupported shell metacharacter in Windows path for ' + label);
  }
  return s;
}

export function assertSafeHost(value, label) {
  const s = String(value || '').trim();
  if (!/^[A-Za-z0-9._:-]{1,253}$/.test(s)) {
    throw new Error('Invalid host for ' + label + ': ' + s);
  }
  return s;
}

export function assertSafeUser(value) {
  const s = String(value || '').trim();
  if (!/^[A-Za-z0-9_][A-Za-z0-9._-]{0,63}$/.test(s)) {
    throw new Error('Invalid SSH username: ' + s);
  }
  return s;
}

export function assertSafePort(value, label) {
  const n = Number(value);
  if (!Number.isInteger(n) || n < 1 || n > 65535) {
    throw new Error('Port out of range (1-65535) for ' + label);
  }
  return n;
}

export function assertSafeRemotePath(value) {
  const s = String(value || '').trim();
  if (!s || /[\0\r\n']/.test(s)) {
    throw new Error('Invalid remote state file path.');
  }
  return s;
}

export function quoteProxyArg(arg, platform = process.platform) {
  const s = String(arg);
  if (platform === 'win32') {
    if (!/\s/.test(s)) return s;
    return '"' + s + '"';
  }
  if (/^[A-Za-z0-9_./:=+-]+$/.test(s)) return s;
  return "'" + s.replace(/'/g, "'\\''") + "'";
}

export function findColabCliExe(cfg = {}) {
  const explicit = process.env.COLAB_CLI_BIN || cfg.colab_cli_bin;
  if (explicit) return explicit;
  const candidates = [
    path.join(os.homedir(), '.local', 'bin', process.platform === 'win32' ? 'colab.exe' : 'colab'),
    process.platform === 'win32' ? 'colab.exe' : 'colab',
  ].filter(Boolean);
  for (const c of candidates) {
    if (path.isAbsolute(c) && fs.existsSync(c)) return c;
  }
  return candidates[candidates.length - 1];
}

export function findOpenSshExe(cfg = {}) {
  if (process.env.OPENSSH_BIN) return process.env.OPENSSH_BIN;
  if (cfg.ssh_bin) return cfg.ssh_bin;
  if (process.platform === 'win32') {
    const sysSsh = path.join(process.env.SystemRoot || 'C:\\Windows', 'System32', 'OpenSSH', 'ssh.exe');
    if (fs.existsSync(sysSsh)) return sysSsh;
  }
  return 'ssh';
}

export function findDefaultSshIdentity(cfg = {}) {
  const explicit = String(process.env.COLAB_SSH_IDENTITY || cfg.ssh_identity || '').trim();
  if (explicit) return explicit;
  return path.join(os.homedir(), '.ssh', 'colab_ed25519');
}

export function defaultColabCliStorePath(cfg = {}) {
  return (
    process.env.COLAB_CLI_CONFIG ||
    cfg.colab_cli_config ||
    path.join(os.homedir(), '.config', 'colab-cli', 'sessions.json')
  );
}

export function buildProxyCommand(
  {
    colabBin,
    usePublicApi = true,
    colabConfigPath = '',
    sessionName,
    identity,
  },
  platform = process.platform
) {
  const safeBin = assertSafePathArg(colabBin, 'colab_cli_bin', platform);
  const safeSession = assertSafeSessionName(sessionName);
  const safeIdentity = assertSafePathArg(identity, 'ssh_identity', platform);
  const parts = [safeBin];
  if (colabConfigPath) {
    parts.push('--config', assertSafePathArg(colabConfigPath, 'colab_cli_config', platform));
  }
  if (usePublicApi) parts.push('--public-api');
  parts.push('ssh', '--proxy-mode', '-s', safeSession, '--identity', safeIdentity);
  parts.push('--colab-internal-mode', 'cmd');
  return parts.map((p) => quoteProxyArg(p, platform)).join(' ');
}

export function buildSshForwardArgs(
  {
    colabBin,
    usePublicApi = true,
    colabConfigPath = '',
    sessionName,
    identity,
    bindHost = '127.0.0.1',
    bindPort = 30000,
    remotePort = 30000,
  },
  platform = process.platform
) {
  const safeBindHost = assertSafeHost(bindHost, 'bind_host');
  const safeBindPort = assertSafePort(bindPort, 'bind_port');
  const safeRemotePort = assertSafePort(remotePort, 'remote_port');
  const safeIdentity = assertSafePathArg(identity, 'ssh_identity', platform);
  const proxyCmd = buildProxyCommand(
    { colabBin, usePublicApi, colabConfigPath, sessionName, identity: safeIdentity },
    platform
  );
  return [
    '-o', `ProxyCommand=${proxyCmd}`,
    // Ephemeral Colab runtime containers rotate host keys per allocation; transport is authenticated by colab --proxy-mode over HTTPS/WSS.
    '-o', 'StrictHostKeyChecking=no',
    '-o', `UserKnownHostsFile=${sshNullDevice(platform)}`,
    '-o', 'ControlMaster=no',
    '-o', 'ControlPath=none',
    '-o', 'IdentitiesOnly=yes',
    '-o', 'BatchMode=yes',
    '-o', 'LogLevel=DEBUG1',
    '-i', safeIdentity,
    '-N',
    '-o', 'ExitOnForwardFailure=yes',
    '-o', 'ServerAliveInterval=30',
    '-o', 'ServerAliveCountMax=3',
    '-L', `${safeBindHost === '::1' ? '[::1]' : safeBindHost}:${safeBindPort}:127.0.0.1:${safeRemotePort}`,
    'root@colab-runtime',
  ];
}

export function parseColabSessionsOutput(stdout) {
  // Format: [name] endpoint | Hardware: X | Shape: Y | Variant: Z[ | Status: W]
  const sessions = [];
  for (const rawLine of String(stdout || '').split(/\r?\n/)) {
    const trimmed = rawLine.trim();
    const m = trimmed.match(/^\[([^\]]+)\]\s+(\S+)\s+\|\s+Hardware:\s+([^|]+)\|\s+Shape:\s+([^|]+)\|\s+Variant:\s+([^|]+)/);
    if (!m) continue;
    const statusMatch = trimmed.match(/\|\s+Status:\s+([^|]+)$/);
    sessions.push({
      name: m[1].trim(),
      endpoint: m[2].trim(),
      hardware: m[3].trim(),
      shape: m[4].trim(),
      variant: m[5].trim(),
      status: statusMatch ? statusMatch[1].trim() : '',
      raw: trimmed,
    });
  }
  return sessions;
}

function isUsableSessionStatus(session) {
  return !/stopped|expired|terminated|disconnected|inactive/i.test(String(session?.status || ''));
}

export async function runColabSessionsList(opts, usePublicApi, signal) {
  const args = [];
  if (opts.colabConfigPath) args.push('--config', opts.colabConfigPath);
  if (usePublicApi) args.push('--public-api');
  args.push('sessions');
  const res = await capture(opts.colabBin, args, {
    encoding: 'utf8',
    timeout: 25000,
    windowsHide: true,
    signal,
  });
  return {
    sessions: parseColabSessionsOutput(res.stdout || ''),
  };
}

export async function fetchVpsWatcherState(opts, signal) {
  if (!opts.vpsHost) throw new Error('vps_host is not configured.');
  const host = assertSafeHost(opts.vpsHost, 'vps_host');
  const port = assertSafePort(opts.vpsPort || 22, 'vps_port');
  const user = assertSafeUser(opts.vpsUser || 'root');
  const remotePath = assertSafeRemotePath(opts.vpsStatePath || '/opt/orca-colab/state.json');

  const args = [
    '-o', 'BatchMode=yes',
    '-o', 'StrictHostKeyChecking=yes',
    '-o', 'ConnectTimeout=8',
    '-p', String(port),
  ];
  if (opts.vpsSshKey) {
    args.push('-o', 'IdentitiesOnly=yes', '-i', assertSafePathArg(opts.vpsSshKey, 'vps_ssh_key'));
  }
  args.push(`${user}@${host}`, `cat -- '${remotePath}'`);

  const res = await capture(opts.sshBin, args, {
    encoding: 'utf8',
    timeout: 15000,
    windowsHide: true,
    signal,
  }).catch(err => { throw new Error('VPS state read failed (' + (err.code ?? 'SSH error') + ').'); });
  return JSON.parse(res.stdout);
}

export function readWatcherState(opts, signal) {
  if (opts.stateFile) {
    const data = readJsonFile(opts.stateFile, null);
    if (!data) throw new Error('Watcher state file not found: ' + opts.stateFile);
    return data;
  }
  if (opts.vpsHost) {
    return fetchVpsWatcherState(opts, signal);
  }
  return null;
}

// Each forward owns its CLI state file. Other sessions cannot change this alias.
function writeForwardSession(file, rt) {
  const info = rt.connectionInfo;
  if (!info?.token || !info.url || new URL(info.url).protocol !== 'https:') {
    throw new Error('Colab returned incomplete runtime connection information.');
  }
  const spec = rt.runtimeSpec;
  const entry = {
    name: 'forward', token: info.token, url: info.url,
    endpoint: info.endpoint || rt.name.slice('runtimes/'.length),
    token_expires_at: info.expireTime || null, variant: 'GPU', accelerator: spec.accelerator,
    machine_shape: spec.shape === 'SHAPE_HIGHMEM' ? 'HIGH_RAM' : 'STANDARD',
  };
  writeJsonAtomic(file, { forward: entry });
}

function identifiers(rt) {
  return [rt?.name?.replace(/^runtimes\//, ''), rt?.connectionInfo?.endpoint, rt?.endpoint].filter(Boolean);
}

async function acquiredState(opts, signal) {
  if (!opts.stateFile && !opts.vpsHost) {
    if (opts.waitVps) throw new Error('--wait-vps requires a watcher state file or VPS host.');
    return null;
  }
  let readFailures = 0;
  const terminal = ['existing', 'error', 'ineligible', 'unconfirmed', 'exhausted', 'stopped', 'deadline'];
  while (true) {
    signal.throwIfAborted();
    let state;
    try {
      state = await readWatcherState(opts, signal);
      readFailures = 0;
    } catch (err) {
      if (!opts.waitVps || ++readFailures > 5) throw err;
      logStderr('WARN', 'watcher', 'State read failed (' + readFailures + '/5).');
      await delay(opts.statusPollSec * 1000, undefined, { signal });
      continue;
    }
    if (state?.phase === 'acquired' && identifiers(state.acquired_runtime).length) return state.acquired_runtime;
    if (!opts.waitVps || terminal.includes(state?.phase)) {
      throw new Error('Watcher has no acquired runtime (phase=' + (state?.phase || 'unknown') + ').');
    }
    await delay(opts.statusPollSec * 1000, undefined, { signal });
  }
}

export async function resolveTakeoverSession(opts, { signal } = {}) {
  const expected = await acquiredState(opts, signal);
  const pins = [opts.runtimeName?.replace(/^runtimes\//, ''), ...identifiers(expected)].filter(Boolean);
  if (opts.colabSession) {
    const listed = await runColabSessionsList(opts, opts.usePublicApi, signal);
    const match = listed.sessions.find(s => s.name === opts.colabSession && isUsableSessionStatus(s));
    if (!match) throw new Error('Selected CLI session is not active.');
    pins.push(match.endpoint);
  }
  const { runtimes = [] } = await colabRequest('/v1beta/runtimes', { signal });
  const matches = runtimes.filter(rt => rt.runtimeSpec?.variant === 'VARIANT_GPU' &&
    pins.every(pin => identifiers(rt).includes(pin)));
  if (matches.length !== 1) throw new Error('Select exactly one active GPU with --runtime, --state-file or --session.');
  const rt = matches[0];
  if (!/^runtimes\/[a-z][a-z0-9-]{0,62}$/.test(rt.name)) throw new Error('Invalid runtime resource name.');
  const host = rt.connectionInfo?.url ? new URL(rt.connectionInfo.url).host : null;
  if (expected?.host && host && expected.host !== host) throw new Error('Watcher and runtime connection hosts differ.');
  return { name: rt.name, endpoint: identifiers(rt)[0], host: expected?.host || host, hardware: rt.runtimeSpec.accelerator, shape: rt.runtimeSpec.shape };
}

function probeTcpPort(host, port, timeoutMs = 2000) {
  return new Promise((resolve) => {
    const socket = net.createConnection({ host, port });
    const done = (ok) => {
      socket.removeAllListeners();
      socket.destroy();
      resolve(ok);
    };
    socket.setTimeout(timeoutMs, () => done(false));
    socket.once('connect', () => done(true));
    socket.once('error', () => done(false));
  });
}

async function waitForForwardReady(child, opts, getExited, isConnected, signal) {
  const deadline = Date.now() + opts.readyTimeoutSec * 1000;
  let tcpSeenAt = 0;

  while (Date.now() < deadline) {
    if (signal.aborted) return false;
    const exited = getExited();
    if (exited) {
      throw new Error(
        `OpenSSH local forward exited early (code=${exited.code}, signal=${exited.signal}).`
      );
    }

    // OpenSSH enters the session loop after authenticating and setting up the local listener.
    if (!isConnected()) {
      await delay(200, undefined, { signal });
      continue;
    }
    if (opts.healthPath) {
      try {
        const headers = opts.healthToken ? { Authorization: 'Bearer ' + opts.healthToken } : {};
        const cleanPath = opts.healthPath.startsWith('/') ? opts.healthPath : '/' + opts.healthPath;
        const res = await fetch(`http://${opts.bindHost === '::1' ? '[::1]' : opts.bindHost}:${opts.bindPort}${cleanPath}`, {
          headers,
          redirect: 'error',
          signal: AbortSignal.any([signal, AbortSignal.timeout(3000)]),
        });
        if (res.ok) return true;
      } catch {}
    } else {
      const tcpOk = await probeTcpPort(opts.bindHost, opts.bindPort, 1500);
      if (tcpOk) {
        if (!tcpSeenAt) tcpSeenAt = Date.now();
        // Wait 2s after local bind so handshake errors (e.g. HTTP 429) surface before reporting ready.
        if (Date.now() - tcpSeenAt >= 2000 && !getExited()) return true;
      }
    }

    try {
      await delay(1000, undefined, { signal });
    } catch {
      return false;
    }
  }

  throw new Error(
    `OpenSSH forward did not become ready on ${opts.bindHost}:${opts.bindPort} within ${opts.readyTimeoutSec}s.`
  );
}

export function resolveForwardOptions(cfg = {}, cli = {}) {
  let bindHost = assertSafeHost(cli.bindHost || process.env.COLAB_FORWARD_BIND_HOST || cfg.bind_host || '127.0.0.1', 'bind_host');
  if (bindHost === 'localhost') bindHost = '127.0.0.1';
  if (!['127.0.0.1', '::1'].includes(bindHost)) throw new Error('Forward requires a loopback bind address.');
  const bindPort = assertSafePort(cli.bindPort ?? process.env.COLAB_FORWARD_BIND_PORT ?? cfg.bind_port ?? 30000, 'bind_port');
  const remotePort = assertSafePort(cli.remotePort ?? process.env.COLAB_FORWARD_REMOTE_PORT ?? cfg.remote_port ?? bindPort, 'remote_port');
  const maxReconnects = Math.max(0, Math.min(MAX_RECONNECT_CAP, Math.round(Number(cli.maxReconnects ?? cfg.max_reconnects ?? 6) || 0)));
  const reconnectDelaySec = Math.max(5, Math.min(300, Math.round(Number(cli.reconnectDelaySec ?? cfg.reconnect_delay_sec ?? 15) || 15)));
  const readyTimeoutSec = Math.max(5, Math.min(120, Math.round(Number(cli.readyTimeoutSec ?? cfg.ready_timeout_sec ?? 30) || 30)));
  const statusPollSec = Math.max(1, Math.min(300, Math.round(Number(cli.statusPollSec ?? cfg.status_poll_interval_sec ?? 5) || 5)));

  return {
    bindHost,
    bindPort,
    remotePort,
    colabBin: findColabCliExe(cfg),
    sshBin: findOpenSshExe(cfg),
    colabConfigPath: String(cli.colabConfigPath || process.env.COLAB_CLI_CONFIG || cfg.colab_cli_config || '').trim(),
    sshIdentity: String(cli.sshIdentity || findDefaultSshIdentity(cfg)).trim(),
    colabSession: String(cli.colabSession || process.env.COLAB_SESSION_NAME || cfg.colab_session || '').trim(),
    runtimeName: String(cli.runtimeName || process.env.COLAB_RUNTIME_NAME || '').trim(),
    usePublicApi: cli.usePublicApi ?? (process.env.COLAB_PUBLIC_API !== '0' && cfg.colab_public_api !== false),
    stateFile: String(cli.stateFile || '').trim(),
    vpsHost: String((cli.runtimeName || cli.colabSession) && !cli.vpsHost && !cli.stateFile && !cli.waitVps ? '' : cli.vpsHost || process.env.COLAB_VPS_HOST || cfg.vps_host || '').trim(),
    vpsPort: Number(cli.vpsPort ?? process.env.COLAB_VPS_PORT ?? cfg.vps_port ?? 22),
    vpsUser: String(cli.vpsUser || process.env.COLAB_VPS_USER || cfg.vps_user || 'root').trim(),
    vpsSshKey: String(cli.vpsSshKey || process.env.COLAB_VPS_SSH_KEY || cfg.vps_ssh_key || '').trim(),
    vpsStatePath: String(cli.vpsStatePath || process.env.COLAB_VPS_STATE_PATH || cfg.vps_state_path || '/opt/orca-colab/state.json').trim(),
    waitVps: Boolean(cli.waitVps),
    statusPollSec,
    healthPath: String(cli.healthPath ?? process.env.COLAB_FORWARD_HEALTH_PATH ?? cfg.health_path ?? '').trim(),
    healthToken: String(cli.healthToken ?? process.env.COLAB_FORWARD_HEALTH_TOKEN ?? '').trim(),
    readyTimeoutSec,
    maxReconnects,
    reconnectDelaySec,
    notifyNtfy: Boolean(cli.notifyNtfy),
    dryRun: Boolean(cli.dryRun),
  };
}

export async function runForward(cfg = {}, cli = {}) {
  const opts = resolveForwardOptions(cfg, cli);
  const ntfyInfo = resolveNtfyConfig(cfg);

  if (opts.dryRun) {
    return {
      exitCode: 0,
      info: {
        ok: true,
        dry_run: true,
        transport: 'official-google-colab-cli-openssh',
        bind: `${opts.bindHost}:${opts.bindPort}`,
        remote_target: `127.0.0.1:${opts.remotePort}`,
        colab_cli_bin: opts.colabBin,
        openssh_bin: opts.sshBin,
        ssh_identity: opts.sshIdentity,
        ssh_identity_present: Boolean(opts.sshIdentity && fs.existsSync(opts.sshIdentity)),
        use_public_api: opts.usePublicApi,
        health_path: opts.healthPath || null,
        max_reconnects: opts.maxReconnects,
        reconnect_delay_sec: opts.reconnectDelaySec,
        takeover: {
          state_file: opts.stateFile || null,
          vps_host: opts.vpsHost || null,
          vps_port: opts.vpsPort,
          vps_user: opts.vpsUser,
          vps_state_path: opts.vpsStatePath,
          wait_vps: opts.waitVps,
        },
        ntfy_configured: Boolean(ntfyInfo.topic),
      },
    };
  }

  if (!opts.sshIdentity || !fs.existsSync(opts.sshIdentity)) {
    throw new Error(
      `SSH identity file not found: ${opts.sshIdentity || '(empty)'}. Generate one with: ssh-keygen -t ed25519 -f ~/.ssh/colab_ed25519`
    );
  }

  const controller = new AbortController();
  const { signal } = controller;
  let activeChild = null;
  const onSig = (sigName) => {
    logStderr('INFO', 'forward', `Received ${sigName}; closing OpenSSH forward cleanly (remote runtime untouched).`);
    controller.abort(new Error(sigName));
    if (activeChild) {
      try { activeChild.kill(); } catch {}
    }
  };
  const sigintHandler = () => onSig('SIGINT');
  const sigtermHandler = () => onSig('SIGTERM');
  const externalStop = () => onSig('stop');
  if (cli.signal) cli.signal.addEventListener('abort', externalStop, { once: true });
  else {
    process.on('SIGINT', sigintHandler);
    process.on('SIGTERM', sigtermHandler);
  }

  let storeDir;
  try {
    if (cli.signal?.aborted) return { exitCode: 0 };
    const pinnedSession = await resolveTakeoverSession(opts, { signal });
    storeDir = fs.mkdtempSync(path.join(path.resolve(os.tmpdir()), 'colab-forward-'));
    const storeFile = path.join(storeDir, 'sessions.json');
    const pinnedEndpoint = pinnedSession.endpoint;
    let consecutiveFailures = 0;

    while (!signal.aborted) {
      // GET refreshes the short-lived proxy token and confirms the same physical host before every launch.
      let rt;
      try {
        rt = await colabRequest('/v1beta/' + pinnedSession.name, { signal });
      } catch (err) {
        if (signal.aborted || err.fatal || (err.status && err.status < 500 && !err.rateLimit) ||
            consecutiveFailures >= opts.maxReconnects) throw err;
        consecutiveFailures++;
        const waitMs = Math.max(opts.reconnectDelaySec * 1000, err.retryMs || 0);
        if (waitMs > 2147483647) throw err;
        logStderr('WARN', 'forward', 'Could not confirm the pinned runtime; waiting before the next read-only check.');
        await delay(waitMs, undefined, { signal });
        continue;
      }
      const host = rt.connectionInfo?.url && new URL(rt.connectionInfo.url).host;
      if (rt.name !== pinnedSession.name || !host || (pinnedSession.host && pinnedSession.host !== host)) {
        throw new Error('Pinned runtime changed or ended. Forward stopped.');
      }
      pinnedSession.host = host;
      if (await probeTcpPort(opts.bindHost, opts.bindPort)) throw new Error('Local forwarding port is already occupied.');
      writeForwardSession(storeFile, rt);
      const sshArgs = buildSshForwardArgs({
        colabBin: opts.colabBin,
        usePublicApi: opts.usePublicApi,
        colabConfigPath: storeFile,
        sessionName: 'forward',
        identity: opts.sshIdentity,
        bindHost: opts.bindHost,
        bindPort: opts.bindPort,
        remotePort: opts.remotePort,
      });

      const startedAt = Date.now();
      const child = spawn(opts.sshBin, sshArgs, { stdio: ['ignore', 'pipe', 'pipe'], windowsHide: true });
      activeChild = child;

      let connectionReady = false;
      let stderrBuf = '';
      let exited = null;
      child.stderr.on('data', (buf) => {
        const txt = buf.toString('utf8');
        stderrBuf = (stderrBuf + txt).slice(-8192);
        connectionReady ||= /Entering interactive session\./.test(stderrBuf);
        // Diagnostics can contain signed proxy URLs. Keep them local to the readiness check.
      });
      child.stdout.on('data', (buf) => process.stderr.write(buf.toString('utf8')));
      const exitPromise = new Promise((resolve) => {
        child.on('exit', (code, sig) => {
          exited = { code, signal: sig };
          resolve(exited);
        });
        child.on('error', (err) => {
          stderrBuf += '\n' + err.message;
          exited = { code: -1, signal: null };
          resolve(exited);
        });
      });

      let ready = false;
      try {
        ready = await waitForForwardReady(child, opts, () => exited, () => connectionReady, signal);
      } catch (err) {
        try { child.kill(); } catch {}
        await exitPromise;
        activeChild = null;
        if (signal.aborted) break;

        consecutiveFailures++;
        const is429 = /HTTP 429|Already-active SSH session/i.test(stderrBuf + ' ' + err.message);
        logStderr('WARN', 'forward', err.message);
        if (opts.maxReconnects === 0 || consecutiveFailures > opts.maxReconnects) {
          throw err;
        }
        const waitSec = is429 ? Math.max(opts.reconnectDelaySec, 35) : opts.reconnectDelaySec;
        logStderr('WARN', 'forward', `Waiting ${waitSec}s before bounded reconnect ${consecutiveFailures}/${opts.maxReconnects} to pinned runtime ${pinnedEndpoint}...`);
        try { await delay(waitSec * 1000, undefined, { signal }); } catch { break; }
        continue;
      }

      if (!ready || signal.aborted) {
        try { child.kill(); } catch {}
        await exitPromise;
        activeChild = null;
        break;
      }

      const info = {
        ok: true,
        transport: 'official-google-colab-cli-openssh',
        bind: `${opts.bindHost}:${opts.bindPort}`,
        remote_target: `127.0.0.1:${opts.remotePort}`,
        session: pinnedSession.name,
        endpoint: pinnedEndpoint,
        hardware: pinnedSession.hardware,
        shape: pinnedSession.shape,
        ssh_pid: child.pid,
        started_at: new Date().toISOString(),
      };
      if (cli.onStatus) cli.onStatus(info);
      else process.stdout.write(JSON.stringify(info) + '\n');
      logStderr('INFO', 'forward', `Listening on ${info.bind} -> Colab [${info.session}] (${info.hardware}, remote 127.0.0.1:${opts.remotePort})`);

      const exitInfo = await exitPromise;
      activeChild = null;
      cli.onStatus?.(null);
      if (signal.aborted) break;

      const uptimeSec = Math.round((Date.now() - startedAt) / 1000);
      if (uptimeSec >= 120) consecutiveFailures = 0;
      consecutiveFailures++;

      logStderr('WARN', 'forward', `OpenSSH forward disconnected after ${uptimeSec}s (code=${exitInfo.code}, signal=${exitInfo.signal}).`);

      if (opts.maxReconnects === 0 || consecutiveFailures > opts.maxReconnects) {
        if (opts.notifyNtfy) {
          await sendNtfyNotification(cfg, {
            event: 'forward_event',
            title: `Colab SSH forward closed (${pinnedSession.hardware})`,
            message: `Session: ${pinnedSession.name} (${pinnedEndpoint})\nUptime: ${uptimeSec}s\nExit: code=${exitInfo.code}, signal=${exitInfo.signal}`,
            priority: 3,
            tags: ['electric_plug'],
          });
        }
        return { exitCode: exitInfo.code === 0 ? 0 : 1, info };
      }

      const is429 = /HTTP 429|Already-active SSH session/i.test(stderrBuf);
      const waitSec = is429 ? Math.max(opts.reconnectDelaySec, 35) : opts.reconnectDelaySec;
      logStderr('INFO', 'forward', `Checking pinned runtime ${pinnedEndpoint} before reconnect ${consecutiveFailures}/${opts.maxReconnects} (waiting ${waitSec}s)...`);
      try { await delay(waitSec * 1000, undefined, { signal }); } catch { break; }


    }

    return { exitCode: 0 };
  } catch (err) {
    if (signal.aborted) return { exitCode: 0 };
    if (opts.notifyNtfy) {
      await sendNtfyNotification(cfg, { event: 'forward_event', title: 'Colab SSH forward stopped', message: 'Forward failed. Check the local terminal for details.', priority: 4 });
    }
    throw err;
  } finally {
    cli.signal?.removeEventListener('abort', externalStop);
    process.off('SIGINT', sigintHandler);
    process.off('SIGTERM', sigtermHandler);
    if (activeChild) {
      try { activeChild.kill(); } catch {}
    }
    if (storeDir && path.dirname(storeDir) === path.resolve(os.tmpdir()) && /^colab-forward-[A-Za-z0-9._-]{6,}$/.test(path.basename(storeDir))) {
      fs.rmSync(storeDir, { recursive: true, force: true, maxRetries: 4, retryDelay: 100 });
    }
  }
}
