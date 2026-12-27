# Orca Colab

[中文](README.md) | **English**

Monitor Google Colab Compute Units (CU) and GPU eligibility, watch and acquire scarce GPUs (`G4` / `A100` / `L4` / `T4`) locally or 24/7 on a Linux VPS, receive `ntfy` mobile alerts, and forward remote Colab ports back to `127.0.0.1` over OpenSSH with bounded same-runtime auto-reconnect.

By default, each round attempts **G4 Standard × 4** followed by **A100 High-RAM × 2** (strictly matching account eligibility; `High-RAM` refers to system RAM while actual GPU VRAM depends on the allocated accelerator).

![Orca Colab Local Web Dashboard](docs/dashboard-preview.png)

| Mode | Purpose | Entry |
| --- | --- | --- |
| **Local Web UI** | OAuth setup, dropdown GPU policy, SSE live progress, one-click VPS deploy/sync, `ntfy` alerts, SSH forwarding, MCP config generator | `node cli.mjs ui` |
| **VPS 24/7 Daemon** | Zero-dependency Linux `systemd` watcher that stops on acquisition and notifies via `ntfy` | `node cli.mjs deploy-vps --host HOST --user USER` |
| **Android Native App** | Standalone Kotlin + Jetpack Compose app: native Google sign-in, CU balance, GPU eligibility & priority, background watcher, success alert, runtime release | [Download signed APK](https://github.com/chunshangdaren/orca-colab/releases/download/android-v1.0.0-beta.1/OrcaColab-1.0.0-beta.1.apk) · [android/](android/) |
| **MCP Server** | Exposes 5 read/queue tools to Orca, Cursor, or Claude Desktop | stdio: `node mcp-server.mjs` |

## Android Client (public beta android-v1.0.0-beta.1)

Native Kotlin + Jetpack Compose, package `com.orca.colab`, Android 8.0+ (API 26). No PC, VPS, Node.js, or OAuth JSON import required; tap Google Sign-In after install.

![Android Home (light)](docs/android/home-light.png) ![Android History](docs/android/history-light.png) ![Android Settings (dark)](docs/android/settings-dark.png)

Features: Google `AuthorizationClient` with encrypted local credential storage; CU balance and burn-rate readout; dynamic G4 / A100 / L4 / T4 and Standard/High-RAM choices based on real account eligibility; ordered primary/fallback GPU priority; foreground watcher service with status notification, success ringtone/vibration and optional `ntfy` cross-device alerts; active runtime list and release action; light/dark/system themes and sanitized logs.

Install: download [OrcaColab-1.0.0-beta.1.apk](https://github.com/chunshangdaren/orca-colab/releases/download/android-v1.0.0-beta.1/OrcaColab-1.0.0-beta.1.apk), verify it against `SHA256SUMS.txt`, install on Android and sign in with your own Google account. GPU allocation depends on account eligibility, live capacity and platform quotas; the app does not bypass platform controls or capacity limits. Allocated runtimes keep consuming CU; stopping the watcher or closing the app does not release them.

Build from source: see [android/README.md](android/README.md). Release signing takes `-PORCA_RELEASE_STORE_FILE` / `-PORCA_RELEASE_STORE_PASSWORD` / `-PORCA_RELEASE_KEY_ALIAS` / `-PORCA_RELEASE_KEY_PASSWORD` under `android/`. If you distribute your own signed build, register an Android OAuth client for your package name and signing SHA-1 in your Google Cloud project with the Colab API enabled; official APK users do not need this.

## Auto-Deploy with an AI Agent

Terminal-capable coding agents (Orca, Codex, Claude Code, Cursor, Antigravity) automatically read [`AGENTS.md`](AGENTS.md) in the repository root and handle cloning, Node 22 checks, `npm install`, syntax & dry-run verification, local dashboard startup, and optional MCP configuration — pausing only for human-required Google OAuth sign-in or VPS SSH fingerprint/password confirmation.

Paste this prompt to your agent:

```text
Clone https://github.com/chunshangdaren/orca-colab and follow AGENTS.md strictly to install, verify, and set up the project locally. Pause and prompt me whenever Google OAuth login or VPS SSH fingerprint confirmation is required.
```

## Prerequisites & Google OAuth (One-Time Setup)

1. Install **Node.js 22+**, then run `npm install` in the repository directory. `ssh2` is the only third-party dependency (used locally for VPS initialization and remote service actions). The 4 modules uploaded to a Linux VPS (`cli.mjs`, `watcher.mjs`, `oauth.mjs`, `ntfy.mjs`) require **zero third-party dependencies** and no `npm install` on the VPS.
2. In your own Google Cloud project:
   - Enable the [Colab API](https://console.cloud.google.com/apis/library/colaboratory.googleapis.com).
   - Configure the [Google Auth Platform](https://console.cloud.google.com/auth/overview) consent screen (**External**), then add your Gmail under **Audience → Test users** (keep publishing status in **Testing**).
   - Create a **Desktop app** [OAuth client](https://console.cloud.google.com/auth/clients/create) and download `client_secret_*.json`. ([Google Native App OAuth Guide](https://developers.google.com/identity/protocols/oauth2/native-app))
3. Drop `client_secret_*.json` into the local Web UI and click **One-click Google Login** (CLI users can save it to `~/.orca-colab/client_secret.json` and run `node cli.mjs login`). OAuth uses local loopback PKCE; tokens are stored privately with `0600` permissions. Set `COLAB_OPS_DATA_DIR` or `ORCA_COLAB_DATA_DIR` to reuse an existing auth directory.
4. **Built-in proxy support (no TUN required)**: Outbound Google/ntfy requests automatically respect `HTTPS_PROXY` / `HTTP_PROXY` / `NO_PROXY` and detect Windows/macOS system HTTP proxies using a zero-dependency native HTTP `CONNECT` tunnel (system TUN mode also works seamlessly).

## Local Web Dashboard & MCP

```sh
node cli.mjs ui
node cli.mjs ui --port 8787 --no-open
```

- Listens strictly on `127.0.0.1` with a per-launch 16-byte random session token (`X-Orca-Token`), same-origin `Origin` checks, and strict `sha256` CSP. The URL `#token=...` fragment is scrubbed on load; use the in-page refresh button rather than browser F5.
- The GPU priority builder dynamically lists only GPU + memory shapes your account is eligible for (up to 4 entries) and saves policies cleanly without starting the local watcher.
- The MCP server (`mcp-server.mjs`) exposes strictly 5 tools: `colab_panel_overview`, `colab_panel_specs`, `colab_sniper_start`, `colab_sniper_status`, and `colab_sniper_stop`. Always verify read-only `overview`/`specs` first. Stopping the queue does **not** release an already allocated GPU — release unused runtimes in [Colab Active Sessions](https://colab.research.google.com/#active-sessions) to stop CU billing.

## Watcher, ntfy Alerts & SSH Port Forwarding

```sh
node cli.mjs watch --dry-run
node cli.mjs watch --config config.example.json
node cli.mjs status
node cli.mjs notify --config config.json --test
ssh-keygen -t ed25519 -f ~/.ssh/colab_ed25519 -N ""
node cli.mjs forward --state-file /path/to/state.json --wait-vps
```

- **Safety lock (`unconfirmed`)**: If network loss or timeout leaves a submitted allocation unconfirmed, the watcher persists `phase=unconfirmed` and halts rather than risking duplicate GPU billing. Check Colab active runtimes first, then unlock via the dashboard button (local or remote VPS) or `--ack-unconfirmed`.
- **Resilient queue handling**: Single-operation polling waits up to 420s with progressive backoff, tolerates transient 5xx poll glitches, honors 429 backoff (`next_request_at`), and treats gRPC `DEADLINE_EXCEEDED` (4), `RESOURCE_EXHAUSTED` (8, non-quota), and `UNAVAILABLE` (14) operation responses as normal retryable capacity misses.
- **ntfy mobile push**: For public `https://ntfy.sh`, generate a high-entropy random Topic and **leave the token blank**. Private authenticated channels require HTTPS (`ntfy_token` or `COLAB_NTFY_TOKEN`). All 4 alert events (`gpu_acquired`, `round_failed`, `watcher_stopped_error`, `forward_event`) can be toggled independently in the UI. ([ntfy Publish Docs](https://docs.ntfy.sh/publish/))
- **OpenSSH port forwarding (optional)**: Only needed when exposing a remote Colab port (e.g. `30000`) back to `127.0.0.1:30000`. Requires official [google-colab-cli](https://github.com/googlecolab/google-colab-cli), OpenSSH, and a dedicated passphrase-less key (`~/.ssh/colab_ed25519`). Enabling **Take over from remote VPS state** (`--wait-vps`) waits until the VPS acquires a runtime, pins its resource name and physical host, monitors liveness via SSH keepalives (`ServerAliveInterval=30`), and auto-reconnects to the exact same runtime on drops (up to 6 retries, resetting after 120s uptime).

## One-Click Linux VPS Deployment

```sh
node cli.mjs deploy-vps --host HOST --port 22 --user USER
node cli.mjs forward --wait-vps
```

- **TOFU + zero stored passwords**: Both the Web UI and CLI display the VPS SSH host key `SHA256` fingerprint for out-of-band verification (`ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`) before any authentication. Enter your normal VPS SSH login password once; it stays strictly in memory for that single call, is never written to disk/config/logs, and is immediately replaced by a dedicated Ed25519 key (`~/.ssh/orca_vps_ed25519`, `0600`) with atomic `known_hosts` replacement.
- **One-click passwordless sync**: After initial deployment, the dashboard prefills saved host/port/user and reveals **Sync to VPS**, pushing updated GPU targets, `ntfy` toggles, and code using the verified fingerprint and key with zero password prompt.
- **Target requirements**: Linux `x86_64` or `aarch64` with `systemd`, `curl`, `tar`, `xz`, and `sha256sum`. Missing Node 22+ is installed and SHA256-verified from official [Node.js 22 releases](https://nodejs.org/dist/latest-v22.x/). `root`/`sudo` accounts install system units under `/opt/orca-colab`; unprivileged accounts fall back to `~/.local/share/orca-colab` with `systemctl --user` and [`loginctl enable-linger`](https://man7.org/linux/man-pages/man1/loginctl.1.html). Private OAuth and config files (including `ntfy_token` over HTTPS only) are locked down to `0700`/`0600`.

## License & Attribution

MIT License. OAuth and Colab API integration builds upon [cyscjl/agy-colab-panel](https://github.com/cyscjl/agy-colab-panel) (audited commit `324b297d86cd16e25c1a9475c58bdcb4f9e82a2e`, [upstream LICENSE](https://github.com/cyscjl/agy-colab-panel/blob/324b297d86cd16e25c1a9475c58bdcb4f9e82a2e/LICENSE)), which also informs the Android client. Optional SSH port-forwarding reference: [googlecolab/google-colab-cli](https://github.com/googlecolab/google-colab-cli) (Apache-2.0, not embedded). See [`LICENSE`](LICENSE) for full copyright terms.

---

*Powered by Node 22 & 🐟.*
