# 腕上GitHub · WristGit 0.4.0

面向 Android 5.0 及以上的独立第三方客户端。无需手机配对。请在联网且可用 GitHub API 的设备上使用，旧系统可能有证书兼容问题。

左右滑动或点击标签切换页面，顶栏固定，滑块随下方内容同步移动。发现页默认按星标列出 Android 主题仓库。搜索支持 GitHub 仓库搜索语法。点仓库进入概览，点标题返回。收藏仅保存在本机。Issue 和 PR 默认展示最近更新的开放条目，点开阅读 Markdown 正文。列表默认加载 10 条，匿名访问有频率限制。发现页顶部下拉刷新，滑到底部自动加载下一页（也可点击「加载更多」）；加载失败可重试，保留已加载的仓库，遵守 GitHub 搜索最多 1000 条的限制。

## 代码、Markdown 和下载

在仓库「概览」选择 README、浏览代码或 Releases。

- 代码浏览支持切换分支、逐级进入目录、按行号分页读源码。点顶栏或向右滑动返回。GitHub 目录接口最多返回 1000 项。
- Markdown 文件可切换预览与源码。Issue、PR 和版本说明也支持 Markdown。支持标题、引用、代码块、表格和任务列表，不自动加载远程图片。出于手表内存限制，Markdown 文件最大渲染 96 KB，UTF-8 文本文件最大预览 256 KB。二进制或更大的文件可直接下载。
- 进入 Release 后可下载发布附件或该标签的源码压缩包。在文件页点「下载文件」下载单个文件。确认后由系统下载管理器保存到公共 Download 目录，在「我的 → 下载管理」刷新进度。仅支持公开 GitHub 下载地址，下载时不传递登录凭据。Android 6–9 首次下载需要授予存储权限。

## 设置

在「我的」点「设置」。选项自动保存在本机。右滑、点标题或按返回键可回到上一级。关闭滑动后仍可用标签切页。

- **外观与显示**可切换五种主题色、界面字号、时钟格式和紧凑卡片。圆屏还可调整边缘缩放开关。
- **操作与启动**可选择下次启动的页面、翻页动画速度、左右滑动和点击振动。Android 8.0 及以上可调节表冠滚动步长，实际效果取决于设备和系统设置。
- **仓库与搜索**可选择发现主题，分别设置发现和搜索排序，隐藏列表简介或统计。每次加载可选 5、10、20 或 30 条，也适用于 Issue 和 PR。
- **Issue 与 PR**可筛选开放、关闭或全部条目，按更新、创建或评论数排序，并单独预览和设置正文字号。
- **GitHub 加速线路**可开启自定义 TLS CONNECT 线路。输入服务端地址、证书 SHA-256 指纹和访问令牌，保存后点「测试线路」。加速服务只转发 GitHub API/登录流量，GitHub 登录凭据仍通过端到端 HTTPS 加密，线路失败不会自动切换直连。系统下载管理器继续使用系统网络，下载前会提示。自建服务端：[隔离部署说明](relay/README.md)。Android 6.0 及以上支持加密保存线路令牌，不支持时仅保留在内存。
- **隐私与数据**可设置禁止截屏、设备码等待时常亮、退出登录前确认。恢复默认设置会保留登录状态和收藏。清空收藏需另行确认，会移除所有账号共用的本地收藏。

## 构建
从 [GitHub Releases](https://github.com/Steve16234/WristGit/releases/latest) 下载最新固定签名的正式版 APK。也可以打开 [Android APK](https://github.com/Steve16234/WristGit/actions/workflows/android.yml) → 最近成功的运行 → Artifacts → WristGit-release，解压后安装。main 分支构建并验签成功后，CI 根据实际 APK 的版本自动创建 `v<versionName>` Release，例如 `v0.3.0`。同版本的 Release 不会被覆盖；发布新版本前递增 `versionName` 和 `versionCode`。CI 从仓库 Actions Secrets 读取 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD` 和可选的 `KEY_PASSWORD`（与密钥库密码相同可省略），签名证书别名为 `release`。构建前后均验证固定证书的 SHA-256 指纹；缺少凭据、签名不匹配或测试失败时不会上传 APK。签名密钥和密码不会写入仓库。
本地可用 JDK 17、Android SDK 35 和 Gradle 8.9 在本目录运行 gradle assembleDebug。输出在 build/outputs/apk/debug/。本地正式版构建使用相同的 `WRISTGIT_KEYSTORE_PATH`、`KEYSTORE_PASSWORD` 和可选 `KEY_PASSWORD` 环境变量，运行 `gradle assembleRelease`；切勿提交密钥文件或密码。未附 Gradle Wrapper。
应用源码使用 Kotlin，位于 `src/main/kotlin/dev/wristgit/`。运行 `gradle testDebugUnitTest` 可在本地测试设备码授权轮询、圆屏缩放、偏好设置和查询参数，无需连接手表或使用 GitHub 凭据。

## 账号登录

在「我的」登录后，点用户名查看自己的公开仓库。访客也可搜索和收藏。收藏只保存在本机，各账号共用。

- **设备码登录（推荐）**。在手表上选择「我的 → 设备码登录」，在手机上打开 [github.com/login/device](https://github.com/login/device)，输入手表显示的设备码，核对应用名称 WristGit 后授权。手表会自动显示账号。请保留授权页，切换标签会取消登录。应用默认不申请新的额外权限，令牌到期后需重新登录。
- **令牌登录**。在 [GitHub 设置](https://github.com/settings/personal-access-tokens/new) 创建短期 fine-grained token，仅选择所需公开仓库；浏览用只读权限，发布 Issue 可为选定仓库授予 Issues: write。在手表输入该令牌，应用通过 GitHub /user 验证身份。不要将凭据发给任何人。请勿授予不必要的权限或私有仓库访问权限。

凭据只通过 HTTPS 发往 GitHub。Android 6.0 及以上使用 Android Keystore 和 AES-GCM 保存凭据，系统不支持时仅保留在内存中。退出登录清除本机登录状态。如需撤销授权，请到 GitHub 设置中撤销 OAuth 授权或删除对应令牌。旧版 Android 设备可能不支持 GitHub 所需的 TLS 或证书。

## 发布 Issue

进入公开仓库 → Issue → 新建 Issue，填写标题和 Markdown 正文，确认目标仓库和账号后发布。应用使用 GitHub 官方 REST API，不通过网页跳转。仓库必须开启 Issue；网络或服务响应不确定时，请先查看 Issue 列表再重试，以免重复发布。默认的设备码登录保持不主动申请写权限。

需要通过设备码授权发布公开仓库 Issue 时，可以在「我的 → 设备码授权 · 发布 Issue」明确授权 `public_repo`。这是 GitHub OAuth 的公开仓库读写 scope，范围不只 Issue，不会要求私有仓库权限。如果只需发布指定仓库的 Issue，优先使用有 Issues: write 权限的 fine-grained token（GitHub 支持的仓库范围内）。已有只读令牌无法发布时需重新授权。

## 二次开发

构建默认使用 WristGit 的公开 OAuth Client ID。发布自己的版本时，请[注册独立的 OAuth App](https://github.com/settings/applications/new)，启用 Enable Device Flow，在 Actions 仓库变量或本地环境变量中设置 `WRISTGIT_CLIENT_ID`。无需 Client Secret，请勿将密钥写入源码或 APK。
