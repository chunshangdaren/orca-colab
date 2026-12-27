# Orca Colab Android（纯 Kotlin + Jetpack Compose）

无需电脑、VPS 或 Node.js 的原生 Android 客户端。所有代码位于仓库的 `android/` 目录，不修改桌面端、VPS 端或 MCP 的任何文件。

## 技术栈与结构

- Kotlin + Jetpack Compose（Material3）+ Coroutines + OkHttp 5
- `minSdk = 26`，`compileSdk = 37`，`targetSdk = 37`
- 凭据与配置存储：Android Keystore 生成 256 位 AES-GCM 主密钥，加密后写入 `SharedPreferences`（`allowBackup="false"`）
- 核心源码包 `com.orca.colab`：
  - `data/`：与 `watcher.mjs` / `config.example.json` 对齐的配置结构（`targets`、`interval_sec` 对应的 `intervalSec`、`roundPauseSec`、`maxRounds`、`maxDurationSec`、`allowMultipleRuntimes`、`runtimeId`、`ntfy_*` 等）与状态模型
  - `auth/`：
    - **Android 原生模式（推荐）**：使用 Android OAuth 客户端（包名 + 签名 SHA-1）与 Google Identity Services `AuthorizationClient`，请求 `profile`、`email` 和 `https://www.googleapis.com/auth/colaboratory`；access token 由 Play 服务缓存，到期后由前台服务通过 `Identity.getAuthorizationClient(Context).authorize()` 静默重新获取，无需后端服务器、无 refresh_token。
    - **Desktop 回环模式（旧配置兼容）**：Desktop OAuth PKCE S256 + `http://127.0.0.1:<随机端口>/callback` 本地回环监听 + `refresh_token` 刷新。Google 政策要求 Android 应用使用 Android 类型客户端，旧模式仅作兼容回退并在界面提示迁移。
  - `network/`：Colab v1beta API（`subscription`、`runtimes`、`runtimespecs`、operation 轮询、`DELETE /v1beta/{name=runtimes/*}`）与 `ccu-info` CU 余额（处理 `)]}'` 前缀与数组/对象两种格式）、401 自动强刷 Token 重试一次、429 `Retry-After` 解析
  - `watcher/`：复刻 `watcher.mjs` 业务规则的引擎（先查活跃实例去重 → 严格按 `shape` 资格过滤不静默降级 → 主/备优先级 → 429 指数退避与 `Retry-After` → 结果不明进入 `UNCONFIRMED` 并锁死自动重试）、前台服务 `WatcherService`（`specialUse` 类型、`PARTIAL_WAKE_LOCK`、通知渠道状态更新）
  - `notify/`：ntfy JSON 发布接口（Bearer 可选、优先级、标签、最多 3 次退避重试、4xx 不重试）
  - `util/Sanitize.kt`：日志与界面文本中的 Token、client_secret、URL query 参数脱敏

## 构建与正式签名

环境：JDK 17+（Android Studio 自带 JBR 即可）、Android SDK Platform 37、Build-Tools 36+。

`settings.gradle.kts` 已加入阿里云 Maven 镜像并保留 `google()` / `mavenCentral()` 官方源回退；中文路径下已在 `gradle.properties` 设置 `android.overridePathCheck=true`。

```bash
cd android
# Debug 构建与单元测试
./gradlew :app:assembleDebug :app:testDebugUnitTest

# Release 构建（仓库不含密钥库与密码，必须由构建者本地提供）
./gradlew :app:assembleRelease :app:testDebugUnitTest \
  -PORCA_RELEASE_STORE_FILE=/absolute/path/to/release.jks \
  -PORCA_RELEASE_STORE_PASSWORD=... \
  -PORCA_RELEASE_KEY_ALIAS=... \
  -PORCA_RELEASE_KEY_PASSWORD=...
```

未提供签名配置时，Release 构建输出 `app-release-unsigned.apk`，签名后才能安装。Debug 为 `app/build/outputs/apk/debug/app-debug.apk`，非 debuggable 正式签名为 `app/build/outputs/apk/release/app-release.apk`。

**自行编译并分发时的 OAuth 签名配置**：Google 原生 `AuthorizationClient` 通过包名 `com.orca.colab` + 签名证书 SHA-1 查找 Android OAuth 客户端。使用自己的密钥库时，必须先在 Google Cloud 项目启用 `colaboratory.googleapis.com`，在 Google Auth Platform 创建 **Android** 类型 OAuth 客户端并填写包名与签名 SHA-1；可在本地执行 `keytool -list -v -keystore /path/to/release.jks` 查看 SHA-1。开发者需在分发前确认实际签名已注册，并用同一签名的 APK 验证登录。用户无需导入 JSON。


## 使用步骤与网络说明

1. **开发者一次性配置（普通用户无需操作）**：在 Google Cloud 项目启用 Colab API，创建 **Android** 类型 OAuth 客户端，包名 `com.orca.colab`，SHA-1 填 APK 签名证书指纹（debug 构建指纹见历史验收资料；现有 beta.1 候选包的签名 SHA-1 为 `9D:74:76:AC:CC:6A:A0:74:4D:1A:1D:2D:54:59:C6:64:C9:FA:20:CC`）。同一签名 + 包名下 Play 服务自动识别该客户端，**无需把任何 JSON 打进 APK 或分发给用户**。
2. 普通用户安装 APK 后直接点击 “Google 登录”，由 Play 服务弹出授权界面（申请基本个人资料、邮箱和 Colab 权限）；首次需要用户确认，后续授权未撤销时由 Play 服务静默返回 access token。
3. 旧版 Desktop `client_secret.json` 的导入/回环逻辑仅作为已安装旧配置的兼容回退保留；新界面不再显示导入入口，点击“切回内置 Android 模式”可清除旧配置。
4. 刷新 CU、GPU 资格与活跃实例（只读）。默认申请策略与仓库一致（G4/标准内存 ×4 → A100/高内存 ×2），可在配置区按账号真实资格调整优先级、规格与尝试次数。
5. **代理 / VPN 网络**：
   - 手机开启基于 `VpnService` 的 TUN/全局 VPN 应用时，应用内 `HTTP 代理` **留空**，Socket 由系统直接路由进 TUN。
   - 手机本机只运行本地代理端口（例如 `127.0.0.1:7890`）时，可在 `HTTP 代理` 填 `http://127.0.0.1:7890`（OkHttp 通过 HTTP CONNECT 建立 HTTPS 隧道）。
   - 电脑模拟器 NAT（`10.0.2.x`）通常**不会**被宿主机 TUN 自动接管；模拟器内需填宿主机局域网可达的代理地址（例如 `http://192.168.1.x:7890`，且代理软件允许局域网连接）。
6. **息屏与前台服务**：Android 13+ 首次登录/开始守候时会请求通知权限；建议点“允许忽略电池优化”。小米 HyperOS 需在系统设置允许自启动，并将应用省电策略设为“无限制”。停止守候**不会**释放已分配 GPU；请使用实例列表中的“释放此实例”（发送官方 `DELETE` 接口）或到 Colab 页面手动释放。
7. **申请结果不明保护**：创建请求发出后若网络超时、5xx 未明确拒绝、轮询操作失联或用户在未确认时手动停止，状态进入 `UNCONFIRMED`（`requestPending=true`）并持久化，后续启动被拒绝，直到用户在“只读核对实例”确认后点击“我已核对，确认解锁”。解锁本身不会删除任何远端实例。

8. **ntfy**：配置 Token 时必须使用 HTTPS。未配置 Token 的 HTTP 服务会以明文传输主题与通知内容，建议使用 HTTPS。

## 安全边界

- 不实现任何绕过 Colab 风控、限流或容量分配限制的请求策略；所有重试受固定间隔、轮间暂停、最大轮数与 `Retry-After` 约束。
- 本仓库不包含任何真实 `client_secret`、`access_token`、`refresh_token`；测试中的凭据均为伪造字符串。
