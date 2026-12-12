# AGENTS.md — Orca Colab Agent Deployment Guide

This file provides a deterministic, safe deployment runbook for AI coding agents (Orca, Codex, Claude Code, Cursor, Antigravity, etc.) asked to install, verify, or configure `orca-colab`.

## Architecture & Constraints

- **Runtime**: Node.js `>= 22` (ESM).
- **Dependencies**: Only `ssh2` in `package.json`, loaded lazily by `cli.mjs` for `ui` and `deploy-vps`.
- **Zero-dependency VPS runtime**: `cli.mjs`, `watcher.mjs`, `oauth.mjs`, `ntfy.mjs` run on Linux VPS without `npm install`.
- **Built-in proxy support**: `oauth.mjs` (`fetchWithProxy`) automatically supports `HTTPS_PROXY` / `HTTP_PROXY` / `NO_PROXY` and Windows / macOS system HTTP proxies via native HTTP `CONNECT` tunneling (no TUN mode required).
- **No modifications during deployment**: Do not edit repository source files during routine installation unless the user explicitly asks for code changes.

## Hard Safety Boundaries (Mandatory)

1. **Never expose or commit secrets**: Never read, print, echo, copy into the repo, or commit `client_secret*.json`, `token*.json`, `config.json`, `state.json`, `.env`, SSH private keys, `ntfy_token`, `health_token`, or VPS passwords. Check only file existence if needed.
2. **Human-in-the-loop auth & trust**:
   - Google Cloud OAuth setup and browser Google login MUST be performed by the user. Never ask for the user's Google password.
   - VPS SSH host key fingerprint verification (TOFU) and initial SSH password entry MUST be confirmed by the user. Never write passwords to disk, env vars, or logs.
3. **CU billing protection**:
   - Never start real GPU allocation (`watch`, `colab_sniper_start`, or `deploy-vps`) without explicit user confirmation.
   - Never purchase Compute Units, change Google billing/subscription settings, or bypass `phase=unconfirmed` (`--ack-unconfirmed` / remote `unlock`) before the user confirms active sessions in Colab (`https://colab.research.google.com/#active-sessions`).
   - Always remind the user that stopping the watcher or closing SSH does **not** stop Colab billing; allocated GPUs must be released in Colab when finished.

## Step-by-Step Deployment Runbook

### 1. Environment Check & Cold Verification (0 CU)

Run in the repository root:

```sh
node -v
npm install
```

Verify syntax for all `.mjs` modules and run dry-run smoke checks (no Google API calls, 0 CU):

```sh
node --check cli.mjs
node --check forward.mjs
node --check mcp-server.mjs
node --check ntfy.mjs
node --check oauth.mjs
node --check ui-server.mjs
node --check vps-deploy.mjs
node --check watcher.mjs
node cli.mjs watch --dry-run
node cli.mjs forward --dry-run
```

Verify MCP stdio server responds with 5 tools (`colab_panel_overview`, `colab_panel_specs`, `colab_sniper_start`, `colab_sniper_status`, `colab_sniper_stop`):

```sh
printf '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"check","version":"1"}}}\n{"jsonrpc":"2.0","id":2,"method":"tools/list"}\n' | node mcp-server.mjs
```

### 2. Choose Deployment Mode(s) with the User

Ask or confirm which mode(s) the user wants (default to **Local Web Dashboard** if unspecified):

- **Local Web Dashboard (`node cli.mjs ui`)**: Visual setup for OAuth, GPU target selection, ntfy notifications, VPS one-click deploy/sync, SSH forwarding, and MCP JSON generation.
- **MCP Server (`mcp-server.mjs`)**: Register in Orca / Cursor / Claude Desktop using absolute paths for `node` (`process.execPath`) and `<repo>/mcp-server.mjs`. After registration, test read-only tools (`colab_panel_overview`, `colab_panel_specs`) first.
- **Linux VPS 24h Watcher (`deploy-vps` / Web UI)**: Deploy minimal 4-module zero-dep watcher as a systemd service (`root`, `sudo`, or `user` mode). Target VPS needs Linux `x86_64`/`aarch64` with `systemd`, `curl`, `tar`, `xz`, `sha256sum`.

### 3. Google OAuth Hand-off (User Action Required)

Check whether `~/.orca-colab/token.json` (Windows: `%USERPROFILE%\.orca-colab\token.json`, or `COLAB_OPS_DATA_DIR` / `ORCA_COLAB_DATA_DIR`) already exists without reading its content.

If not yet authorized, guide the user through these exact steps:
1. Enable Colab API: `https://console.cloud.google.com/apis/library/colaboratory.googleapis.com`
2. Configure Google Auth Platform (`https://console.cloud.google.com/auth/overview`) with **External** audience and add the user's Gmail under **Audience → Test users** (`https://console.cloud.google.com/auth/audience`). Keep status in **Testing**.
3. Create a **Desktop app** OAuth client (`https://console.cloud.google.com/auth/clients/create`) and download `client_secret_*.json`.
4. Start the local dashboard (`node cli.mjs ui`, or `node cli.mjs ui --no-open --port 8787` and present the loopback URL with `#token=...`), have the user drop `client_secret_*.json` into the OAuth card and click **一键登录 Google 账号** (or place it at `~/.orca-colab/client_secret.json` and run `node cli.mjs login`).

### 4. Optional Modules

- **ntfy mobile push**: Default `https://ntfy.sh` needs only a high-entropy random Topic (leave token blank for public `ntfy.sh`; private tokens require `https://`). Individual events (`gpu_acquired`, `round_failed`, `watcher_stopped_error`, `forward_event`) are configurable in the UI or `config.json`.
- **VPS deployment**: Have the user verify the VPS SSH host key fingerprint (`ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`) and run deployment from the Web UI or interactive CLI (`node cli.mjs deploy-vps --host HOST --port 22 --user USER`). The SSH login password is only used once in memory to install `~/.ssh/orca_vps_ed25519`; subsequent updates use the passwordless **一键同步到 VPS** button.
- **OpenSSH port forwarding**: Only needed when exposing a remote Colab service port (e.g. `30000`) to `127.0.0.1:30000`. Requires official `google-colab-cli`, OpenSSH, and a dedicated passphrase-less key (`ssh-keygen -t ed25519 -f ~/.ssh/colab_ed25519 -N ""`).

## Common Pitfalls

- **`EADDRINUSE 127.0.0.1:8787`**: Another `node cli.mjs ui` process is running; stop it or pass `--port 8788`.
- **UI "会话无效" after pressing browser F5**: The UI strips `#token=...` from the URL on load for security. Use the in-page **刷新状态** button instead of F5, or restart `node cli.mjs ui`.
- **A100 skipped while badge shows `A100 · STD`**: The watcher strictly matches configured `shape` (default `A100:HIGHMEM`) and never silently downgrades to `STANDARD`. Accounts without `SHAPE_HIGHMEM` eligibility either run G4 only or explicitly select `A100 · 标准内存 (STANDARD)` in the dropdown.
- **Non-root VPS linger error**: If `loginctl enable-linger` fails in `user` mode, an administrator must run `sudo loginctl enable-linger <user>`, or deploy using a `root`/`sudo` account.
