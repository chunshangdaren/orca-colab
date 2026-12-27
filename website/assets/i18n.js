(function () {
  const dict = {
    zh: {
      'brand': 'Orca Colab',
      'nav.home': '首页', 'nav.features': '功能', 'nav.platforms': '平台状态', 'nav.start': '开始使用',
      'nav.thanks': '开源致谢',
      'nav.privacy': '隐私政策', 'nav.terms': '服务条款',
      'hero.eyebrow': '开源 · MIT 许可 · 独立第三方项目',
      'hero.title': '掌握你的 Colab GPU 状态',
      'hero.lead': '查询 Compute Units 余额、GPU 资格与活跃实例，按账号资格配置优先级与守候策略。无中间服务器，无隐藏费用，不绕过平台风控或容量限制。',
      'hero.github': '查看 GitHub 仓库 ↗', 'hero.androidDownload': '下载 Android APK ↗', 'hero.start': '快速开始',
      'hero.disclaimer': '本项目为独立第三方开源项目，与 Google LLC 或 Google Colab 无官方隶属、赞助或背书关系。',
      'features.title': '核心能力',
      'features.f1.title': '只读状态洞察', 'features.f1.desc': '通过 Colab v1beta 只读接口查询订阅层级、CU 余额、账号 GPU 规格资格与活跃实例，明确区分资格与显存配置。',
      'features.f2.title': '资格优先级的有限申请', 'features.f2.desc': '按配置的加速器与内存规格严格匹配，不静默降级；429 依据 Retry-After 退避，最大轮数与时长可控。',
      'features.f3.title': '防重复创建保护', 'features.f3.desc': '每轮先检查已有实例；提交后结果不明时进入 unconfirmed 锁定状态，需人工核对 Colab 活跃实例后解锁。',
      'features.f4.title': '通知与实时面板', 'features.f4.desc': '支持可选 ntfy.sh 推送、本地 Web 面板、MCP 工具、桌面 CLI 与 systemd VPS 守候；通知内容可脱敏配置。',
      'platforms.title': '各平台实际状态',
      'platforms.desktop': 'Node.js ≥ 22 本地运行；提供 CLI、本地 Web 面板与 5 个 MCP 工具。支持 OAuth PKCE 回环、代理与 VPS 一键部署。',
      'platforms.vps': '零依赖 4 模块 systemd 守候，支持 root/sudo/user 模式与 ntfy 推送；可配合官方 Colab CLI 做本地端口转发。',
      'platforms.android': '纯 Kotlin + Jetpack Compose，使用 Android 原生 AuthorizationClient，无需电脑、VPS 或 Node.js。正式签名版已开放下载，GPU 分配受平台资格、库存与限额影响。', 'platforms.androidDownload': '下载正式签名 APK ↗',
      'start.title': '开始使用',
      'start.s1.title': '桌面端 / VPS：用户自行配置 OAuth', 'start.s1.desc': '在自己的 Google Cloud 项目启用 Colab API，创建 Desktop 类型 OAuth 客户端并下载 JSON，将本人账号加入测试用户（Testing 阶段），再运行桌面端或部署 VPS 守候。',
      'start.s2.title': 'Android：开发者统一配置，用户直接登录', 'start.s2.desc': 'Android OAuth 客户端由开发者按包名与签名 SHA-1 一次性配置。普通用户无需创建 Cloud 项目、无需创建 OAuth 客户端、无需导入 JSON；下载正式签名 APK 安装后直接点击 Google 登录即可。',
      'start.s3.title': '只读核对后设置策略', 'start.s3.desc': '先查询 CU、资格与活跃实例，再按实际资格设置 GPU 优先级、间隔与轮数上限。已分配实例会消耗 CU，请在使用完毕后释放。',
      'start.note': '停止守候程序或关闭终端不会自动释放 Colab 已分配的 GPU；请到 Colab 活跃实例页或应用内释放。所有 GPU 申请与 CU 消耗均由用户自行确认与承担。',
      'contact.title': '联系与仓库', 'contact.desc': '问题反馈、安全报告与项目合作请通过邮箱联系；源码、Issue 与发布说明见 GitHub。',
      'thanks.title': '开源致谢',
      'thanks.lead': 'Orca Colab 站在开源社区的肩膀上。以下项目为本项目提供了重要基础或技术参考，我们向原作者致以诚挚感谢。',
      'thanks.primary.badge': '首要致谢 · 早期基础项目',
      'thanks.primary.desc': 'Orca Colab 早期开发的重要基础项目。本项目的 OAuth 与 Colab API 集成源自该上游（核对提交 324b297d86cd16e25c1a9475c58bdcb4f9e82a2e），沿用其 MIT 许可证并保留原作者版权声明。',
      'thanks.ref.badge': '技术参考 · 可选依赖',
      'thanks.ref.desc': 'Google Colab 官方命令行工具，为本项目的可选 OpenSSH 本地端口转发功能提供技术参考与运行时依赖；本项目不内嵌其代码，遵循 Apache License 2.0。',
      'thanks.license': '许可证',
      'thanks.foot': 'Orca Colab 自身以 MIT License 发布。完整版权与许可文本见 GitHub 仓库 LICENSE 及上游仓库；我们与上述项目作者不存在官方隶属或背书关系。',
      'privacy.title': '隐私政策',
      'privacy.s1.title': '1. 项目性质与适用范围', 'privacy.s1.body': 'Orca Colab 是独立第三方开源项目，与 Google LLC 或 Google Colab 无官方隶属、赞助或背书关系。本政策适用于本项目桌面端、Linux VPS 守候端及 Android 原生客户端（公开测试版）。源代码公开于 GitHub，用户可自行审计数据处理行为。',
      'privacy.s2.title': '2. 我们请求的 Google OAuth 权限及用途', 'privacy.s2.body': '本项目仅请求以下 OAuth Scope，用于代表用户访问本人 Google Colab 账号：', 'privacy.s2.colab': '<code>https://www.googleapis.com/auth/colaboratory</code> — 读取订阅层级、CU 余额、GPU 规格资格与活跃实例；按用户配置提交或释放 Colab 运行时分配。', 'privacy.s2.email': '<code>openid</code>、<code>https://www.googleapis.com/auth/userinfo.email</code> — Android 原生 AuthorizationClient 与桌面端旧回环授权流程中请求，用于识别授权账号；不会将邮箱用于广告或画像。', 'privacy.s2.profile': '<code>https://www.googleapis.com/auth/userinfo.profile</code> — Android 原生 AuthorizationClient 默认请求的基础资料权限，仅用于完成 Google 账号授权；不用于画像或广告。',
      'privacy.s2.note': '本项目不请求 Google Drive、Gmail 或其他用户数据权限；不读取、不存储、不传输 Colab 运行时内的笔记本内容、文件或代码。',
      'privacy.s3.title': '3. 凭据与本地数据存储',
      'privacy.s3.desktop': '<strong>桌面端 / VPS：</strong>OAuth 客户端信息、Token、策略配置与状态保存在用户本地数据目录（默认 <code>~/.orca-colab/</code>，可用 <code>COLAB_OPS_DATA_DIR</code> 或 <code>ORCA_COLAB_DATA_DIR</code> 指定），令牌文件权限为 0600，目录为 0700；状态与日志仅记录脱敏信息。',
      'privacy.s3.android': '<strong>Android 客户端：</strong>使用 Android Keystore 生成的 AES-GCM 密钥加密后保存配置与令牌，<code>android:allowBackup="false"</code>；Android 原生模式使用 Google Play 服务 AuthorizationClient 的客户端侧 access token，不保存 refresh_token，也不向本项目服务器发送凭据。',
      'privacy.s3.no_server': '<strong>无中间服务器：</strong>本项目不运营任何 OAuth 令牌交换、代理或中继服务器；所有 Colab API 请求由用户设备直接发往 <code>colaboratory.googleapis.com</code> 与余额接口 <code>colab.research.google.com</code>（可选 HTTP 代理由用户自行配置）。',
      'privacy.s4.title': '4. 第三方传输与可选通知', 'privacy.s4.body': '仅当用户主动配置 ntfy 通知时，应用才会把事件标题与脱敏状态文本（如规格、轮次、时间、运行期名称）POST 到用户指定的 ntfy 服务（默认 <code>https://ntfy.sh</code>）。公共主题无访问保护，请勿在消息中放入敏感信息；私有主题应启用访问控制并通过 HTTPS 传输与 Bearer 令牌认证。除上述可选通知与 GitHub 仓库页面外，本项目不向第三方共享个人数据或凭据，不用于广告或独立画像。',
      'privacy.s5.title': '5. 数据保留与删除', 'privacy.s5.body': '项目不设云端账号数据库。用户可随时删除本地配置目录（桌面端 <code>~/.orca-colab/</code> 或自定义 DATA_DIR）、在 Android 应用中点击“退出登录”或清除应用数据来删除本机令牌与配置；Android 亦可通过系统设置解除授权。删除本地数据后不再保留任何本项目侧副本。',
      'privacy.s6.title': '6. 撤销 Google 授权', 'privacy.s6.body': '用户可随时在 <a href="https://myaccount.google.com/permissions" target="_blank" rel="noopener noreferrer">Google 账号第三方应用与权限页面</a> 撤销 Orca Colab 的访问权限；撤销后本机保存的令牌将失效，需重新授权。Android 原生模式亦可通过 Google Play 服务清除授权缓存。',
      'privacy.s7.title': '7. Google API Services User Data Policy 合规声明', 'privacy.s7.body': '本项目对从 Google API 获取的数据的使用与传输符合 <a href="https://developers.google.com/terms/api-services-user-data-policy" target="_blank" rel="noopener noreferrer">Google API Services User Data Policy</a>（包括 Limited Use 要求）：仅用于向用户提供所请求的 Colab 状态监测、GPU 资格查询与运行时申请功能；不将访问权限或用户数据传输给第三方用于广告、营销或独立画像，也不在未经用户同意的情况下转移给其他服务。',
      'privacy.s8.title': '8. 联系方式', 'privacy.s8.body': '隐私相关问题请联系 <a href="mailto:hello@chunshangdaren.com">hello@chunshangdaren.com</a>。',
      'terms.title': '服务条款',
      'terms.s1.title': '1. 独立第三方开源项目', 'terms.s1.body': 'Orca Colab 是以 MIT 许可发布的独立第三方开源软件，与 Google LLC、Google Colab 无任何官方隶属、授权、赞助或背书关系。使用本项目须同时遵守 Google 账号服务条款、Google API Services User Data Policy 及 Colab 服务规则。',
      'terms.s2.title': '2. 使用范围与用户责任', 'terms.s2.body': '本项目面向用户本人的 Colab 账号提供状态查询、资格监测与按用户配置的运行时申请/释放操作。桌面端与 VPS 端由用户自行配置 Google Cloud OAuth 客户端；Android 端由开发者按包名与签名 SHA-1 统一配置 Android OAuth 客户端，普通用户无需创建 Cloud 项目、无需创建 OAuth 客户端、无需导入 JSON，安装正式版后直接点击 Google 登录即可。用户仍须管理自己的 Google 账号与配额，并对所有申请产生的 Compute Units 消耗、计费与配额变化负责。项目不绕过平台风控、速率限制或资源分配策略，不提供规避机制。',
      'terms.s3.title': '3. CU 消耗与实例释放', 'terms.s3.body': '成功分配的 Colab GPU 实例会持续消耗 CU，直到实例被释放或平台回收。停止本地守候程序、关闭终端、卸载应用或停止前台服务均不会自动释放远端实例。用户应在 Colab 活跃实例管理页或应用内主动释放不再使用的实例。',
      'terms.s4.title': '4. 软件现状与无担保', 'terms.s4.body': '本项目按“现状”提供，不附带任何明示或默示担保，包括但不限于可用性、适配性、特定用途适用性与不侵权保证。Android 原生客户端当前为公开测试版（android-v1.0.0-beta.1），正式签名 APK 在 GitHub Release 公开分发；测试版功能与接口可能随时调整，GPU 分配仍受平台资格、库存与限额约束。开源许可文本见 GitHub 仓库 LICENSE 文件。',
      'terms.s5.title': '5. 责任限制', 'terms.s5.body': '在适用法律允许的最大范围内，项目作者与贡献者不对因使用或无法使用本项目产生的任何直接、间接、附带、特殊或后果性损失（包括 CU 费用、数据丢失、业务中断或账号限制）承担责任。',
      'terms.s6.title': '6. 变更与终止', 'terms.s6.body': '项目可能随 Colab API 或 Google OAuth 政策变化而更新功能或停止支持，不保证持续兼容。用户可随时停止使用并删除本地凭据；撤销 Google 授权后相应功能即不可用。',
      'terms.s7.title': '7. 联系', 'terms.s7.body': '条款相关问题请联系 <a href="mailto:hello@chunshangdaren.com">hello@chunshangdaren.com</a>。'
    },
    en: {
      'brand': 'Orca Colab',
      'nav.home': 'Home', 'nav.features': 'Features', 'nav.platforms': 'Platforms', 'nav.start': 'Get started',
      'nav.thanks': 'Acknowledgements',
      'nav.privacy': 'Privacy', 'nav.terms': 'Terms',
      'hero.eyebrow': 'OPEN SOURCE · MIT LICENSE · INDEPENDENT PROJECT',
      'hero.title': 'Stay on top of your Colab GPU status',
      'hero.lead': 'Inspect Compute Units balance, GPU eligibility and active runtimes, then configure priority and watch policies for your account. No middle server, no hidden fees, no attempts to bypass platform controls or capacity limits.',
      'hero.github': 'View GitHub repository ↗', 'hero.androidDownload': 'Download Android APK ↗', 'hero.start': 'Get started',
      'hero.disclaimer': 'Orca Colab is an independent third-party open-source project. It is not affiliated with, sponsored by, or endorsed by Google LLC or Google Colab.',
      'features.title': 'What it does',
      'features.f1.title': 'Read-only visibility', 'features.f1.desc': 'Query subscription tier, CU balance, eligible GPU specs and active runtimes through Colab v1beta read-only endpoints, clearly separating eligibility from memory shape.',
      'features.f2.title': 'Bounded, eligibility-aware requests', 'features.f2.desc': 'Match the configured accelerator and memory shape strictly without silent downgrade; back off on HTTP 429 using Retry-After with configurable round and duration caps.',
      'features.f3.title': 'Duplicate-allocation guard', 'features.f3.desc': 'Check active runtimes before every round. If a submission result is ambiguous, enter a persistent unconfirmed lock until you verify active Colab runtimes.',
      'features.f4.title': 'Alerts and live dashboard', 'features.f4.desc': 'Optional ntfy.sh push, local Web dashboard, MCP tools, desktop CLI and systemd VPS watcher. Notification content can be sanitized and configured.',
      'platforms.title': 'Actual platform status',
      'platforms.desktop': 'Runs locally on Node.js ≥ 22 with CLI, local Web dashboard and 5 MCP tools. Supports OAuth PKCE loopback, proxies and one-click VPS deployment.',
      'platforms.vps': 'Zero-dependency 4-module systemd watcher supporting root/sudo/user modes and ntfy alerts; optional local port forwarding with the official Colab CLI.',
      'platforms.android': 'Native Kotlin + Jetpack Compose app using Android AuthorizationClient, with no PC, VPS or Node.js required. Public beta signed APK is available; GPU allocation depends on account eligibility, live capacity and platform quotas.', 'platforms.androidDownload': 'Download signed APK ↗',
      'start.title': 'Get started',
      'start.s1.title': 'Desktop / VPS: you configure OAuth', 'start.s1.desc': 'Enable the Colab API in your own Google Cloud project, create a Desktop OAuth client and download its JSON, add your account as a test user during Testing, then run the desktop app or deploy the VPS watcher.',
      'start.s2.title': 'Android: developer configures once, users just sign in', 'start.s2.desc': 'The developer registers the Android OAuth client once using the package name and signing SHA-1. Ordinary users do not create a Cloud project, create an OAuth client, or import any JSON; download the signed APK, install it, and tap Google Sign-In.',
      'start.s3.title': 'Check first, then configure', 'start.s3.desc': 'Inspect CU, eligibility and active runtimes first, then set GPU priority, interval and round limits. Allocated runtimes consume CU until released.',
      'start.note': 'Stopping the watcher or closing the terminal does not release an allocated Colab GPU. Release it in Colab Active Sessions or inside the app. You are responsible for all allocation requests and resulting CU consumption.',
      'contact.title': 'Contact & repository', 'contact.desc': 'For issues, security reports or collaboration, use email. Source code, issues and release notes live on GitHub.',
      'thanks.title': 'Open-source acknowledgements',
      'thanks.lead': 'Orca Colab stands on the shoulders of the open-source community. The projects below provided an essential foundation or technical reference, and we thank their authors.',
      'thanks.primary.badge': 'Primary thanks · early foundation',
      'thanks.primary.desc': 'An important foundation for Orca Colab early development. Our OAuth and Colab API integration builds on this upstream project (audited commit 324b297d86cd16e25c1a9475c58bdcb4f9e82a2e), under its MIT License with the original copyright notice preserved.',
      'thanks.ref.badge': 'Technical reference · optional dependency',
      'thanks.ref.desc': 'The official Google Colab command-line tool, used as technical reference and an optional runtime dependency for OpenSSH local port forwarding. Its code is not embedded in this project; it is licensed under Apache License 2.0.',
      'thanks.license': 'License',
      'thanks.foot': 'Orca Colab itself is released under the MIT License. See the repository LICENSE and upstream repositories for full notices; we are not officially affiliated with or endorsed by these projects.',
      'privacy.title': 'Privacy Policy',
      'privacy.s1.title': '1. Nature and scope', 'privacy.s1.body': 'Orca Colab is an independent third-party open-source project and is not affiliated with, sponsored by, or endorsed by Google LLC or Google Colab. This policy covers the desktop, Linux VPS watcher and Android native client (public beta). The source is public on GitHub for audit.',
      'privacy.s2.title': '2. Google OAuth scopes and purposes', 'privacy.s2.body': 'The project requests only these OAuth scopes to access your own Google Colab account:', 'privacy.s2.colab': '<code>https://www.googleapis.com/auth/colaboratory</code> — read subscription tier, CU balance, GPU eligibility and active runtimes; submit or release Colab runtime allocations per your configuration.', 'privacy.s2.email': '<code>openid</code>, <code>https://www.googleapis.com/auth/userinfo.email</code> — requested by Android AuthorizationClient and the legacy desktop loopback flow to identify the authorized account; never used for advertising or profiling.', 'privacy.s2.profile': '<code>https://www.googleapis.com/auth/userinfo.profile</code> — basic profile scope requested by default by Android AuthorizationClient solely to complete Google sign-in; not used for profiling or advertising.',
      'privacy.s2.note': 'The project does not request Google Drive, Gmail or other user-data scopes, and does not read, store or transmit notebook content, files or code inside Colab runtimes.',
      'privacy.s3.title': '3. Credentials and local storage',
      'privacy.s3.desktop': '<strong>Desktop / VPS:</strong> OAuth client info, tokens, policy config and state are stored in the user-local data directory (default <code>~/.orca-colab/</code>, overridable via <code>COLAB_OPS_DATA_DIR</code> or <code>ORCA_COLAB_DATA_DIR</code>), with 0600 file and 0700 directory permissions; logs and state are sanitized.',
      'privacy.s3.android': '<strong>Android:</strong> configuration and tokens are encrypted with an AES-GCM key held in Android Keystore and <code>android:allowBackup="false"</code>. Native Android mode uses Google Play Services AuthorizationClient client-side access tokens, stores no refresh_token and sends credentials to no project server.',
      'privacy.s3.no_server': '<strong>No middle server:</strong> the project operates no OAuth token-exchange, relay or proxy server. All Colab API requests go directly from your device to <code>colaboratory.googleapis.com</code> and <code>colab.research.google.com</code> (an optional HTTP proxy is configured by you).',
      'privacy.s4.title': '4. Third-party transfers and optional notifications', 'privacy.s4.body': 'Only if you configure ntfy notifications does the app POST event titles and sanitized status text (such as spec, round, time and runtime name) to your chosen ntfy service (default <code>https://ntfy.sh</code>). Public topics are unprotected; use a high-entropy topic or a private HTTPS topic with Bearer auth. Apart from optional notifications and the GitHub repository, the project does not share personal data or credentials with third parties and does not use them for advertising or independent profiling.',
      'privacy.s5.title': '5. Retention and deletion', 'privacy.s5.body': 'There is no cloud account database. You may delete the local data directory (<code>~/.orca-colab/</code> or custom DATA_DIR), tap Sign out or clear app data on Android to remove local tokens and settings. Android also allows revoking authorization in system settings. No separate project-side copy remains after local deletion.',
      'privacy.s6.title': '6. Revoking Google access', 'privacy.s6.body': 'You can revoke Orca Colab access at any time in your <a href="https://myaccount.google.com/permissions" target="_blank" rel="noopener noreferrer">Google Account third-party permissions page</a>. Revocation invalidates stored local tokens and requires reauthorization. Android native mode can also clear the authorization cache via Google Play Services.',
      'privacy.s7.title': '7. Google API Services User Data Policy compliance', 'privacy.s7.body': 'Use and transfer of information received from Google APIs complies with the <a href="https://developers.google.com/terms/api-services-user-data-policy" target="_blank" rel="noopener noreferrer">Google API Services User Data Policy</a>, including the Limited Use requirements: data is used only to provide the requested Colab status monitoring, GPU eligibility checks and runtime allocation features; access and user data are not transferred to third parties for advertising, marketing or independent profiling, nor transferred to other services without user consent.',
      'privacy.s8.title': '8. Contact', 'privacy.s8.body': 'Privacy questions: <a href="mailto:hello@chunshangdaren.com">hello@chunshangdaren.com</a>.',
      'terms.title': 'Terms of Service',
      'terms.s1.title': '1. Independent third-party open-source project', 'terms.s1.body': 'Orca Colab is independent third-party open-source software released under the MIT License. It has no official affiliation, authorization, sponsorship or endorsement by Google LLC or Google Colab. Use is also subject to Google Account terms, the Google API Services User Data Policy and Colab service rules.',
      'terms.s2.title': '2. Scope and user responsibility', 'terms.s2.body': 'The project provides status queries, eligibility monitoring and user-configured runtime allocation/release for your own Colab account. Desktop and VPS users configure their own Google Cloud OAuth client. On Android, the developer registers the Android OAuth client once using the package name and signing SHA-1; ordinary users do not create a Cloud project, create an OAuth client, or import JSON, and simply tap Google Sign-In after installing the official release. Users remain responsible for their Google account and quotas, and for all Compute Units consumption, billing and quota effects. The project does not bypass platform anti-abuse controls, rate limits or resource allocation policies.',
      'terms.s3.title': '3. CU consumption and runtime release', 'terms.s3.body': 'Allocated Colab GPU runtimes consume CU until released or reclaimed by the platform. Stopping the local watcher, closing the terminal, uninstalling the app or stopping the foreground service does not automatically release remote instances. Release unused instances in Colab Active Sessions or inside the app.',
      'terms.s4.title': '4. As-is software and no warranty', 'terms.s4.body': 'The software is provided "as is" without warranties of any kind, express or implied, including availability, fitness for a particular purpose or non-infringement. The Android native client is a public beta (android-v1.0.0-beta.1) distributed as a signed APK in the GitHub Release; beta features and interfaces may change at any time, and GPU allocation remains subject to platform eligibility, capacity and quotas. See the repository LICENSE file.',
      'terms.s5.title': '5. Limitation of liability', 'terms.s5.body': 'To the maximum extent permitted by applicable law, the authors and contributors are not liable for any direct, indirect, incidental, special or consequential damages arising from use or inability to use the software, including CU charges, data loss, business interruption or account restrictions.',
      'terms.s6.title': '6. Changes and termination', 'terms.s6.body': 'Features may change or support may end as Colab APIs or Google OAuth policies evolve; continued compatibility is not guaranteed. You may stop using the software and delete local credentials at any time; revoking Google access disables the affected features.',
      'terms.s7.title': '7. Contact', 'terms.s7.body': 'Terms questions: <a href="mailto:hello@chunshangdaren.com">hello@chunshangdaren.com</a>.'
    }
  };
  function current() {
    try {
      var saved = localStorage.getItem('lang');
      if (saved === 'en' || saved === 'zh') return saved;
    } catch (e) {}
    return (navigator.language || '').toLowerCase().startsWith('zh') ? 'zh' : 'en';
  }
  function apply(lang) {
    document.documentElement.lang = lang === 'zh' ? 'zh-CN' : 'en';
    document.querySelectorAll('[data-i18n]').forEach(function (el) {
      var v = dict[lang][el.getAttribute('data-i18n')];
      if (v !== undefined) {
        if (/<(code|a|strong|em|br)\b/i.test(v)) el.innerHTML = v;
        else el.textContent = v;
      }
    });
    var btn = document.getElementById('langToggle');
    if (btn) btn.textContent = lang === 'zh' ? 'EN' : '中文';
    try { localStorage.setItem('lang', lang); } catch (e) {}
  }
  var lang = current();
  apply(lang);
  var toggle = document.getElementById('langToggle');
  if (toggle) toggle.addEventListener('click', function () { apply(current() === 'zh' ? 'en' : 'zh'); });
})();
