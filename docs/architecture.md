# 架构约定

模块职责与工程规则见 [AGENTS.md](../AGENTS.md)，平台差异见 [跨平台维护说明](kmp-migration-plan.md)，功能范围见 [实现状态](implementation-status.md)。

## 1. 核心约定（不可协商的四条）

### 1.1 单一数据源（SSOT）

**任何一份数据只有一个所有者，其他人只能观察，不能持有副本。**

| 数据 | 所有者 | 消费方式 |
|---|---|---|
| 用户设置 | `SettingsRepository`（DataStore） | `collectAsState(settings)` |
| 最近搜索 | `SettingsRepository`（DataStore） | `SearchViewModel` 组合进 UiState |
| 版块列表 | `boards` 表 → `CategoryRepository.boards`（Flow） | ViewModel `onEach` 镜像进 UiState |
| 帖子列表 | `posts` + `feed_positions` 表 → `PostRepository.feed()` | `collectAsLazyPagingItems()` |
| 帖子详情 | `post_details` + `post_comments` 表 → `PostRepository.thread()` | ViewModel `onEach` 镜像进 UiState |
| 已读状态 | `post_read_marks` 表 | 在 SQL 里 join 进列表行，UI 不再单独查 |
| 帖子读到哪一楼 | `post_reading_positions` 表 → `ReadingPositionStore` | `PostDetailViewModel` 开屏读一次，滚动时防抖写回 |
| 我的资料 | `self_profile` 表 → `ProfileRepository.observeProfile()` | 先回放同会话缓存，再后台刷新写回 Room |
| App 设置与通知轮询配置 | `SettingsRepository`（DataStore） | UI 与 `NodysseyApp` 分别 collect 同一设置流 |
| 隐私协议文档 | `TermsRepository` 的单次结果 | `PrivacyViewModel` 持有当前加载状态；失败不写入伪造正文 |

**需要离线持久化的内容以 Room 为 SSOT，设置以 DataStore 为 SSOT；一次性远程文档由对应 Repository
负责。** 对帖子链路而言，这不是“加个缓存”，而是把数据所有权从 ViewModel 搬到数据库：ViewModel
不再持有帖子列表，`PostListUiState` 里连 `posts` 字段都没有了。

版块列表直接观察 Room 的 `boards` 表。Repository 再保存一份可变列表会让刷新结果依赖调用顺序。

### 1.2 单向数据流（UDF）

```
读：Room(SSOT) → Repository → ViewModel → 不可变 UiState → Compose
写：Compose 事件 → ViewModel 方法 → Repository → 网络/本地存储 → SSOT 更新 → 触发上面的读
```

- `UiState` 是 `data class`，全部字段不可变。
- ViewModel 只通过 `_uiState.update { }` 改状态，不暴露 `MutableStateFlow`。
- Composable 不持有业务状态，不直接调 Repository。
- **刷新成功的回调里不许直接写内容进 UiState。** 内容只能从 Room 的观察流里回来，
  否则同一份数据有两条到达屏幕的路径，两条就会不一致。见 `PostDetailViewModel.load()` 的 `onSuccess`：
  它只清 loading 标志。

**分页是例外，而且是官方认可的例外**：列表的行、loading 和错误状态由 `PagingData` /
`CombinedLoadStates` 承载，不进 `PostListUiState`。把它们镜像进 UiState 就等于又造了一份副本。
所以 `PostListUiState` 只剩"不是列表的东西"：版块和当前选中的版块。

### 1.3 依赖显式且可替换

依赖走**构造器注入**，由 `AppContainer` 组装，`NodysseyApp` 创建并向下传递。

**没有全局单例。** 早期版本用过 `object ServiceLocator`，后果是 ViewModel 无法测试——
没有任何办法塞进一个假的 Repository。现在 `AppContainer` 是接口，测试可以整体替换。

**为什么不用 Hilt**：不是技术上不能，是不值得。手工构造器注入同样满足"依赖显式、可替换、作用域正确"，
官方架构指南也明确接受；`:app` 仍只有一个 `AppContainer`，Hilt 换来的主要是注解与生成代码开销。

> **KSP 的阻塞条件已经解除。** 原先的判断是 KSP 版本必须与 Kotlin 版本逐段绑定，
> 但 KSP2 已经**放弃了 `<kotlin 版本>-<ksp 版本>` 的坐标格式**并独立发布。
> 因此 Room 可以继续使用 KSP；升级 Kotlin 时应验证 KSP 与 Room 的实际构建，而不是比较版本字符串。
>
> 也就是说 Hilt 现在随时可以接。之所以没接，是上面那条"不值得"，而不是技术阻塞——
> 别再把"等 KSP"写进任何待办里。真要迁移的话，把 `AppContainer` 的各 `by lazy` 换成
> `@Module @Provides`，ViewModel 加 `@HiltViewModel`，因为已经是构造器注入，改动是机械的。
>
> **教训**：把"最新版本是 X"写进架构文档，就等于给文档设了一个静默过期时间。
> 这类判断要写清依据（坐标格式、编译目标），下一个人才能自己复核，而不是照抄一个过期结论。

### 1.4 数据层不产生用户可见文案

`SiteError` 表示失败原因，`SiteException` 可以附带服务端原因或诊断信息。
`:ui` 中的 `StatusStates` 和 `SiteErrorRecovery` 负责本地化提示和恢复操作。

### 1.5 一次论坛读取经过哪些检查

1. 两个平台把同一个 `SessionRepository.reads` 交给 `ForumTransport` 和
   `OfflineFirstPostRepository`。同一会话内，请求头和 URL 都相同、没有请求体的并发 GET
   共用一次请求。最后一个调用者取消时中止请求，完成后不复用结果。写请求单独发送。
   写请求返回后，新读取不会加入此前的请求。会话切换时，仍在等待的调用方收到会话失效错误。
2. `RetryingTransport` 只重试 502–504 的 GET，遇到验证页立即停止。每次实际尝试都经过
   请求策略，搜索首发无需等待，后续尝试至少间隔两秒。每次尝试单独签名并处理 Cookie。
3. `accessFailure` 统一判定验证、429 和 401。HTML、JSON 和重定向各自检查剩余响应。
   论坛外框不能抵消 HTTP 错误。搜索词过短的 404 和私有帖的 404 分别保留具体原因。
4. 板块、搜索和帖子详情各自确认内容结构。分页器明确标出的当前页必须与请求一致。
   首楼只在第一页要求出现。空搜索可以没有列表，
   但必须有对应的空结果提示。通知和私信区分空数组、缺失数组和明确的业务拒绝。
5. 列表和详情在发请求前记录会话与缓存版本，进入 Room 写事务后复核。搜索结果替换和旧搜索清理
   在同一事务内完成。追加时复核分页键，丢弃已被替换的搜索结果。退出时先暂停新读取并取消
   在途读取，再清理缓存和 Cookie。
6. `PostReadDiagnostics` 在内存中累计帖子读取的网络失败、站点拒绝、解析失败及离线副本使用次数。
   Android 网络自检展示进程启动以来的次数。一次读取失败后成功回退会分别计入失败和回退。

---

## 2. 分层

```
:app / :iosapp   平台壳。Activity/入口、DI 容器组装、WorkManager/BGTaskScheduler、
                 通知、图片选择器——命名平台而不是命名屏幕的那些部分

:ui              Compose 屏幕 + ViewModel + 导航（io.github.nodyssey.ui）
  ├ Route(有状态) + Screen(无状态) 分离，Screen 可 @Preview 可测
  ├ 屏幕只依赖 UiState / LazyPagingItems 和回调，不认识 Repository
  ├ ViewModel 镜像 SSOT 进 UiState，转发用户意图，不持有内容
  └ Navigation.kt + 七个按区域拆分的 entry 文件（TabEntries 等），共享捕获
    显式化为 StackEntryScope，每个 tab 栈一份——导航层不做仓库直调，
    由 :ui 的 UiImportBoundaryTest 机器守护

:shared          业务核心（Kotlin Multiplatform，四平台）
  ├ model/       领域模型
  ├ core/html    Ksoup 解析，选择器全部集中在 Selectors.kt
  ├ core/net     HttpTransport 契约（OkHttp/NSURLSession 各是一个实现）、
                 Cookie 桥、challenge 检测
  ├ core/update  版本名比较与 Release 说明裁剪
  ├ data/        Repository：PostRepository（离线优先）、FeedRemoteMediator、
                 CategoryRepository、ProfileRepository、OfflineLibrary（离线下载
                 引擎）、imagehost/（六家图床 client）、update/、settings/、session/
  └ data/local   Room：实体、DAO、TypeConverter、迁移（schema 在 shared/schemas/）

:designsys       主题与不含站点知识的组件；:richtext 是它画的那棵 RichNode 树
```

**线程约定**：
- `AppDispatchers` 注入，任何地方不得直接引用 `Dispatchers.IO/Default`。
- 网络在 `dispatchers.io`，**解析在 `dispatchers.default`**（80 KB 页面的 jsoup 解析是真 CPU 活）。
- Repository 保证主线程安全，调用方不需要自己切线程。Room 的 suspend DAO 自带这个保证。

**时间约定**：
- **不许直接读 `System.currentTimeMillis()`。** 注入 `AppClock`。
  缓存新鲜度决定"打开这个屏幕要不要发请求"，那是真逻辑，必须能测；
  而需要真的 sleep 才能测的过期逻辑，等于没人会测。

**站外图床约定**：
- NodeSeek 自己**没有图床**——帖子里只存 Markdown，图片全是外链，网页版编辑器上那句
  「NodeImage已就绪」来自浏览器扩展而不是站点。所以图床是一个独立账号的独立服务，
  用哪一家是用户的选择：`data/imagehost/` 里放着六个 client（nodeimage、兰空 Lsky Pro、
  简单图床 EasyImage、sm.ms、imgbb、自定义），一次生效一个。
- **协议只在 client 里。** 编辑器、附件栏、图床设置页都只跟 `ImageHostRepository` 说话，
  它拿字节换回一个 URL；哪一家产生的这个 URL，上面没有任何一层有资格问。加一家 = 加一个
  `ImageHostClient` + 一个枚举项，编辑器一行都不用动。
- **凭证按图床分开存**（DataStore `imagehost`，key 前缀是 `ImageHostProvider.id`），换回去不用重贴。
  枚举里的 `id` 是写进存储的字符串，改名等于让所有选了那家的人静默掉线。
- **一次性迁移**：旧版本只有 nodeimage 一家，Key 存在自己的 `nodeimage` 文件里的 `api-key`。
  `LegacyNodeImageKeyMigration` 把它搬进新库一次，否则升级等于把已经配好的人全部断开，
  而他们第一次听说这事会是在写帖子写到一半配图失败的时候。
- **图床使用独立客户端。** Android 的图床请求不携带论坛 Cookie，也不自动补论坛 Referer。
  连接池是共享的——连接池本来就按 host 分桶，不会串。
- 错误类型也是分开的（`ImageHostError`，不是 `SiteError`）：NodeSeek 的 401 意思是
  "去论坛登录"，图床的 401 意思是"你的凭证不对"，把后者导去论坛登录页是帮倒忙。
- **nodeimage 的列表和删除要走 `/api/v1/`。** 不带版本号的 `/api/images`、`/api/images/{id}`
  是网页自己用的 cookie 接口，拿 API Key 去调只会得到 401
  `{"error":"未认证，请先通过NodeSeek授权登录"}`——App 曾因此以为这家只能上传（2026-07-28）。
  Key 认证的是 `GET /api/v1/images`（一次返回全部，`page`/`limit` 被忽略）和
  `DELETE /api/v1/delete/{id}`，2026-10-08 用真 Key、不带 cookie 实测通过。
- **nodeimage 上传响应有两种形状，两种都要读。** Key 认证的 `/api/upload` 回 snake_case 且 URL 嵌在
  `links.direct` 里；网页版 cookie 认证的 `/upload` 回扁平的 `url`。只读后者，就是"图床已经存下了
  图，App 却报上传失败"那个 bug。
- **每家都有一处会被通用实现做错的地方**，各自有回归测试兜着：兰空的 `size` 单位是 **KB**
  （上游存的是 `getSize() / 1024`），简单图床**从不设置 HTTP 状态码**、失败也是 200，
  sm.ms 的 `Authorization` **不带 `Bearer` 前缀**，imgbb 的 key 走 **query string**，
  自定义图床则是取值路径找不到时把原始响应带进错误里——那是用户唯一能据此改对路径的东西。
- **没有列表接口的图床要说出来**（`ImageHostProvider.browsable`）。简单图床和 imgbb 只有上传端点，
  画一个空相册会被读成"图床把我的图弄丢了"，而这两件事的处理方式完全不同。

**应用内更新约定（github.com）**：
- 分发渠道就是本项目的 GitHub Releases，所以「更新」= 下载那个 Release 上的签名 APK 并交给系统
  安装器。数据层在 `data/update/`，纯粹的版本号比较在 `core/update/VersionNames.kt`。
- 更新检查和 APK 下载使用独立的 `OkHttpClient`，只发送应用自己的 User-Agent，不携带论坛 Cookie 和 Referer。
- **不碰 `api.github.com`，读自己发布的静态清单。** 「有没有新版」最顺手的写法是
  `GET /repos/<repo>/releases/latest`，这条路走过，也正是它把这件事教明白的：匿名调用是
  **每 IP** 60 次/小时，和同一个 NAT、同一个代理出口后面的所有客户端共享，所以一台一整天没问过
  GitHub 的手机照样收到 403。这不是加个兜底能解决的问题，是给陌生人分发的客户端选错了协议。
  桌面端成熟的做法——Sparkle 的 appcast、electron-builder 的 `latest.yml`——是发版时在安装包旁边
  放一份很小的静态元数据，客户端只读它。本项目照这个形状来：`release.yml` 往 `updates` 分支写
  `stable.json` / `dev.json` / `changelog.json`，这个分支由 **GitHub Pages** 发布，客户端读
  `https://5151561.github.io/nodyssey/<文件>`，APK 仍然挂在 Release 上。
  **不是 `raw.githubusercontent.com`**——它服务的是同一个分支，也是第一版选的地址，但 raw 自己也按
  IP 限流：在测试用的那个代理出口上它对所有人回 429，和当初离开 API 的原因一模一样，只是换了个
  主机名。Pages 那条在同一根网线上 0.7 秒回 200。**仓库设置里 Pages 必须一直指向 `updates` 分支**；
  关掉的话这三个文件就是 404，客户端会照实报错而不是说「已是最新」。读的一端是 `core/update/UpdateManifestSource.kt`，写的一端是
  `.github/scripts/build-update-manifests.py`——**两头是同一份协议，字段名改一边就等于改坏**，
  `:shared` 的 fixture（`UpdateManifestTest`）就是那个脚本的输出，改坏了测试会先报。
- **协议是自己的，所以能往里加东西。** 清单带 `sha256`，下载完先比对再交给安装器：APK 有签名、
  系统安装器会验，所以这一步防的不是恶意包，而是把「下歪了」和「下坏了」区分开——否则两种都只会
  得到一句「解析包时出现问题」。以后要加最低系统版本、灰度比例、强制更新，也是改自己的文件，
  而不是去 GitHub 的字段里找一个意思差不多的。`schema` 对不上就整份不认：更新这件事不适合猜。
- **dev 版是一个开关，默认跟着手上这个包走**（`UserSettings.updateDevChannel`，「设置 › 关于 ›
  接收 dev 版更新」）。默认值是 `isPreReleaseVersionName(appVersion.name)`，由 `AppContainer` 喂给
  `SettingsRepository`：装的是 `1.2.9-dev.3` 就默认开，正式版就默认关。写死成「关」是个假中立——
  `stable.json` 里最新的是 `1.2.8`，比 `1.2.9-dev.3` 还旧，于是这台机器会诚实地回答「已是最新」，
  并且一直这么回答到 `1.3.0` 发出来为止：中间发多少个 dev 版都听不见。用户自己翻过的开关照样说了
  算，两个方向都算——关掉就是「我先待在这个包上」，不会被这个默认值翻回去。
  两个渠道各有一份清单，地址对称：`stable.json` 只由正式版写，`dev.json` 每次发版都写——想要
  dev 的人要的是「最新的那个」，正式版发出来之后最新的就是它。开关翻面立刻强制重查一次：落盘的
  那条记录回答的是另一个渠道的问题，沿用它等于让开关一整天看着没反应。清单里的 `channel` 一路
  带到界面上，更新卡和启动提醒都要写明这是测试包——dev tag 没有自己的 CHANGELOG 段落，不说就和
  一个正式版长得一模一样。
- **更新日志读 `changelog.json`，不是打包进来的 CHANGELOG.md。** 装了几个月的旧包也要能看到这
  期间发了什么，而随包带的那份只到它自己那次构建为止。那个文件由脚本从 `CHANGELOG.md` 的版本
  章节生成，dev tag 会额外插一条自己（它在 CHANGELOG.md 里没有章节），关掉 dev 开关的人看不到它。
- **请求少到一天两次。** 检查更新和更新日志各自缓存一天（`CHECK_INTERVAL_MILLIS`），
  「检查更新」和日志页的「刷新」是强制的那条路。静态文件没有配额，但省下的请求同样是省下的电
  和流量，而且更新检测本来就不需要分钟级。
- **比较的是清单里的 versionName 和 `PackageManager` 报的 versionName**，不是 versionCode——
  Release 上没有 versionCode。预发布后缀按 semver 比：`-dev.N` 排在同号正式版之前，N 按数字比而不是按字典序，
  否则 `dev.10` 会被读成比 `dev.9` 旧。`release.yml` 里那道「tag 必须等于 versionName」的闸门是这件事成立的前提，
  它读的是 `gradle.properties` 的 `nodyssey.versionName`——版本号写在那里而不是模块的构建文件里，
  因为工作流要在不跑 Gradle 的情况下读到它。
- **`PackageInstaller` 而不是 `FileProvider` + `ACTION_VIEW`。** 会话直接读我们自己的流，不需要
  导出任何 URI，也不需要给别的应用授权；结果以状态码回到 `ApkInstallResultReceiver`，而不是在
  另一个 Activity 打开的瞬间丢失。**不设 `setAppPackageName`**：debug 构建的 id 带 `.debug` 后缀，
  写错会让会话当场失败，等于这条路在它被开发的那种构建上不可测。
- **更新器活在容器里，不在 ViewModel 里。** 下载要能熬过用户退出关于页去看别的，红点要能同时被
  设置页和「我的」读到。为此 `DefaultAppContainer` 有一个进程级 `appScope`，目前只有它一个租户。
- **上次检查的结果落盘**（`SettingsRepository` 的更新簿记，和 `notificationSeenCounts` 同类，
  不进 `UserSettings`）：红点要在冷启动第一帧就在，而不是一次网络往返之后才出现；
  落盘的答案也让一天之内的重启不再问 GitHub。读出来时**仍然按当前 versionName 过滤一遍**——
  记录会比写下它的那个版本活得久，装完之后那条记录还在说「1.2.0 出了」。
- **启动提醒和红点是两件事，走两条路。** 红点读 `state`（有新版就一直在），提醒读
  `launchReminder`（问一次，按哪个按钮都算答完）。只有 `checkOnLaunch()` 会举起提醒，`check()` 不会——
  打开关于页本身不是「请提醒我」，把它做成 state 上的一个标志就分不开这两者了。对话框挂在
  `Navigation.kt` 而不是任何一屏上：启动检查答复时用户在哪一屏都有可能。
- **「稍后」记的是版本名，不是时间戳。** 「这个版本别再提了」要能一直有效，而下一个 Release 换了名字
  自己就会再问一次——不需要调过期时间，也不需要发版时去清什么。
- **启动时检查更新是 `UserSettings` 里的开关，默认开**，读它的地方是 `NodysseyApp.onCreate`。
  注意在 onCreate 的线程上先把 `appUpdateRepository` 取出来再进协程：构造它要读 `PackageManager`，
  放进协程里就成了在一个可能已经拆掉的环境上读——Robolectric 下会以「上一个测试留下的未捕获异常」
  的形态砸在下一个 `runTest` 上。

**会话约定**：
- **不许硬编码 User-Agent。** 用 `resolveUserAgent()` 从 WebView 读，WebView 那边则**一行都不设**。
  Cloudflare 的 managed challenge 会拿 `User-Agent` header 去和 JS 环境（`navigator.userAgentData`、
  `Sec-CH-UA`）交叉核对，而后者是 WebView 按真实 Chromium 版本上报的，`setUserAgentString` 改不动它。
  header 和 JS 自相矛盾 → 再发一次挑战 → 无限勾选。这个 bug 真实存在过，
  `UserAgentTest` 锁住"UA 来自 WebView"和"WebView 不被覆盖"两条。
  注意 `setUserAgentString` 会把 UA 标记为已覆盖并改变客户端提示的上报方式，
  **所以把它设成它本来就有的值不是 no-op。**
- **cookie 就是会话。** WebView 和 OkHttp 共用 `CookieManager`，没有第二份拷贝，也没有 token 存储。
- `CookieManager` 没有变更通知，所以 `SessionRepository` 的读取是显式调用的，
  **且只有 WebView 那个屏幕会调**。这是刻意的：`generation` 只在用户真的走过一次 WebView 后才变，
  数据层可以安全地拿它当"重新加载"的信号；如果它每次 Cloudflare 轮换 cookie 都变，
  列表就会在用户滚动时自己刷掉。
- **`peek()` 只读不发布，`sync()` 才发布，这个区分是承重的。** WebView 每 500ms 轮询用 `peek()`，
  `sync()` 只在 `onDispose` 调一次。发布会顶 `generation` → 清缓存 → 开始请求；
  在用户还在勾 Cloudflare 勾选框时这么做，等于朝一个进行中的挑战打一串非浏览器流量，
  能把一个本来能过的挑战变成过不去的。同理，`cf_chl_*` 等 Cloudflare cookie 以及 `cf_clearance`
  都排除在账号 `fingerprint` 之外（`isCloudflareCookie`）；`cf_clearance` 单独走 `clearanceFingerprints`
  与 `clearanceGeneration`，这样通过验证仍会推进 `generation` 并刷新内容，而不会把登录用户的阅读记录和缓存当成换号清掉。
- **会话变化后先调用 `PostRepository.prepareSession()`，再重建 Pager。** 列表和详情共享同一代的缓存处理结果。顺序反了，
  `FeedRemoteMediator.initialize()` 会返回 `SKIP_INITIAL_REFRESH`，
  刚登录的用户会继续读未登录时抓的那份列表——这个 bug 真实存在过，
  由 `PostListViewModelTest.signing in refetches the feed instead of serving the signed-out cache` 覆盖。
- **判断"是否登录"靠 cookie 名，是全项目唯一一处猜测。** 因此 `fingerprint`（决定是否刷新的信号）
  刻意不依赖名字：名字猜错只会让"我的"页面的文案不对，内容照样会重新加载。
- **认证缓存带持久化会话标记。** `cache_session` 记录缓存是否可能来自登录态以及 Cookie
  fingerprint。列表或详情通过 `prepareSession` 统一触发 `reconcileSession`。退出、Cookie 过期或切换账号时，
  帖子列表、详情和已读标记在一个事务中清除，版块与设置保留。这样进程恢复也不会先闪出旧账号内容。
- **内置 WebView 不是通用浏览器。** 只允许 HTTPS 的 `nodeseek.com` / `www.nodeseek.com` 主页面；
  帖子外链、图片和跨域跳转交给系统 URI handler。WebView 显式关闭 file/content 访问和混合内容。
- **站外链接走 Custom Tab，靠替换 `LocalUriHandler` 实现。** `NodysseyRoot` 在主题内部把
  浏览器 handler（`:ui` 的 `ui/common/ExternalLinks.kt`）提供给整棵树，所以显式的 `openUri` 调用和
  Compose 自己解析的正文链接注解走同一条路，不会漏掉一处。只接 http(s)：`mailto:` / `tg://` /
  `otpauth://` 原样落回平台 handler，并保留它「无人接收就抛异常」的语义——两步验证页靠这个失败告诉
  用户没装验证器。工具栏取当前 `MaterialTheme` 配色，`setColorScheme` 用 App 自己解析的深浅色而不是
  `COLOR_SCHEME_SYSTEM`（深色和定时会让 App 变深而系统不变）。设置 › 内容 › 站外链接可切回系统浏览器；
  没有浏览器支持 Custom Tab 时，多余的 extras 被忽略，等同于普通 `ACTION_VIEW`。

**导航约定**：
- **`NavDisplay` 必须显式传 `entryDecorators`。** 它的默认值是
  `listOf(rememberSaveableStateHolderNavEntryDecorator())`——只有这一个。少了
  `rememberViewModelStoreNavEntryDecorator()`，`entry {}` 里的 `viewModel()` 就落到 Activity 的
  ViewModelStore 上：返回不清除、`onCleared()` 永不触发，看过的每个帖子都留下一个还攥着整棵评论树的
  `PostDetailViewModel`，读一晚上论坛就是几十份。注意**写了这个参数就覆盖默认值**，
  SaveableStateHolder 那个必须一起列出来，否则丢的是滚动位置。
- **每个 tab 一条返回栈。** 之前切 tab 用 `backStack.clear()`，entry 被移除 →
  SaveableStateHolder 丢掉它的状态 → 列表滚动位置归零。四条栈各自 `rememberNavBackStack`，
  切换只换当前指向哪条。
- **二级 tab 在根部按返回回首页，而不是退出应用。** 现在的做法不再是 `BackHandler`：首页的 entries
  垫在每个二级 tab 的 entries 底下（`homeEntries + tabEntries`），返回就是一次普通的 pop，因此有动画、
  预测性返回手势也有东西可预览。见 `Navigation.kt` 里 `entries` 的注释。
- **顶层导航不要写死 `NavigationBar`。** 用 `NavigationSuiteScaffold`，窗口宽了自己变 rail。
  targetSdk 36 之后大屏不能再拒绝缩放，手机形状的单列布局是会真的被用户看到的。
  隐藏导航用 `NavigationSuiteType.None`——那是「不为导航留空间」，不是画一条空栏。

**取消约定**：
- **禁止用 `runCatching` 包裹挂起函数。** 用 `runCatchingExceptCancellation`。
  `runCatching` 捕获 `Throwable`，而协程取消就是抛异常——包裹挂起调用会把"用户切走了"
  变成"请求失败了"，然后渲染成一个用户没触发过的错误。这个 bug 在本项目真实存在过，
  由 `PostDetailViewModelTest.cancelling an in-flight load does not surface an error` 覆盖。
- 同一条规则对 `RemoteMediator` 同样成立：Paging 会取消 mediator，
  所以 `FeedRemoteMediator.load()` 里 `CancellationException` 必须重新抛出，不能变成 `MediatorResult.Error`。
  由 `FeedRemoteMediatorTest.cancellation propagates instead of becoming an error result` 覆盖。
- 竞态的处理方式变了：原来靠 `requestedSlug` 守卫手工比对，现在切换版块是
  `flatMapLatest` 换一条流 + `cachedIn`，旧流直接被取消，**没有"晚到的响应"可以污染新列表**。

---

## 3. 常见修改

- 屏幕只通过 `AppContainer` 暴露的接口访问业务数据。修改依赖边界时检查 `:ui` 的 `UiImportBoundaryTest`。
- 启动性能测量和基线配置文件生成见 [benchmark](../benchmark/README.md)。
- 发布前在真机和大屏设备上检查 200% 字号与 TalkBack。

**加一个设置项** → 只改 `SettingsRepository`（加 key、加 `UserSettings` 字段、加 setter）。
消费方 collect 就行。**不要**在任何 ViewModel 里缓存它。

**加一个屏幕** → `XxxUiState` + `XxxViewModel`（带 `factory(container)`）+ `XxxRoute`（有状态）
+ `XxxScreen`（无状态、可 Preview）。

**加一个接口调用** → 优先找 JSON 端点（本地笔记 `docs/private/api-notes.md`），没有才抓 HTML。
选择器进 `Selectors.kt`，配 fixture 测试。

**站点改版导致解析失败** → 用已提交的 fixture 复现，检查 `Selectors.kt` 和对应解析器，跑 `./gradlew :shared:jvmTest`。

**给帖子加一个要持久化的字段** → 改 `PostEntity` + 两个 mapper，`NodeSeekDatabase` 的 `version` 加一，
**写一条真迁移**加进 `NODESEEK_MIGRATIONS`，并给它一条 `NodeSeekDatabaseMigrationTest`。schema 会重新
导出到 `shared/schemas/`，**这个 diff 必须一起提交**，否则 CI 会拦。离线正文需要保留，不能靠清库代替迁移。

**读取持久化状态** → 返回 `Flow`，让调用方观察同一份数据。一次性远程文档可以直接返回结果。

**动了依赖** → `./gradlew resolveAndLockAll --write-locks`，把各模块的 `gradle.lockfile` 都提交。

**提交前** → 按 [工程指南](../AGENTS.md#build-test-and-development-commands) 运行检查。
