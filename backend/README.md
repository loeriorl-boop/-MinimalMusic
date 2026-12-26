# MinimalMusic 网易云 API 服务

本目录用于部署独立 API 服务。Android 端当前需要一个 HTTPS 基础地址，并调用：

- `/login/qr/key`
- `/login/qr/create`
- `/login/qr/check`
- `/user/account`
- `/search`
- `/song/url/v1`
- `/dj/program`

## Render 部署

1. 登录 Render，并选择 New -> Blueprint。
2. 选择 GitHub 仓库 `loeriorl-boop/-MinimalMusic`。
3. Render 会读取根目录的 `render.yaml`，创建 `minimalmusic-netease-api` Web Service。
4. 等待 Docker 部署成功，复制 Render 分配的 HTTPS 域名。
5. 在 Android APK 的 API 地址栏填写该域名（不要在末尾加路径），再生成登录二维码。

## 重要说明

此服务使用社区维护的第三方网易云 API，并非网易官方 API 或官方授权服务。可用性、接口兼容性及账号风控由上游服务决定。请勿使用他人提供的公开 API 域名提交账号登录信息。部署后应只供本人使用，并关注服务日志、访问控制及平台费用。歌曲和播客节目是否可播放取决于版权、会员和上游返回的音频地址。

Dockerfile 会在构建时从 MFC-Creations/NeteaseCloudMusicApi 拉取上游源码。上游项目要求 Node.js 22+，且不提供服务可用性保证。
