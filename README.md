# 腕上GitHub · WristGit 0.2.1

面向 Android 5.0 及以上的独立第三方客户端。无需手机配对。请在联网且可用 GitHub API 的设备上使用，旧系统可能有证书兼容问题。

左右滑动或点击标签切换页面。发现页按星标列出 Android 主题仓库。搜索支持 GitHub 仓库搜索语法。点仓库进入概览，点标题返回。收藏仅保存在本机。Issue 和 PR 展示最近更新的开放条目，点开阅读纯文本正文。列表限前十项，匿名访问有频率限制。

## 构建
打开 [Android APK](https://github.com/Steve16234/WristGit/actions/workflows/android.yml) → 最近成功的运行 → Artifacts → WristGit-debug，解压后安装调试 APK。不同构建的调试签名可能不同，卸载会清空收藏。
本地可用 JDK 17、Android SDK 35 和 Gradle 8.9 在本目录运行 gradle assembleDebug。输出在 build/outputs/apk/debug/。未附 Gradle Wrapper。
应用源码使用 Kotlin，位于 `src/main/kotlin/dev/wristgit/`。运行 `gradle testDebugUnitTest` 可在本地测试设备码授权轮询，无需连接手表或使用 GitHub 凭据。

## 账号登录

在「我的」登录后，点用户名查看自己的公开仓库。访客也可搜索和收藏。收藏只保存在本机，各账号共用。

- **设备码登录（推荐）**。在手表上选择「我的 → 设备码登录」，在手机上打开 [github.com/login/device](https://github.com/login/device)，输入手表显示的设备码，核对应用名称 WristGit 后授权。手表会自动显示账号。请保留授权页，切换标签会取消登录。应用不请求额外权限，令牌到期后需重新登录。
- **令牌登录**。在 [GitHub 设置](https://github.com/settings/personal-access-tokens/new) 创建短期、仅限公开仓库只读的 fine-grained token，无需额外权限。在手表输入该令牌，应用通过 GitHub /user 验证身份。不要将凭据发给任何人。请勿授予写入或私有仓库访问权限。

凭据只通过 HTTPS 发往 GitHub。Android 6.0 及以上使用 Android Keystore 和 AES-GCM 保存凭据，系统不支持时仅保留在内存中。退出登录清除本机登录状态。如需撤销授权，请到 GitHub 设置中撤销 OAuth 授权或删除对应令牌。旧版 Android 设备可能不支持 GitHub 所需的 TLS 或证书。

## 二次开发

构建默认使用 WristGit 的公开 OAuth Client ID。发布自己的版本时，请[注册独立的 OAuth App](https://github.com/settings/applications/new)，启用 Enable Device Flow，在 Actions 仓库变量或本地环境变量中设置 `WRISTGIT_CLIENT_ID`。无需 Client Secret，请勿将密钥写入源码或 APK。
