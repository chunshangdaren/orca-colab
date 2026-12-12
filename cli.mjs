#!/usr/bin/env node
// Unified CLI for Colab multi-round GPU watcher, ntfy notifier, and OpenSSH local port forwarder. See LICENSE and README.md.
import fs from 'node:fs';
import path from 'node:path';
import { sendNtfyNotification } from './ntfy.mjs';
import { login, readJsonFile, resolveDataDir } from './oauth.mjs';
import { EXIT_OK, resolveWatcherPaths, runWatcher } from './watcher.mjs';

const VERSION = '0.1.0';

const USAGE = `orca-colab-ops v${VERSION}

Usage: node cli.mjs <command> [options]

Commands:
  ui          Launch the local browser dashboard
  deploy-vps  Set up a VPS and start the watcher service
  login       Authenticate with Google OAuth2 (PKCE) and store token.json
  ui options: --port 8787 --no-open --config PATH
  deploy-vps options: --host HOST --port 22 --user USER --config PATH
  watch       Run multi-round Colab GPU watcher daemon with state.json and ntfy
  notify      Send a test or custom ntfy notification
  forward     Forward a remote port on an active Colab runtime via official google-colab-cli + OpenSSH
  status      Show local watcher state.json
  vps-status  Read and print remote VPS watcher state.json over SSH

Common options:
  --config <path>          Path to JSON config file (default: COLAB_OPS_CONFIG or <dataDir>/config.json)
  -h, --help               Show this help

login options:
  --no-open                Print OAuth URL without launching a browser

watch options:
  --state <path>           Path to watcher state.json
  --max-rounds <int>       Stop after N rounds (0 = unlimited until acquired/stopped)
  --max-duration <sec>     Stop after N seconds (0 = unlimited)
  --ack-unconfirmed        Acknowledge a previous phase=unconfirmed state after checking Colab
  --dry-run                Print resolved watcher settings without calling Colab

notify options:
  --test                   Send a test notification to the configured ntfy topic
  --title <text>           Notification title
  --message <text>         Notification body
  --priority <1-5>         ntfy priority (default: 3)
  --tags <csv>             Comma-separated ntfy tags

forward options:
  --session <name>         Existing google-colab-cli session name used to identify the pinned runtime
  --runtime <name|id>      Specific active Colab runtime name or endpoint to pin
  --bind-host <host>       Local bind address (default: 127.0.0.1)
  --bind-port <port>       Local listening port (default: 30000)
  --remote-port <port>     Remote port on the Colab runtime (default: 30000)
  --identity <path>        SSH private key path for Colab SSH (default: ~/.ssh/colab_ed25519)
  --colab-config <path>    Custom google-colab-cli sessions.json path
  --no-public-api          Start google-colab-cli without --public-api
  --state-file <path>      Read local watcher state.json to find the acquired runtime
  --vps-host <host>        Read remote watcher state.json from this VPS over SSH
  --vps-port <port>        VPS SSH port (default: 22)
  --vps-user <user>        VPS SSH user (default: root)
  --vps-key <path>         SSH private key for VPS access
  --vps-state-path <path>  Remote state.json path on the VPS
  --wait-vps               Wait until watcher state.json reaches phase=acquired
  --poll-sec <sec>         Poll interval when waiting for watcher state (default: 5)
  --health-path <path>     Optional HTTP GET path on local forwarded port (e.g. /v1/models)
  --health-token <token>   Optional Bearer token for --health-path check
  --ready-timeout <sec>    Seconds to wait for forward readiness (default: 30)
  --max-reconnects <int>   Bounded same-runtime reconnects after unexpected drop (0-10, default: 6)
  --reconnect-delay <sec>  Delay before reconnect attempt (default: 15)
  --notify-ntfy            Send ntfy notice if forward stops unexpectedly
  --dry-run                Print resolved forward settings without spawning SSH`;

function parseFlags(argv, valueFlags, boolFlags) {
  const values = {};
  const bools = {};
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '-h' || arg === '--help') {
      bools.help = true;
      continue;
    }
    if (valueFlags.has(arg)) {
      if (i + 1 >= argv.length) throw new Error('Missing value for option: ' + arg);
      values[arg] = argv[++i];
      continue;
    }
    if (boolFlags.has(arg)) {
      bools[arg] = true;
      continue;
    }
    throw new Error('Unknown argument: ' + arg);
  }
  return { values, bools };
}

function loadConfig(explicitPath) {
  if (explicitPath) {
    if (!fs.existsSync(explicitPath)) throw new Error('Config file not found: ' + explicitPath);
    return readJsonFile(explicitPath, {}) || {};
  }
  const candidates = [
    process.env.COLAB_OPS_CONFIG,
    path.join(resolveDataDir(), 'config.json'),
    path.join(process.cwd(), 'config.json'),
  ].filter(Boolean);
  for (const file of candidates) {
    if (fs.existsSync(file)) return readJsonFile(file, {}) || {};
  }
  return {};
}

async function main() {
  const argv = process.argv.slice(2);
  const cmd = argv[0];
  if (!cmd || cmd === '-h' || cmd === '--help' || cmd === 'help') {
    console.log(USAGE);
    return;
  }
  if (cmd === '--version' || cmd === '-v') {
    console.log(VERSION);
    return;
  }

  const rest = argv.slice(1);

  if (cmd === 'ui' || cmd === 'deploy-vps') {
    const { values, bools } = parseFlags(rest,
      new Set(cmd === 'ui' ? ['--port', '--config'] : ['--host', '--port', '--user', '--config']),
      new Set(cmd === 'ui' ? ['--no-open'] : []));
    if (bools.help) { console.log(USAGE); return; }
    const configPath = values['--config'] || process.env.COLAB_OPS_CONFIG || path.join(resolveDataDir(), 'config.json');
    if (cmd === 'ui') {
      const { startUi } = await import('./ui-server.mjs');
      await startUi({ port: Number(values['--port'] ?? 8787), noOpen: bools['--no-open'], configPath });
    } else {
      const { deployInteractive } = await import('./vps-deploy.mjs');
      await deployInteractive({ host: values['--host'], port: Number(values['--port'] ?? 22), user: values['--user'], configPath });
    }
    return;
  }
  if (cmd === 'login') {
    const { bools } = parseFlags(rest, new Set(), new Set(['--no-open']));
    if (bools.help) {
      console.log(USAGE);
      return;
    }
    await login({ openBrowser: !bools['--no-open'] });
    return;
  }

  if (cmd === 'watch') {
    const { values, bools } = parseFlags(
      rest,
      new Set(['--config', '--state', '--max-rounds', '--max-duration']),
      new Set(['--ack-unconfirmed', '--dry-run'])
    );
    if (bools.help) {
      console.log(USAGE);
      return;
    }
    const cfg = loadConfig(values['--config']);
    const result = await runWatcher(cfg, {
      statePath: values['--state'],
      maxRoundsOverride: values['--max-rounds'],
      maxDurationOverride: values['--max-duration'],
      ackUnconfirmed: Boolean(bools['--ack-unconfirmed']),
      dryRun: Boolean(bools['--dry-run']),
    });
    if (bools['--dry-run']) {
      console.log(JSON.stringify(result.state, null, 2));
    }
    if (result.exitCode !== EXIT_OK) process.exitCode = result.exitCode;
    return;
  }

  if (cmd === 'notify') {
    const { values, bools } = parseFlags(
      rest,
      new Set(['--config', '--title', '--message', '--priority', '--tags']),
      new Set(['--test'])
    );
    if (bools.help) {
      console.log(USAGE);
      return;
    }
    const cfg = loadConfig(values['--config']);
    const isTest = Boolean(bools['--test']) || (!values['--title'] && !values['--message']);
    const tags = values['--tags']
      ? values['--tags'].split(',').map((s) => s.trim()).filter(Boolean)
      : isTest
        ? ['white_check_mark', 'computer']
        : [];
    const res = await sendNtfyNotification(cfg, {
      title: values['--title'] || 'Colab GPU Ops Notification Test',
      message:
        values['--message'] ||
        `ntfy channel is reachable.\nTime: ${new Date().toISOString()}`,
      priority: values['--priority'] ? Number(values['--priority']) : 3,
      tags,
    });
    console.log(JSON.stringify(res));
    if (!res.ok) process.exitCode = 1;
    return;
  }

  if (cmd === 'status') {
    const { values, bools } = parseFlags(rest, new Set(['--config', '--state']), new Set());
    if (bools.help) {
      console.log(USAGE);
      return;
    }
    const cfg = loadConfig(values['--config']);
    const { statePath } = resolveWatcherPaths(cfg, { statePath: values['--state'] });
    const state = readJsonFile(statePath, null);
    if (!state) {
      console.log(JSON.stringify({ ok: false, error: 'State file not found', state_path: statePath }, null, 2));
      process.exitCode = 1;
      return;
    }
    console.log(JSON.stringify(state, null, 2));
    return;
  }

  if (cmd === 'vps-status') {
    const { fetchVpsWatcherState, resolveForwardOptions } = await import('./forward.mjs');
    const { values, bools } = parseFlags(
      rest,
      new Set(['--config', '--vps-host', '--vps-port', '--vps-user', '--vps-key', '--vps-state-path']),
      new Set()
    );
    if (bools.help) {
      console.log(USAGE);
      return;
    }
    const cfg = loadConfig(values['--config']);
    const opts = resolveForwardOptions(cfg, {
      vpsHost: values['--vps-host'],
      vpsPort: values['--vps-port'],
      vpsUser: values['--vps-user'],
      vpsSshKey: values['--vps-key'],
      vpsStatePath: values['--vps-state-path'],
    });
    const state = await fetchVpsWatcherState(opts);
    console.log(JSON.stringify(state, null, 2));
    return;
  }

  if (cmd === 'forward') {
    const { runForward } = await import('./forward.mjs');
    const { values, bools } = parseFlags(
      rest,
      new Set([
        '--config',
        '--session',
        '--runtime',
        '--bind-host',
        '--bind-port',
        '--remote-port',
        '--identity',
        '--colab-config',
        '--state-file',
        '--vps-host',
        '--vps-port',
        '--vps-user',
        '--vps-key',
        '--vps-state-path',
        '--poll-sec',
        '--health-path',
        '--health-token',
        '--ready-timeout',
        '--max-reconnects',
        '--reconnect-delay',
      ]),
      new Set(['--no-public-api', '--wait-vps', '--notify-ntfy', '--dry-run'])
    );
    if (bools.help) {
      console.log(USAGE);
      return;
    }
    const cfg = loadConfig(values['--config']);
    const res = await runForward(cfg, {
      colabSession: values['--session'],
      runtimeName: values['--runtime'],
      bindHost: values['--bind-host'],
      bindPort: values['--bind-port'],
      remotePort: values['--remote-port'],
      sshIdentity: values['--identity'],
      colabConfigPath: values['--colab-config'],
      usePublicApi: bools['--no-public-api'] ? false : undefined,
      stateFile: values['--state-file'],
      vpsHost: values['--vps-host'],
      vpsPort: values['--vps-port'],
      vpsUser: values['--vps-user'],
      vpsSshKey: values['--vps-key'],
      vpsStatePath: values['--vps-state-path'],
      waitVps: Boolean(bools['--wait-vps']),
      statusPollSec: values['--poll-sec'],
      healthPath: values['--health-path'],
      healthToken: values['--health-token'],
      readyTimeoutSec: values['--ready-timeout'],
      maxReconnects: values['--max-reconnects'],
      reconnectDelaySec: values['--reconnect-delay'],
      notifyNtfy: Boolean(bools['--notify-ntfy']),
      dryRun: Boolean(bools['--dry-run']),
    });
    if (bools['--dry-run']) {
      console.log(JSON.stringify(res.info, null, 2));
    }
    if (res.exitCode !== 0) process.exitCode = res.exitCode;
    return;
  }

  throw new Error('Unknown command: ' + cmd + '. Run `node cli.mjs --help` for usage.');
}

main().catch((err) => {
  console.error(err?.message || String(err));
  process.exitCode = 1;
});

