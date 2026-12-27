# Orca Colab

**中文** | [English](README.en.md)

通过 Orca、浏览器或 Linux VPS 查询 Colab GPU 资格和 CU，并按账号资格守候 GPU。默认一轮申请四次 G4 Standard，再尝试两次 A100 High-RAM。High-RAM 指系统内存，实际显存以分配的 GPU 为准。

![Orca Colab 本地 Web 面板预览](docs/dashboard-preview.png)

| 模式 | 用途 | 启动 |
| --- | --- | --- |
| **Android 原生客户端** | 独立运行，无需电脑 / VPS / Node.js；Google 原生登录、CU 查询、GPU 资格与优先级、后台守候、成功铃声/振动/ntfy、实例释放 | [下载正式签名 APK](https://github.com/chunshangdaren/orca-colab/releases/download/android-v1.0.0-beta.1/OrcaColab-1.0.0-beta.1.apk) · [android/](android/) |
| 本地 Web | 完成 OAuth，配置守候，查看 SSE 进度，部署 VPS、通知和转发 | node cli.mjs ui |
| VPS 守候 | 用 systemd 持续守候，取得实例后停止，通过 ntfy 通知 | node cli.mjs deploy-vps --host HOST --user USER |
| MCP | 在 Orca、Cursor 或 Claude Desktop 调用五个工具，执行一轮有限申请 | 配置 stdio 启动 node mcp-server.mjs |

## Android 客户端（公开测试版 android-v1.0.0-beta.1）

纯 Kotlin + Jetpack Compose 原生应用，包名 `com.orca.colab`，最低 Android 8.0（API 26）。无需电脑、VPS、Node.js 或导入 OAuth JSON；普通用户安装后直接点击 Google 登录。

![Android 首页（浅色）](docs/android/home-light.png) ![Android 运行记录](docs/android/history-light.png) ![Android 设置（深色）](docs/android/settings-dark.png)

功能：Google 原生 `AuthorizationClient` 授权与凭据加密存储；CU 余额与消耗速率查询；按账号真实 GPU 资格动态显示 G4 / A100 / L4 / T4 及标准/高内存选项；按点选顺序配置主备 GPU 优先级；前台服务后台守候、状态通知、成功铃声/振动与可选 ntfy 跨设备推送；运行中实例展示与释放入口；浅色/深色/跟随系统主题与脱敏运行记录。

安装：下载 [OrcaColab-1.0.0-beta.1.apk](https://github.com/chunshangdaren/orca-colab/releases/download/android-v1.0.0-beta.1/OrcaColab-1.0.0-beta.1.apk)，核对 `SHA256SUMS.txt`，在安卓手机安装并登录本人 Google 账号。GPU 分配受平台资格、实时库存与账号限额影响，不绕过平台风控或资源分配限制；已分配实例会持续消耗 CU，停止守候或关闭应用不会自动释放实例。

开发者自行编译：见 [android/README.md](android/README.md)。Release 签名需在 `android/` 目录通过 `-PORCA_RELEASE_STORE_FILE` / `-PORCA_RELEASE_STORE_PASSWORD` / `-PORCA_RELEASE_KEY_ALIAS` / `-PORCA_RELEASE_KEY_PASSWORD` 提供本机密钥库；自行编译分发时必须用自己的包名与签名 SHA-1 在 Google Cloud 项目启用 Colab API 并注册 Android OAuth 客户端，普通用户使用正式版无需此步骤。

## 让 AI Agent 自动部署

支持终端的 AI Agent（如 Orca、Codex、Claude Code、Cursor、Antigravity）拉取仓库后会自动读取根目录的 `AGENTS.md`，按标准流程完成环境检查、依赖安装、自检、面板启动与 MCP 配置（仅 Google 浏览器授权与 VPS 指纹/首次密码需要本人确认）。直接把下面这句话发给你的 Agent 即可：

```text
请克隆 https://github.com/chunshangdaren/orca-colab 并严格按照仓库里的 AGENTS.md 完成本地安装、自检与部署，需要我本人完成 Google OAuth 登录或 VPS 指纹确认时再提示我。
```

## 准备 Node 和 OAuth

1. 安装 Node.js 22 或更新版本。在本地源码目录运行 npm install。依赖 ssh2 用于 VPS 初始化和远端服务管理。上传到 VPS 的守候运行文件无需执行 npm install。
2. 在自己的 Google Cloud 项目启用 Colab API，设置 OAuth 同意屏幕，必要时添加测试用户，然后创建 Desktop app 客户端并下载 JSON。[启用 Colab API](https://console.cloud.google.com/apis/library/colaboratory.googleapis.com) · [创建客户端](https://console.cloud.google.com/auth/clients/create) · [Google 桌面 OAuth](https://developers.google.com/identity/protocols/oauth2/native-app)
3. 在面板拖入 OAuth 客户端 JSON，再点击登录并在系统浏览器中授权。命令行用户可将该文件存为用户私有目录 ~/.orca-colab/client_secret.json，再运行 node cli.mjs login。OAuth 通过本机 PKCE 回环完成，令牌存于该目录。可设置 COLAB_OPS_DATA_DIR 或 ORCA_COLAB_DATA_DIR 复用已授权目录。
4. 国内网络下自动支持 `HTTPS_PROXY` / `HTTP_PROXY` 及 Windows / macOS 系统 HTTP 代理（使用内置 CONNECT 隧道，零额外依赖），也兼容系统级 TUN 模式。

## 本地面板和 MCP

```sh
node cli.mjs ui
node cli.mjs ui --port 8787 --no-open
```

面板只在 127.0.0.1 监听，入口地址带本次启动生成的会话 Token。使用 --no-open 时从终端复制完整入口。加载页面后立即清除地址中的 Token；页面内刷新数据请点击右上角“刷新状态”，不要按浏览器 F5 刷新（以免清空内存 Token 导致会话失效）。本机守候支持按账号真实资格下拉选择最多 4 档 GPU 与内存规格并保存策略。在面板生成 MCP JSON，或把 mcp.example.json 中的 Node 和脚本路径改为本机实际路径。Orca 在 Settings → MCP servers 添加自定义服务。[Orca MCP 设置](https://orca.dev/docs/agents/mcp-servers)

MCP 提供 colab_panel_overview、colab_panel_specs、colab_sniper_start、colab_sniper_status 和 colab_sniper_stop。先检查资格与剩余 CU，再启动有限申请。停止队列后，已分配实例仍可能消耗 CU，请在 Colab 实例管理界面释放。

## 守候、通知和转发

```sh
node cli.mjs watch --dry-run
node cli.mjs watch --config config.example.json
node cli.mjs status
node cli.mjs notify --config config.json --test
ssh-keygen -t ed25519 -f ~/.ssh/colab_ed25519 -N ""
node cli.mjs forward --state-file /path/to/state.json --wait-vps
```

watch 默认最多运行 24 小时，可指定 --max-rounds 和 --max-duration 秒数。程序使用固定实例名称和唯一请求 ID。429 的下一次请求时间写入状态文件。提交后若无法确认结果，先到 Colab 实例管理界面核对，再用面板人工确认解锁，或使用 --ack-unconfirmed 重新开始。[Colab 创建 API](https://developers.google.com/colab/api/reference/rest/v1beta/runtimes/create)

公共 ntfy.sh 请使用面板生成的高随机 Topic，**发布令牌留空即可**。私有主题应配置访问控制并使用 HTTPS，发布令牌可通过面板保存或 `COLAB_NTFY_TOKEN` 注入。[ntfy 发布接口](https://docs.ntfy.sh/publish/)

VPS 初始化会传递通知服务地址、Topic 以及（仅限 HTTPS 服务时）本机已配置的 `ntfy_token` / `COLAB_NTFY_TOKEN` 至权限为 `0600` 的远端私有配置；也可以通过 systemd 模板的 EnvironmentFile 使用该 VPS 专用的 `COLAB_NTFY_TOKEN` 覆盖。

SSH 端口转发为可选功能，用于将 Colab 实例内的端口（如 `30000`）安全映射回本机 `127.0.0.1:30000`（只用来抢卡可跳过）。转发依赖官方 google-colab-cli 与 OpenSSH，首次使用前请先用上方命令生成 Colab 专用无口令密钥 `~/.ssh/colab_ed25519`（与连 VPS 用的 `orca_vps_ed25519` 隔离，无口令便于断线后自动重连）。面板中的 **“从远程 VPS 守候状态自动接管”** 开关（对应 `--wait-vps`）会在 VPS 仍在守候时自动等待，待 VPS 抢到 GPU 后自动读取远端 `state.json` 接管同一实例并建立转发，无需手动复制 `runtimes/xxx`；关闭该开关则直接连接本机已有活跃实例或手动指定的 `--runtime` / `--session`。同机的 `--state-file` 同样支持 `--wait-vps`。每次重连都会核对同一资源与连接主机；可使用 `--health-path /v1/models` 及 `COLAB_FORWARD_HEALTH_TOKEN` 检查远端 HTTP 服务。[Google Colab CLI](https://github.com/googlecolab/google-colab-cli)

## 一键部署 VPS

```sh
node cli.mjs deploy-vps --host HOST --port 22 --user USER
node cli.mjs forward --wait-vps
```

面板与 CLI 都先显示主机公钥 SHA256 指纹。请用 VPS 控制台或管理员通过可信渠道提供的指纹核对后确认。**SSH 密码无需额外生成，直接填平时登录该 VPS 的密码即可**；该密码仅在本次部署时驻留内存使用一次，绝不写入配置文件或日志。部署会自动生成或复用本机专用 Ed25519 密钥（`~/.ssh/orca_vps_ed25519`），将其公钥追加到远端 `~/.ssh/authorized_keys`，将已确认的主机公钥替换写入本机 `known_hosts`，并验证免密密钥认证。部署完成后，面板会自动回填主机/端口/用户名并显示 **一键同步到 VPS**，后续调整策略或更新代码无需重填密码或重弹指纹确认（若主机指纹意外变更仍会拦截）。同一台 VPS 重复部署或已手动把 `~/.ssh/orca_vps_ed25519.pub` 加入远端 `authorized_keys`（如禁用密码登录的机器）时，密码留空即可。

目标支持使用 systemd 的 Linux x86_64 或 aarch64。需具备 curl、tar、xz 和 sha256sum。缺少 Node 22+ 时，部署会下载并校验 Node.js 官方发布的预编译包。有 root 或免密 sudo 时安装到 /opt/orca-colab。普通账号使用用户目录和 systemd 用户服务，需要系统允许为该账号启用 linger。模板位于 systemd/colab-gpu-watcher.service.example。私有 OAuth 文件传入远端的私有数据目录，并设置目录 0700、文件 0600。部署成功后本机配置保存 VPS 地址、用户、端口、密钥路径和状态路径。服务可能消耗 Colab CU，部署前请检查目标计划。[Node 22 官方发布目录](https://nodejs.org/dist/latest-v22.x/) · [loginctl](https://man7.org/linux/man-pages/man1/loginctl.1.html)

## 许可

Orca Colab 整合现有 MCP 和 Ops 实现，OAuth 与 Colab 集成源自 cyscjl/agy-colab-panel，Android 客户端亦复用该 OAuth/Colab API 集成思路。保留上游 Copyright (c) 2026 cyscjl 与 MIT 许可证。核对的上游提交为 324b297d86cd16e25c1a9475c58bdcb4f9e82a2e。[上游仓库](https://github.com/cyscjl/agy-colab-panel) · [固定提交的许可证](https://github.com/cyscjl/agy-colab-panel/blob/324b297d86cd16e25c1a9475c58bdcb4f9e82a2e/LICENSE) · 可选 SSH 端口转发技术参考 [googlecolab/google-colab-cli](https://github.com/googlecolab/google-colab-cli)（Apache-2.0，不内嵌代码）。

---

*Powered by Node 22 & 🐟.*
