# 腕上 Git · WristGit 0.2

面向 Android 5.0 及以上的独立第三方客户端。无需手机配对。请在联网且可用 GitHub API 的设备上使用，旧系统可能有证书兼容问题。

左右滑动或点击标签切换页面。发现页按星标列出 Android 主题仓库。搜索支持 GitHub 仓库搜索语法。点仓库进入概览，点标题返回。收藏仅保存在本机。Issue 和 PR 展示最近更新的开放条目，点开阅读纯文本正文。列表限前十项，匿名访问有频率限制。

## 构建
解压后将本目录内容连同隐藏目录 .github 一起推到 GitHub 仓库根目录。启用 Actions 后，打开 Actions → Android APK → 成功的运行 → Artifacts → WristGit-debug，解压后安装调试 APK。不同构建的调试签名可能不同，卸载会清空收藏。
本地可用 JDK 17、Android SDK 35 和 Gradle 8.9 在本目录运行 gradle assembleDebug。输出在 build/outputs/apk/debug/。未附 Gradle Wrapper。

## 账号登录

在「我的」登录后，点用户名查看自己的公开仓库。访客也可搜索和收藏。收藏只保存在本机，各账号共用。

- **设备码登录**。维护者在 [GitHub OAuth Apps](https://github.com/settings/developers) 注册自己的 OAuth App，主页和回调地址可填写项目主页，启用 Enable Device Flow。在仓库 Settings → Secrets and variables → Actions → Variables 添加 WRISTGIT_CLIENT_ID 后重新构建。只填写公开的 Client ID，切勿填 Client Secret。未内置 ID 的包支持手动填写自己的 Client ID。手机打开 https://github.com/login/device ，输入手表显示的设备码并核对应用，保留手表授权页直至完成。默认不请求附加 scope。
- **令牌登录**。在 [GitHub 设置](https://github.com/settings/personal-access-tokens/new) 创建短期、仅限公开仓库只读的 fine-grained token，无需额外权限。在手表输入该令牌，应用通过 GitHub /user 验证身份。不要将凭据发给任何人。请勿授予写入或私有仓库访问权限。

凭据只通过 HTTPS 发往 GitHub。Android 6.0 及以上使用 Android Keystore 和 AES-GCM 保存凭据，系统不支持时仅保留在内存中。退出登录清除本机登录状态。如需撤销授权，请到 GitHub 设置中撤销 OAuth 授权或删除对应令牌。旧版 Android 设备可能不支持 GitHub 所需的 TLS 或证书。
