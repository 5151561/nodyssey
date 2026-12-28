# 跨平台维护说明

> **维护范围**：项目当前仅维护 Android（见 [README.md](../README.md) 与 [CONTRIBUTING.md](../CONTRIBUTING.md)），不再主动维护 iOS 或接受 iOS 专属 PR。下方记录保留仓库中现有 KMP 模块划分与 `:iosapp` 壳的结构说明。

Android 和 iOS 共用 Compose 屏幕、导航和 ViewModel。两个平台各自组装依赖，
因此业务规则可以在 Kotlin 内共享，Swift 入口只需加载应用。模块清单见
[工程指南](../AGENTS.md)，数据流和持久化约束见 [架构约定](architecture.md)。

## 修改应该放在哪一层

| 修改 | 共享代码 | 平台差异 |
| --- | --- | --- |
| 屏幕与交互 | `ui/src/commonMain`，通用组件放在 `:designsys` | 系统选择器、浏览器和权限使用平台实现 |
| 帖子正文 | `:richtext` 定义节点并解析 Markdown，`:designsys` 渲染 | 站点投票和代码块由 `:ui` 的 `PostRichContent` 提供 |
| 请求与登录 | `:shared` 定义 `HttpTransport`，`:ui` 共享 `webViewPolicy` | Android 使用 OkHttp 和 CookieManager，iOS 在 WKWebView 与 NSURLSession 之间同步 Cookie |
| 图床 | `:shared` 实现上传协议和进度回调 | 两端都要使用不带论坛 Cookie 的独立客户端 |
| 离线下载 | `:shared` 管理队列和下载逻辑 | Android 用 WorkManager，iOS 前台直接执行，后台由 BGTaskScheduler 接续 |
| 应用更新 | 屏幕通过 `AppContainer` 访问更新接口 | APK 检查与安装仅适用于 Android |

## 验证范围

- `./gradlew jvmTest` 覆盖桌面 JVM 和无窗口组件画廊。Android 测试还要运行 `testDebugUnitTest testAndroidHostTest`。
- 在安装完整 Xcode 的 Mac 上运行 `./gradlew :shared:macosArm64Test`，检查共享逻辑的 Native 兼容性。
- iOS 支持 ARM64 真机和 Apple Silicon 模拟器。模拟器可检查界面和前台下载，后台调度需真机验证。
- 迁移时未完成真机重签安装、真实图床上传、登录后投票、Keychain 凭证读写和带认证的 SOCKS 代理验证。涉及这些路径时单独复测。

## 历史记录

迁移已完成。原始可行性评估、Compose 选型依据和分阶段实测记录保留在 Git 中。
在仓库根目录运行以下命令查看当时的版本。

```sh
git show 91806138:docs/kmp-migration-decision.md
git show 91806138:docs/cmp-ui-decision.md
git show 91806138:docs/kmp-migration-plan.md
```
