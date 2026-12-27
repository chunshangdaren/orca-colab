# Orca Colab 官方网站

静态双语文档站，使用 Cloudflare Pages 免费托管，无后端、无构建步骤。

## 目录

- `index.html`：项目介绍、功能、平台状态、开始使用、GitHub 与联系方式
- `privacy.html` / `privacy/index.html`：隐私政策（中文，支持 EN 切换）
- `terms.html` / `terms/index.html`：服务条款（中文，支持 EN 切换）
- `assets/style.css`：响应式暗色科技风样式
- `assets/i18n.js`：中英文双语词典与切换逻辑
- `evidence/`：公网截图、HTTP/DNS 检查结果与配置记录
- `交付报告.md`：本次官网搭建与 Google OAuth 发布准备验收报告

## 本地预览

```bash
cd website
python -m http.server 8789 --bind 127.0.0.1
# 打开 http://127.0.0.1:8789/
```

## 线上地址

- https://colab.chunshangdaren.com/
- https://colab.chunshangdaren.com/privacy
- https://colab.chunshangdaren.com/terms

Cloudflare Pages 项目：`orca-colab-website-v1`（`orca-colab-website-v1.pages.dev`），自定义域 `colab.chunshangdaren.com` 已绑定并处于活动状态。

## 内容原则

- Android 客户端标注为 **BETA · 测试中**，不提供 debug APK 下载。
- 明确声明独立第三方开源项目，与 Google 无官方隶属关系。
- 隐私政策依据 `oauth.mjs`、`watcher.mjs`、`ntfy.mjs`、`ui-server.mjs`、`vps-deploy.mjs` 及 Android `Stores.kt` / `OAuthManager.kt` 的实际数据行为编写。
- 部署新版本时请使用正斜杠路径打包（`assets/style.css` 等），不要使用 Windows 反斜杠条目名，否则 Cloudflare Pages 会把路径当扁平文件名导致样式 404。
