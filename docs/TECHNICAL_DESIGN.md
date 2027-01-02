# GitHub 星榜 技术方案

> **文档约定**：本文档描述 App 当前版本（`0.13.1`）的真实实现与功能细节，是**随代码维护的技术正文**，不是更新日志。功能或实现变化时，直接修订对应章节的文字与配图，不要以“vX.Y.Z 更新”的形式追加条目。
>
> 文中原理示意图位于 `docs/tech/`，界面截图按当前实现绘制（预置演示数据，非真机截屏）位于 `docs/screenshots/`。

---

## 1. 产品定位与设计边界

**GitHub 星榜**是一个应用商店式的 Android GitHub 客户端：首页以榜单发现热门项目，按分类浏览，进入详情直接阅读 README，并可在应用内浏览 Release 资产、选择文件下载；同时支持项目汉化、项目打星、本地项目关注、项目分享、GitHub 账号登录（设备码授权 / Token）后的仓库管理，以及应用自身的版本更新检查。

### 1.1 三条边界

| 边界 | 含义 |
| --- | --- |
| **非官方** | 与 GitHub, Inc. 无关联，只通过 GitHub 公开 REST API 与公开网页资源读取数据 |
| **无自建后端** | 没有自建服务器、数据库或账号体系；所有选路、翻译、缓存、下载调度都在手机本地完成 |
| **不做系统级代理** | 不内嵌 VPN、不提供全局代理、不修改系统 hosts / DNS、不安装用户证书；加速只作用于本 App 发出的请求 |

### 1.2 设计原则

1. **可用性优先**：API 直连不通时自动切换公共匿名反代，Release 下载失败时自动切换镜像，更新检查主源失败时自动切换备选源；任何加速故障都不应让基础功能完全不可用。
2. **原文先行**：详情页先渲染 README 原文，译文在后台并行生成后整体替换，首屏不被翻译阻塞。
3. **请权限最小化**：Token、翻译 Key 经 Android Keystore 的 AES-256-GCM 加密后存本机 `SharedPreferences`（`SecureStore`）；不采集、不上传任何用户数据。
4. **写操作保守重试**：只读 GET 可在限流 / 5xx 时换线重试；写操作仅在连接尚未建立的阶段换线，避免重复创建或重复提交。
5. **失败可解释**：网络错误文案附带已尝试的线路；界面保留重试入口，不出现无响应白屏。

---

## 2. 总体架构

![总体架构](./tech/architecture.svg)

### 2.1 分层与模块职责

| 层 | 模块 | 职责 |
| --- | --- | --- |
| **表现层** | `MainActivity`、`HomeScreen`、`FollowScreen`、`DetailScreen`、`DownloadsScreen`、`MeScreen`、`SettingsScreen` | 单 Activity + Jetpack Compose（Material 3）；底部 5 个 Tab，详情页以覆盖层形式打开 |
| **状态/业务层** | `SettingsStore`、`FollowStore`、`NetworkConfig`、`GithubApi`、`DownloadStore`、`Translator` / `MarkdownTranslator`、`UpdateManager` | 全部为 Kotlin `object` 单例，用 Compose `mutableStateOf` / `mutableStateListOf` 暴露状态，界面读取即自动订阅 |
| **系统能力层** | OkHttp（含应用内 DNS）、WebView、DownloadManager、SharedPreferences、应用私有目录、公共下载目录 | 只做本 App 内的事，不触碰系统全局网络配置 |
| **外部服务** | GitHub REST API、公共加速镜像 / 匿名 API 反代、翻译引擎（自定义 OpenAI 兼容 / Google / MyMemory）、码云与 GitHub 的 Release 接口 | 只访问公开资源；镜像、反代、翻译站可见请求 URL 与来源 IP |

### 2.2 进程与运行模型

- **单 Activity**：`MainActivity` 在 `onCreate` 中依次安装崩溃记录 `CrashLog.install`、初始化 `SettingsStore`、`DownloadStore`、`FollowStore`、`NetworkConfig`、`Translator`，然后 `setContent { XingbangTheme { XingbangApp() } }`。
- **全局状态**：各 `object` 内部的 `mutableStateOf` 字段在组合范围内被读取时自动触发重组；无 ViewModel、无依赖注入框架。
- **启动并发任务**：`XingbangApp` 内启动时并行执行：
  1. `NetworkConfig.ensureFresh(context)`：测速缓存有效期内直接复用（只校验远端配置版本，版本变化才重测），过期或上次全失败才重新拉取 `network-config.json` 并测速；同时调用 `DownloadStore.failoverFailed(context)` 续上失败任务、`DownloadStore.resumeVerify(context)` 补做未完成的 SHA-256 校验。
  2. `UpdateManager.check(manual = false)`：启动时静默检查新版本，有新版本则通过 `pendingUpdate` 状态弹出提示框。

### 2.3 页面导航

- 底部导航固定 5 项：**榜单 / 关注 / 下载 / 我的 / 设置**。原「分类」Tab 已移除，分类筛选保留在首页顶部标签；「关注」Tab 选中态使用关注蓝 `#2563EB`，与卡片书签呼应。
- `tab`、`selectedRepo`、`homeCategory`、`periodKey` 保存在 `MainActivity` 的可组合状态中；`tab`、`homeCategory`、`periodKey` 使用 `rememberSaveable` 以容忍配置变化与进程重建。
- 点击项目卡片时设置 `selectedRepo`，界面全屏切换为 `DetailScreen`，底部导航隐藏；返回或再次点击调用 `onBack` 清空 `selectedRepo`。
- 非榜单 Tab 按系统返回键先回到榜单（`BackHandler`），详情页返回键先关闭详情。

---

## 3. 功能规格与界面

| 界面 | 截图 |
| --- | --- |
| 榜单首页（周期条右侧为关注入口） | ![榜单首页](./screenshots/01-home.png) |
| 分类浏览 | ![分类浏览](./screenshots/02-categories.png) |
| 项目详情（分享 / 浏览器打开、Star 与关注并排） | ![项目详情](./screenshots/03-detail.png) |
| Release 版本与更新日志（版本手风琴） | ![Release 版本与更新日志](./screenshots/04-release-sheet.png) |
| 版本手风琴 · 文件列表与折叠的旧版本 | ![版本手风琴文件列表](./screenshots/04b-release-files.png) |
| 我的与仓库管理 | ![我的](./screenshots/05-me.png) |
| 设置 · 网络线路 | ![设置网络](./screenshots/06-settings-network.png) |
| 设置 · 关于与更新 | ![设置关于](./screenshots/07-settings-about.png) |
| 关注列表 | ![关注列表](./screenshots/08-follow-list.png) |
| 项目卡片长按关注菜单 | ![长按关注菜单](./screenshots/09-follow-menu.png) |

### 3.1 榜单首页

- **周期切换**：新秀榜 / 日榜 / 周榜 / 月榜 / 总榜五档并排，对应 `Catalog.periods`（`PeriodSelector` 占满标题右侧剩余宽度后 5 项等分，字号 11sp）；顺序即 UI 顺序，**首项也是首次打开的默认档位**。从旧版升级时用 `xingbang_ui` 的一次性标记强制一次默认值，之后仍用 `rememberSaveable` 记住用户选择：

  | key | 标签 | `days`（时间窗口） | `minStars` | `badge`（榜首称号） | `rookie` | `allTime` | `activeDays` |
  | --- | --- | --- | --- | --- | --- | --- | --- |
  | `rookie` | 新秀榜（默认） | 7 | 50 | 新秀之星 | **true** | false | **3** |
  | `daily` | 日榜 | 1 | 1000 | 今日之星 | false | false | 0 |
  | `weekly` | 周榜 | 7 | 1000 | 本周之星 | false | false | 0 |
  | `monthly` | 月榜 | 30 | 1000 | 月度之星 | false | false | 0 |
  | `all` | 总榜 | 0（不参与） | 10000 | 星冠 | false | **true** | 0 |

- **榜单口径**：`PeriodOption.rookie` 决定 `GithubApi.rankQueries(categorySlug, period)` 拼 `created:>=<近 7 天>`（新秀榜，最近一周新建）还是 `pushed:>=<近 N 天>`（日/周/月，窗口内有推送）；`activeDays` 给新秀榜再叠一层 `pushed:>=<近 3 天>`，滤掉建完即停更的空壳项目（实测候选 1756 → 1586，Top5 不变）；`allTime` 为真时不加任何时间窗口（历史总榜，只留 `stars:>=10000`）；`badge` 是榜首卡片的称号备注，按档位据实填写。**日 / 周 / 月三档规则完全一致**：同一 `stars:>=1000` 门槛 + `pushed:>=<近 N 天>`，只有窗口长度不同，不做体量分层之类的人为干预。GitHub Search 只有 `sort=stars`（累计总 Star），**无窗口内 Star 增量排序**，时间窗口仅作筛选，所以按累计总 Star 取头部时三档内容会自然重合（用户实测「周榜和月榜内容一致」）——这是规则下的据实结果，不是数据取错，不需要额外干预；总榜无时间窗口约 5959 条，含已停更的经典项目。查询串不同 → 按页缓存与 ETag / 304 天然分家，切换周期会重置到第 1 页。
- **榜单查询**：`GithubApi.rankReposPage(categorySlug, period, page)` 调用 `/search/repositories`，排序 `sort=stars&order=desc`，`per_page=30&page=<page>`。按“窗口内有推送/新建 + 统一 Star 门槛”或全历史累计 Star 排序，不等同于 Star 净增排行。
- **分类联动**：选中分类后 `categorySlug` 非 `all`，索引 `Catalog.categoryBySlug` 得到 topic 并拼入查询；分类 Topic 返回 `422` 时回退到不带 topic 的全局榜单，避免出现空列表。
- **搜索**：顶部输入框回车触发 `GithubApi.searchReposPage(keyword, page)`，直接把关键词作为 `q` 查询 `/search/repositories`，同样按 Star 降序、每页 30 条；空关键词不发起请求。
- **刷新**：`PullToRefreshBox` 的下拉手势（`isRefreshing = loadingMore`，`onRefresh` 递增 `loadRequest`）与**滚动到底自动追加**共同触发下一批；已经到底时下拉退化为刷新首屏。注意 PTR 手势只在列表位于顶部时生效，列表底部继续下滑靠 `shouldLoadMore` 自动追加，这保证了「30 个之后继续下拉」无需手动点击。标题栏右侧的刷新按钮仍是「刷新首屏」：`GithubApi.clearCache()` + `reloadTick++`，把 `force = true` 传给缓存读取并重置到第 1 页，该按钮在追加请求进行中被禁用，避免两个状态机写回冲突。
- **分页（每批 30 个）**：`GithubApi.RANK_PAGE_SIZE = 30`、`RANK_MAX_PAGE = 34`（Search 的 1000 条上限），`searchPageUrl` 把 `per_page=30&page=N` 拼进 URL，因此 `cachedJson` 的 L1 内存缓存、L2 磁盘缓存与 ETag / 304 自动按页生效。`HomeScreen` 维护 `page`（已加载页数）、`hasMore`、`loadingMore`、`moreError` 与 `loadRequest` 令牌：`derivedStateOf` 监听 `LazyListState`，滚到末尾前 3 项且非加载中时自动递增令牌（**下滑自动加载**），下拉刷新与底部「下滑自动加载 · 点此立即加载下一页 30 个」按钮也会递增，由独立的 `LaunchedEffect(loadRequest)` 请求下一页。布尔值翻转一次才发一次令牌，配合 `loadingMore` 守卫不会连发。追加时按 `repo.id` 去重（防止排序漂移导致 `LazyColumn` key 冲突），`batch.size < 30`、`422` 或到达 `RANK_MAX_PAGE` 时置 `hasMore = false`。加载中提示「下一页 30 个内容正在加载」，失败显示「重试」按钮；切换分类 / 周期 / 搜索词重置到第 1 页并 `scrollToItem(0)`。冷启动快照 `rankReposPageSnapshot` 优先读第 1 页新缓存，并兼容升级前 `per_page=30` 的旧磁盘快照。
- **列表项**：名次徽标（前 3 名高亮）、项目头像、`owner/name`（榜首在名称右侧显示 `badge` 称号备注，如「新秀之星」「星冠」；已关注项目再显示蓝色书签角标）、描述（开启“列表描述翻译”时异步显示中文描述）、语言色点、Star 数与 Fork 数。搜索结果不传 `rank`，因此不显示称号。
- **卡片底色规范（0.13.1 起）**：所有圆角卡片统一走 `TintedCard`——在圆角路径内用一次 `drawRoundRect` 画**不透明**底色，不再用 `Modifier.shadow` 的 elevation 阴影、`blur/RenderEffect` 或 `color.copy(alpha)` 半透明叠层。强调色由 `mixOpaque(surface, primary, r)` 预混实色（浅色 r=10%、深色 r=16%），渐变从左上角强调色过渡到右下角 surface，描边用同色系 `cardAccentLine()`（r×2.8）。0.12 玻璃版的白色矩形块与 0.13 详情 hero 的直角色块同源：离屏合成层（shadow/blur）按**矩形 bounds** 落图，圆角裁剪在部分 GPU 驱动上失效，再叠半透明渐变就出现比卡片小一圈的直角矩形。单层圆角自绘 + 不透明预混从机制上消除了这类伪影，深浅主题色值也稳定。
- **头像加载**：内存 LruCache + 磁盘缓存（`filesDir/avatars`，SHA-1 命名，最多 400 张）+ 失败短缓存（3 分钟）+ 同 URL 并发合并；直连与至多 2 个声明支持图片场景的镜像**并行竞速**（网络并发上限 4，单张上限 5MB，12 秒总超时），先返回有效图片者胜出，其余请求立即取消；镜像失败单独冷却 10 分钟，不影响其下载用途；只接受 JPEG / PNG / GIF / WebP / BMP 文件头，拒绝 HTML 拦截页。
- **长按关注**：`RepoCard` 使用 `combinedClickable`，长按触觉反馈并弹出 `DropdownMenu`，仅一项：未关注显示「关注项目」，已关注显示「取消关注」；操作后 Toast 反馈“已关注 / 已取消关注 {fullName}”。单击仍然进入详情。
- **首页入口**：单行「排行榜」标题 + 五档周期条（新秀榜 / 日榜 / 周榜 / 月榜 / 总榜，占满剩余宽度后等分），下方一行口径说明按档位据实填写（新秀榜「近 7 天新建」、总榜「全历史累计 Star」、其余「{档位名} · 近 N 天有推送」，均附「按总 Star 排序」）；关注列表已移至底部第二个 Tab「关注」。分类标签行在其下。
- **状态文案**：首次加载显示骨架/加载态；空结果提示“没有搜索到相关项目”；出错显示错误信息与“重试”按钮。

### 3.2 分类标签与关注页

**分类筛选**（首页顶部标签）：

- `Catalog.categories` 定义 18 个编辑分类（AI、前端、后端、移动、DevOps、数据、安全、工具、游戏、音视频、硬件、设计、区块链、学习资源、系统编程、嵌入式、机器人、文档），每项包含 `slug`、中文名、GitHub `topic` 与 emoji。
- 首页顶部横向标签行展示「全部 + 18 个分类」，点击即设置 `homeCategory` 并按 topic 重新拉取榜单；独立的分类页 `CategoriesScreen` 已删除，分类只保留这一处入口。

**关注页**（底部第二个 Tab，由 `FollowScreen` 实现）：

- 标题「关注」+ 数量角标，副标题「按最近更新时间排序 · 长按可取消关注 · 支持导入导出」；无关注时副标题为「保存在本机 · 不需要登录 GitHub · 可导入备份」。
- 标题行右侧提供「导入 / 导出」按钮，没有关注时「导出」置灰；空状态页另提供「导入关注备份」按钮。副标题右侧在有关注时显示「刷新」按钮（更新中显示转圈 +「更新中」）。
- **导出**：系统文件选择器创建 JSON 文件（默认名 `GitHub星榜-关注-yyyyMMdd-HHmm.json`），内容包含 `app`、`format`（`xingbang-follows`）、`version`、`exportedAt`、`count` 与 `items`（完整 `Repo` 快照数组），不需要存储权限。
- **导入**：读取所选 JSON，兼容导出文件、裸数组以及 `owner/name` 字符串或 GitHub 项目链接；按 `owner/name` 忽略大小写去重后合并，已存在的跳过，上限仍为 200，超出部分忽略；导入后统一按最近更新时间倒序排列；完成后 Toast 汇报「已导入 N 个，跳过 M 个已存在，忽略 K 条无效记录」等结果。
- **排序规则**：列表按项目最近更新时间倒序，最新发布更新的排在最前；时间取 `pushedAt`，为空时回退 `updatedAt`，无法解析或两者都为空的记录排在最后（保持原相对顺序）。排序在 `FollowStore` 内完成：启动加载旧数据时自动重排、关注 / 导入后重排、刷新成功应用新快照后重排。
- **刷新机制**（`FollowRefresher`）：进入关注页时静默自动刷新一次（10 分钟内只自动刷新一次），点击副标题右侧「刷新」可手动强制刷新。刷新前查询 `/rate_limit` 剩余额度并预留 10 次给其他页面，额度不足时优先刷新本地时间最旧的项目（`GithubApi.refreshRepo` 使用短超时客户端，最多尝试两条线路）；并发 4，遇到 403/429 限流立即停止后续请求，连续 4 个请求失败则判定网络不可用并提前熔断；刷新成功的新快照经 `FollowStore.applyRefreshed` 整体替换后重排并持久化，失败的记录保留旧快照。
- 列表读取 `FollowStore.items`，不显示名次；卡片长按弹出「取消关注」，点击进入详情。
- 卡片右下角显示「最近更新」：时间取 `pushedAt`，为空时回退 `updatedAt`；刚刚 / N 分钟前 / N 小时前 / N 天前，超过 30 天显示 `MM-dd`（跨年 `yyyy-MM-dd`），与列表排序依据保持一致。离线或刷新失败时显示本机快照中保存的时间。
- 关注页卡片不再显示蓝色书签角标（页面本身即关注列表）。
- 空状态：蓝色书签图标 +「还没有关注的项目」+「在榜单页长按项目卡片，或在项目详情页点击「关注」，就会出现在这里。」+「导入关注备份」按钮 +「关注只保存在本机，可导出 JSON 备份换机恢复」。

### 3.3 项目详情

详情页由 `DetailScreen(repo, onBack, onDownload)` 实现，自上而下包含：

1. **顶栏**：返回按钮、`owner/name` 标题（过长时省略）、右上角并排两个图标按钮：“分享项目”（分享图标）与保留的“在浏览器打开”（`ACTION_VIEW` 打开 `repo.htmlUrl`）。
2. **项目简介卡片**（`TintedCard`：自绘不透明圆角渐变 + 1dp 描边，无 elevation 阴影/半透明叠层）：
   - 项目头像（`OwnerAvatar`）、全名、`owner · license`；
   - 项目描述（根据汉化设置自动翻译后展示）；
   - 元信息行 `RepoMetaRow(showForks = false)`：语言色点 + 语言、Star 数（详情卡片不显示 Fork，为右侧两个按钮留出宽度）；
   - 右下角并排 **Star 按钮**（`StarButton`）与**关注按钮**（`FollowButton`），两者状态互相独立，可同时点亮；关注不依赖登录，Star 需要登录。
3. **下载入口**：通栏绿色按钮“下载 Release · 版本与更新日志”，点击后展示版本手风琴弹层（见 3.4）。
4. **README 区域**：`ReadmeWebView` 渲染 README；支持下拉刷新；翻译进行中在顶部显示进度条，完成后译文整体替换原文。

#### 3.3.1 Star 按钮状态机

| 条件 | 按钮外观 | 点击行为 |
| --- | --- | --- |
| 未登录（`SettingsStore.githubToken` 为空） | 置灰（`onSurfaceVariant` 低透明度），显示空心星 + “Star” | Toast “请先登录 GitHub 账号后再打星”，不发请求 |
| 已登录，状态未确认 / 加载中 | 显示小尺寸进度圈，禁用点击 | 无 |
| 已登录，未 Star | `primary` 描边，空心星 + “Star” | 再次确认本地状态后调用 `PUT /user/starred/{owner}/{repo}` |
| 已登录，已 Star | 橙色（`0xFFD97706`）背景浅橙，实心星 + “已 Star” | Toast “已经 Star 过这个项目了”，不发写请求 |
| 请求进行中 | `busy` 禁用点击 | 无 |

- **状态获取**：进入详情页且已登录时，`LaunchedEffect(repo.owner, repo.name, SettingsStore.githubToken)` 调用 `GithubApi.isStarred(owner, name)`（`GET /user/starred/{owner}/{repo}`，`204` 表示已 Star，`404` 表示未 Star）初始化按钮状态，避免重复打星。
- **防重复**：点击时若本地 `starred` 仍为 `null`，会先同步查询一次真实状态，再决定提示“已经 Star 过”或执行打星；成功后本地置为 `true` 并 Toast “已 Star {fullName}”。
- **异常**：失败时 Toast 服务端错误（如权限不足、限流），按钮恢复可点击状态。

#### 3.3.2 关注按钮与本地关注

| 条件 | 按钮外观 | 点击行为 |
| --- | --- | --- |
| 未关注 | 白底、蓝色描边（`FollowBlue = #2563EB` 45% 透明），空心书签 + “关注” | `FollowStore.toggle(repo)` 写入关注快照，Toast “已关注 {fullName}”，按钮变为已关注态 |
| 已关注 | 蓝底白字，实心书签 + “取消关注” | 从关注列表移除，Toast “已取消关注 {fullName}”，按钮恢复未关注态 |
| 已关注数达到 200（`FollowStore.MAX_ITEMS`） | 未关注态 | Toast “关注已达上限（200 个），请先取消部分关注”，不写入 |

- 按钮是否已关注由 `FollowStore.isFollowed(repo)` 推导；`FollowStore.items` 是 `SnapshotStateList`，详情页按钮、列表卡片角标、榜单入口数量徽标、关注列表订阅同一份状态，任一处切换都会即时联动。
- 关注与 Star 完全解耦：Star 调用 GitHub API 且需要 Token；关注 / 取消关注只读写本机存储，不产生任何网络请求。
- 只在关注页刷新快照时（进入页面自动刷新或手动点「刷新」）才发网络请求更新 `Repo` 快照，失败保留本地数据；进入详情页时不会自动刷新关注快照，关注列表离线仍可展示与排序，点进详情后照常请求最新 README、Release。

#### 3.3.3 项目分享

- 点击顶栏“分享项目”调用 `shareRepo(context, repo)`：构造 `Intent(Intent.ACTION_SEND)`，`type = "text/plain"`，`EXTRA_SUBJECT = repo.fullName`，`EXTRA_TEXT` 由 `buildShareText(repo)` 生成，再以 `Intent.createChooser(send, "分享项目")` 调起系统分享面板。
- 分享文本格式（纯文本，不含图片与链接预览）：

  ```text
  项目名称：owner/name
  仓库地址：https://github.com/owner/name
  项目描述：项目原始描述
  ```

  仓库地址取 `repo.htmlUrl`，为空时拼接 `https://github.com/{owner}/{name}`；项目没有描述时省略“项目描述”整行，不留空行。
- 分享内容只携带用户主动点击分享的这段文本，不含 Token、账号信息或其他本地数据；由系统分享面板决定目标应用，App 不接入任何第三方分享 SDK。

#### 3.3.4 README 加载与刷新

- 进入详情即请求 `GithubApi.getReadme(owner, name)`（默认命中 5 分钟内存缓存；下拉刷新或重试 `force = true`）。
- `404` 视为“该仓库没有 README”，页面显示提示但仍可下载 Release。
- 读取失败显示错误文案与“重试”。
- README WebView 细节见第 8 节。

### 3.4 Release 版本、更新日志与下载

- 点击“下载 Release”后调用 `GithubApi.getReleases(owner, name, defaultBranch)`：
  - 请求 `/repos/{owner}/{name}/releases?per_page=10&page=1`，解析版本 tag、标题、发布时间、是否预发布、更新说明（GitHub 的 `body` 字段 → `ReleaseInfo.notes`）、资产列表（名称、大小、下载地址、SHA-256 摘要、下载次数、内容类型）；
  - 每个版本额外附带两个生成的源码包资产：“Source code (zip)”“Source code (tar.gz)”，URL 指向 `https://github.com/{owner}/{name}/archive/refs/tags/{tag}.zip(.tar.gz)`；
  - 若仓库没有任何 Release，则回退为“默认分支源码”一条，提供 `archive/refs/heads/{branch}.zip(.tar.gz)`，保证始终有文件可下载。
- 底部弹层（`ModalBottomSheet`）为**版本手风琴**：按发布时间倒序排列的版本卡片，弹层内用 `LazyColumn` 滚动，高度上限为屏幕高度的 62%（限制在 300–560dp）：
  - 弹层标题“版本与更新日志”，副标题为 `{owner/name} · {N} 个发布版本 · 点软件名展开日志`（默认分支源码兜底时只显示 `owner/name`）；
  - 每个版本是一张卡片：头部第一行是软件名（`repo.name`）+ 版本标签（`tag`，最新版本带“最新”标记、预发布带“预发布”标记），第二行是 `发布日期 · N 项更新`（没有更新说明时显示“未填写更新说明”）；右侧是独立的绿色「下载」按钮与展开箭头；
  - **点软件名 / 卡片头区域**只负责展开或收起该版本：展开后依次显示更新日志框、`下载文件（N 个）`列表（文件名、大小、平台标签、推荐标记、`SHA-256` 或“无摘要”）与可折叠的“源码包（N 个）”；默认展开最新版本，可同时展开多个版本对比；
  - **只有点击右侧独立的「下载」按钮才会下载**：卡片头的「下载」下载该版本的推荐文件（下载次数最多的资产，没有资产时取第一个源码包），展开后每个文件行右侧的「下载」下载对应文件；点文件名、卡片头区域不会触发下载；
  - 点击任一「下载」都会构造 `PendingDownload(owner, repo, tag, fileName, size, url)` 交给 `MainActivity.startDownload()`，并关闭弹层。
- **更新日志解析**（`ReleaseNotesParser`，`ReleaseNotes.kt`）：
  - 数据来自 GitHub Release 的 `body` 字段，列表接口已返回该字段，不额外发请求；
  - 轻量解析为 `NoteSection(heading, lines)`：识别 `#`–`######` 标题、无序 / 有序列表项与普通段落；去掉 HTML 注释、HTML 标签、图片与链接地址（保留链接文字），去掉 `**加粗**`、`__加粗__`、`*斜体*`、行内代码反引号与任务列表复选框，合并多余空白；
  - 日志框默认最多显示前 8 行（`NOTES_PREVIEW_LINES`），超出时显示“展开全部 N 项 / 收起日志”；标题用主题主色，列表项带圆点；
  - 该版本未填写说明时显示“该版本未填写更新说明”；仓库没有 Release、展示默认分支源码包时不显示日志区。
- 弹层内加载失败显示错误与“重试”。

### 3.5 下载管理

`DownloadsScreen` 展示 `DownloadStore.tasks`（新增在前），卡片包含文件名、`owner/repo · tag`、文件大小、当前线路主机名、进度条、已下载 / 总大小、实时速度与操作按钮：

| 状态 | 展示 | 可执行操作 |
| --- | --- | --- |
| `PENDING` / `RUNNING` | 进度条、百分比、速度、线路标识 “下载中…” | 取消（移除系统任务并删除记录） |
| `PAUSED` | 失败/暂停原因 | 重试、取消 |
| `FAILED` | 失败原因（`failureText(reason)`） | 重试；若仍有备用候选线路，Store 自动切到下一条 |
| `SUCCESSFUL` | 完成态、文件大小 | 点击卡片调用 `open()` 打开文件；长按/菜单可移除记录或删除文件 |

- 界面每 600ms 轮询一次 `DownloadStore.queryStatuses()`，通过 `DownloadManager` 游标读取已下载字节、总大小、状态与失败原因。
- 完成状态为 `STATUS_SUCCESSFUL` 后，点击卡片通过 `DownloadManager.getUriForDownloadedFile(id)` + `ACTION_VIEW` 打开；APK 会唤起系统安装器，其他文件按扩展名推断 MIME。
- 空列表时显示引导文案。任务详情与失败切换见第 7 节。

### 3.6 我的（账号与仓库管理）

- **两种登录方式**：主入口「使用 GitHub 账号登录」走 OAuth Device Flow（`GithubLogin.kt`）；「改用 Personal Access Token 登录」展开 `TokenInputCard`（密码样式输入框，占位 `github_pat_… 或 ghp_…`，带“粘贴”按钮）。两者写入前都先调用 `GithubApi.getViewer(tokenOverride)` 验证身份，成功后才写入 `SettingsStore.githubToken`，并记录 `loginMethod`（`oauth` / `token`）、清空 API 内存与磁盘缓存；失败显示中文错误。
- **设备码流程**：`GithubLogin.requestDeviceCode(clientId)` 向 `https://github.com/login/device/code` 申请 `device_code` / `user_code` / `verification_uri` / `expires_in` / `interval`；`DeviceLoginDialog` 显示 8 位授权码（可复制）并调起系统浏览器打开授权页；`awaitAccessToken` 按 interval 轮询 `https://github.com/login/oauth/access_token`，处理 `authorization_pending` / `slow_down` / `expired_token` / `access_denied` 与网络抖动（连续 3 次失败才报错），协程取消即中止轮询。授权端点用独立 OkHttpClient 直连 `github.com`，不经过加速镜像、不携带已保存的令牌。
- **账号设置面板**：标题栏齿轮按钮打开 `AccountSettingsSheet`，集中放置登录方式状态、Token 更换 / 填写、“直连失败时允许经加速线路转发 Token”开关、OAuth Client ID（未配置时自动展开并高亮）、退出登录。设置页不保留任何 Token / 账号相关入口。
- **已登录**：展示头像、昵称 / login、登录方式（GitHub 账号授权登录 / Token 登录）、简介、公开仓库数、关注 / 粉丝数，提供“退出”按钮（清空 Token 并提示“已退出 GitHub 账号”）。
- **我的仓库**：分页加载 `getMyRepos(page, 30)`（`/user/repos?affiliation=owner&visibility=all&sort=updated&direction=desc`），支持加载更多：
  - 每个仓库卡片显示头像、全名、描述、语言、Star、私有/归档标记；点击进入详情；
  - **Star**：对自己的仓库可直接打星 / 取消；
  - **编辑**：`EditRepoDialog` 修改仓库名、描述、主页、私有状态、归档状态，保存后调用 `PATCH /repos/{owner}/{name}`；
  - **删除**：`DeleteRepoDialog` 要求准确输入仓库名才允许确认，调用 `DELETE /repos/{owner}/{name}`；
  - **新建仓库**：`CreateRepoDialog` 输入名称（仅允许字母、数字、`-`、`_`、`.`）、描述，可选“私有”“初始化 README”，调用 `POST /user/repos`；
  - **发布 Release**：`ReleaseDialog` 输入标签名（必填，占位 `v1.0.0`）、标题（可选，默认同标签）、更新说明（Markdown）、以及“预发布版本（Pre-release）”开关，调用 `POST /repos/{owner}/{name}/releases`。
- 所有写操作成功后清空 `GithubApi` 的内存缓存，并刷新当前列表；失败以 Toast 或对话框内错误提示展示 `check()` 映射后的中文错误。

### 3.7 设置

设置页按五个分区纵向排列，顶部有一行锚点标签（接口线路 / 下载线路 / 项目汉化 / 存储与下载 / 关于），点击平滑滚动到对应分区，滚动时根据位置高亮当前分区；锚点下方是「运行状态」总览卡，汇总接口线路、下载镜像可用数量与上次测速时间，并带「重新测速」入口。输入框均为 450ms 防抖保存（离开页面时也会落盘），自定义 API 地址与下载加速地址在保存前校验是否为合法 `https://` 地址，非法时标红且不保存。每个分区标题由 28dp 图标块、15.5sp / 800 字重 / 字距 0.7 的主标题与 10.5sp 副标题组成；卡片内用左侧绿色竖条子标题再分层；大段说明折叠为一行「说明」行，点击展开 / 收起。

1. **接口线路**（副标题「GitHub API · 当前路由（账号与令牌在「我的」）」）
   - “当前线路”三条：API 直连（系统 DNS）、API 优选 IP 直连、匿名 API 反代，显示延迟或“不可用”。
   - “自定义 API 地址”：留空使用 `https://api.github.com`，可填兼容 GitHub REST 的反代地址；修改即时生效并按新地址重建候选线路。
   - 本分区不再包含 Token / 账号相关选项：登录、Token 填写、令牌转发开关、OAuth Client ID 全部在「我的 → 账号设置」。
   - 说明折叠：匿名限额与登录入口、应用内 DNS 与 Token 反代规则，并指向「我的」账号设置。
2. **下载线路**（副标题「下载镜像 · 测速 · 自定义代理」）
   - “自动选择加速线路”开关（`mirrorsEnabled`）；下方状态行显示「N/M 条可用 · MM-dd HH:mm 更新 · 来源 xxx」与“立即更新”按钮（手动触发 `NetworkConfig.refresh(context, manual = true)`，与进行中的刷新自动合并）。
   - “头像经加速线路加载”开关（`avatarAccel`，默认开启）：头像直连与支持图片的镜像并行竞速。
   - “下载镜像”列表：小标题右侧有折叠按钮，**默认折叠**（折叠态显示「N/M 条可用 · 点右侧展开」），展开后按实测速度排序，展示 host、延迟、吞吐（Mbps）、支持场景（下载 / 下载 · 头像）与冷却状态；每行右侧「固定 / 使用中」可手动固定镜像。
   - “下载加速代理地址（可选）”输入框：支持前缀、`#noproto`、`#release`、`#param` 与 `{url}` / `{url_raw}` 模板；只作用于 Release 文件下载；保存前经严格校验（https、≤200 字符、无账号密码、非 GitHub 自身域名、最多一个占位符且不改变目标域名），并附带“测试加速地址”按钮调用 `AccelTester.test(accel)`（同时校验返回文件头为 ZIP）。
   - 说明折叠：启动拉取 `network-config.json`、场景化选源、测速缓存、冷却与自定义代理规则。
3. **项目汉化**（副标题「README 与项目描述自动译为中文」）
   - “自动翻译非中文项目”总开关（`translateEnabled`）；“列表描述也翻译”（`translateListDesc`）；
   - 引擎 chips：自动（推荐）/ Google 免费 / 自定义 API；**只有选中「自定义 API」才显示**翻译接口地址、API Key、模型名称三个输入框（自动模式仍会读取已保存的值作为优先线路）；“测试翻译”按钮；缓存条数与“清空缓存”。
4. **存储与下载**（副标题「仅 Wi-Fi 下载 · 保存位置」）
   - “仅 Wi-Fi 下载”开关（`wifiOnly`）：开启后 `DownloadManager.Request.setAllowedOverMetered(false)`；
   - “保存位置”：`Download/星榜`。
5. **关于**（副标题「版本 · 更新源与免责声明」）
   - 版本行显示 `版本名 · GitHub 星榜`（如 `0.13.1 · GitHub 星榜`）；
   - “检查更新”行：展示 `UpdateManager.lastCheckMessage`（失败为红色），检查中显示进度圈；点击执行 `UpdateManager.check(manual = true)`；
   - “更新源” chips：**码云（推荐，默认）** / GitHub，切换后写入 `SettingsStore.updateSource` 并清空旧检查结果；选 GitHub 时并行竞速官方接口与可信 API 反代，主源不可用时自动回退并注明原因；
   - 说明折叠：更新包下载方式与免责声明。

### 3.8 版本更新

- 每次启动自动检查一次，发现新版本弹出 `AlertDialog`（标题“发现新版本 {tag}”，显示当前版本、来源、更新说明，“稍后”/“立即更新”）。
- 手动检查在“设置 → 关于 → 检查更新”，结果同时写入设置页文案。
- “立即更新”把 APK 交给内置下载器（`PendingDownload`），并自动切到“下载”页；码云附件 `directOnly = true` 不拼公共镜像。
- 完整机制见第 9 节。

---

## 4. 工程结构

```
app/src/main/
├── AndroidManifest.xml
├── assets/
│   ├── marked.min.js          # Markdown 解析（marked 4.3.0）
│   └── purify.min.js          # HTML 净化（DOMPurify）
├── java/com/xingbang/app/
│   ├── MainActivity.kt        # 单 Activity、导航框架、下载权限、更新弹窗
│   ├── HomeScreen.kt          # 榜单、周期切换、顶部分类标签、搜索
│   ├── FollowScreen.kt        # 底部关注 Tab：按最近更新时间排序的关注列表、自动/手动刷新、空状态、导入导出
│   ├── FollowRefresher.kt     # 关注列表联网刷新（额度检查、并发 4、短超时、限流/失败熔断）
│   ├── DetailScreen.kt        # 详情、分享按钮、Star 与关注按钮、版本手风琴下载弹层、README/翻译状态
│   ├── ReleaseNotes.kt        # Release 更新说明（body）的轻量 Markdown 解析
│   ├── DownloadsScreen.kt     # 下载任务列表与操作
│   ├── MeScreen.kt            # 登录、我的仓库、新建/编辑/删除仓库、发布 Release
│   ├── SettingsScreen.kt      # 五分区设置（锚点跳转、分组标题、折叠说明）
│   ├── Components.kt          # 通用组件：RepoCard（长按菜单/关注角标/更新时间）、OwnerAvatar、RepoMetaRow、MessageState、翻译辅助
│   ├── Avatars.kt             # 头像加载（内存 / 磁盘缓存、直连与图片镜像竞速、失败冷却）
│   ├── Theme.kt               # 浅色/深色 Material 3 配色
│   ├── Models.kt              # 数据模型与 Catalog（周期、分类）
│   ├── SettingsStore.kt       # 设置持久化
│   ├── FollowStore.kt         # 本地关注列表（JSON 快照、切换、上限 200、导入导出）
│   ├── GithubApi.kt           # GitHub REST 封装、多线路执行、缓存、连接池卫生
│   ├── NetworkConfig.kt       # 远程配置、镜像/反代/IP 测速与排序、API IP 失败标记
│   ├── DownloadStore.kt       # 下载队列、候选线路、失败切换、打开
│   ├── CrashLog.kt            # 未捕获异常记录（Android/data/.../files/crash）
│   ├── Translate.kt           # 语言检测、结构化翻译、引擎链、译文缓存
│   ├── MarkdownView.kt        # WebView 渲染 README
│   └── UpdateManager.kt       # 版本检查、双源回退、弹窗状态
└── res/
    ├── drawable/ic_brand.xml  # 品牌图标
    ├── mipmap-*/ic_launcher*  # 启动图标
    └── xml/network_security_config.xml
```

> 说明：版本手风琴下载弹层的 UI 与详情页写在同一个 `DetailScreen.kt` 中；更新说明解析独立在 `ReleaseNotes.kt`。

---

## 5. 状态管理与本地存储

### 5.1 设置（`xingbang_settings` SharedPreferences）

| 键 | 字段 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `api_base` | `apiBase` | `https://api.github.com` | 自定义 API 地址 |
| `github_token` | `githubToken` | `""` | GitHub 访问令牌（手动 PAT 或 OAuth 授权颁发的 token） |
| `github_client_id` | `githubClientId` | `""` | 设备码流程使用的 OAuth App Client ID（非密钥，可界面填写） |
| `login_method` | `loginMethod` | `"token"` | 当前登录方式：`oauth` / `token`，仅用于界面展示 |
| `download_accel` | `downloadAccel` | `""` | 自定义下载加速地址 / 模板 |
| `wifi_only` | `wifiOnly` | `false` | 仅 Wi-Fi 下载 |
| `mirrors_enabled` | `mirrorsEnabled` | `true` | 是否使用公共下载镜像 |
| `translate_enabled` | `translateEnabled` | `true` | README 自动汉化 |
| `translate_list_desc` | `translateListDesc` | `true` | 列表描述翻译 |
| `translate_engine` | `translateEngine` | `"auto"` | `auto` / `google` / `custom` |
| `translate_api_base` | `translateApiBase` | `https://api.siliconflow.cn/v1` | OpenAI 兼容接口地址 |
| `translate_api_key` | `translateApiKey` | `""` | 翻译接口 Key |
| `translate_model` | `translateModel` | `Qwen/Qwen2.5-7B-Instruct` | 翻译模型名 |
| `token_via_mirror` | `tokenViaMirror` | `false` | 直连失败时是否允许 Token 经加速线路转发 |
| `update_source` | `updateSource` | `"gitee"` | 更新源，仅接受 `gitee` / `github` |
| `pinned_mirror` | `pinnedMirror` | `""` | 手动固定的下载镜像前缀；为空时自动选最快 |
| `avatar_accel` | `avatarAccel` | `true` | 头像经声明支持图片的镜像并行竞速加载（不携带 Token） |

所有字段通过对应 `updateXxx()` 方法同步更新内存状态并 `apply()` 落盘；对 `update_source`、`updateSource` 做白名单校验，非法值回退到 `gitee`。其中 `github_token` 与 `translate_api_key` 落盘前由 `SecureStore`（`SecureStore.kt`）用 Android Keystore 的 AES-256-GCM 密钥加密，格式 `enc:v1:<base64(iv)>:<base64(ciphertext+tag)>`，读取时自动解密；旧版本留下的明文在首次读取时加密回写迁移。Keystore 不可用时降级为明文保存，解密失败返回空串让用户重填，保证任何设备上登录态可用。

### 5.2 其它本地数据

| 存储 | 位置 / 键 | 内容 |
| --- | --- | --- |
| 下载任务 | `xingbang_downloads` / `tasks` | 任务 JSON 数组（`id`、`owner`、`repo`、`tag`、`fileName`、`size`、`url`、`sha256`、`relativePath`、`createdAt`、`candidates`、`attempt`） |
| 项目关注 | `xingbang_follows` / `items` | `Repo` 快照 JSON 数组（按最近更新时间倒序，最多 200 条；字段同 `Repo`，缺失字段回退默认值，无法解析的记录忽略） |
| 网络测速结果 | `NetworkConfig` 内部 SharedPreferences（含 `mirror_meta`、`probe` 与 `remote_catalog`） | 镜像列表与排序、镜像吞吐 `spd`、镜像失败计数与冷却时间、镜像能力元数据（场景 scenes 与跳过主机 skipHosts）、API 反代列表与排序、候选 IP 与排序、API 延迟、更新时间、来源、配置版本、网络标识（切换 Wi-Fi / 移动网络后缓存失效）；远程镜像目录 `remote_catalog`（用于检测固定镜像被远程移除）；API IP 请求期失败标记只存内存 30 秒，不持久化 |
| 翻译缓存 | 内存 `LinkedHashMap`（LRU 1200 条）+ `filesDir/translate_cache/`（SHA-1 文件名，最多 900 个） | 文本 → 译文 |
| API 响应缓存 | 进程内存 + `filesDir/api_cache/` | 榜单、搜索、README 等；内存 TTL 5 分钟，磁盘 7 天 / 120 条 / 12MB，条件请求 304 复用正文 |
| 下载文件 | `Download/星榜/<owner>/<repo>/<tag>/<fileName>` | 公共下载目录 |

---

## 6. 网络与加速

> 加速方案的开源借鉴（FastGithub / github-chinese / gh-proxy 等）、镜像能力实测记录与后续升级参考，见 [ACCELERATION.md](./ACCELERATION.md)。

![网络请求与加速选路原理](./tech/network-routing.svg)

### 6.1 API 请求选路

`GithubApi` 把所有 GitHub REST 请求统一规范化为 `https://api.github.com/...`，在真正发出前由 `routesFor(canonical, hasToken, write)` 生成候选线路：

1. **自定义 API 地址**：`SettingsStore.normalizedApiBase` 非空且以 `https://` 开头时，将 canonical URL 的 scheme/host/port/path 替换为该地址，可信且可携带 Token。
2. **直连 `api.github.com`**：使用应用内 DNS（优先返回启动测速通过的候选 IP），可携带 Token。
3. **匿名公共 API 反代**（仅当 `!write` 且接口不属于用户/私有类 API 时）：把 `https://api.github.com` 前缀替换为反代前缀，**不携带 Token**。
4. **Token 公共反代**（仅当已填写 Token 且 `tokenViaMirror == true` 时）：同上但允许携带 Token，且**仅限编译期白名单 `TRUSTED_TOKEN_MIRROR_HOSTS`（`gh-proxy.org` / `gh-proxy.com`）**；远程配置新增的镜像只能匿名使用。开启后账号接口与写操作也可使用该白名单线路。

随后按以下规则排序：

- 若启动探测（或上次缓存）表明直连可用，顺序为 `直连 → 匿名反代`；若直连不可用，则 `匿名反代 → 直连`，避免每次先在不通的直连上等超时。**直连可用**的判定为：系统 DNS 探测 `apiLatencyMs >= 0`，或至少有一个测速通过的 `api.github.com` 候选 IP（实际请求会经应用内 DNS 落到该 IP）。直连 TLS 握手失败调用 `markDirectBlocked()` 时，同时清除 `apiLatencyMs` 与候选 IP 的可用标记，立刻把直连沉底。
- 再叠加运行期健康记忆 `routeHealth`（按线路键 `p:/d:` + base + `+t/-a` 记录）：本次运行成功过的线路优先，未知保持原序，失败过的沉底；同组内自定义 API 优先。
- 去重后按序尝试。

**只读请求 `execute()`**：

- 逐条线路执行，捕获 `IOException`（连接失败）后记录健康并尝试下一条；
- 响应码为 `403`、`429` 或 `>= 500` 且仍有下一条线路时（`shouldFailover`），记录失败并换线；其他状态码（含 200、404、422 等）直接返回给调用方处理；
- 成功即记录健康并返回响应；
- 全部失败时抛出 `ApiException(0, "网络连接失败：{原因}（已自动尝试 N 条线路：…）")`。

**写请求 `executeJson()`（POST / PATCH / PUT / DELETE）**：

- 生成线路时 `write = true`，因此不会加入匿名反代；默认只有直连、自定义 API、以及（开启 Token 转发时的）Token 反代；
- 只在**连接尚未建立**的异常（`ConnectException`、`UnknownHostException`、`NoRouteToHostException`、`SSLException`、连接阶段超时）时换下一条线路；收到任何 HTTP 响应即返回并由 `check()` 判定，避免请求已到达服务端后重试造成重复创建；
- 不把 `tokenViaMirror` 作为必须条件：关闭该开关后写请求只走直连 / 自定义 API，隐私优先。

**公开只读与私有接口的区分**：`/user`、`/notifications`、`/applications`、`/app/`、`/installation`、`/gists` 前缀统一视为私有接口，即使 GET 也不走匿名反代。

**响应缓存**：两级结构。L1 为 `ConcurrentHashMap` 内存缓存（TTL 5 分钟）；L2 为 `ApiDiskCache` 磁盘缓存（`filesDir/api_cache`，最多 120 条 / 12MB / 单条 2MB / 7 天过期），缓存键包含 Token 哈希与自定义 API 地址，切换账号或改地址后自然失效。`cached(scope, force, disk, parse, block)` 对榜单、搜索、README、Release 列表与仓库详情发送 `If-None-Match` / `If-Modified-Since` 条件请求：304 时解析磁盘正文并刷新时间戳，200 时写入正文与 ETag / Last-Modified；断网、限流或 5xx 且磁盘数据未过期时回退旧数据。首页与详情页先读磁盘快照展示（stale-while-revalidate），后台再条件更新。下拉刷新传 `force = true` 强制重取；写操作成功、登录 / 退出 / 切换 Token / 修改 API 地址、切换 Token 转发开关时调用 `GithubApi.clearCache()` 同时清空内存与磁盘。

### 6.2 应用内 DNS 与优选 IP

- 为 OkHttp 配置自定义 `Dns`：仅当查询主机为 `api.github.com` 时，优先返回 `NetworkConfig.apiIpCandidates()` 中的 IP（测速通过的优先，其后是全部候选）；`InetAddress.getByName(ip)` 仅解析字面 IP，不发起 DNS 请求；候选为空或均不可用时回退 `Dns.SYSTEM`。
- **单 IP 失败快速切换**：直连请求失败时，把当前选中的 IP 记为失败（`apiIpFailUntil`，30 秒内排到候选末尾），并只对 API IP 候选做定向重测（`API_IP_RETRY_MIN_INTERVAL_MS = 8s` 节流，不重测镜像和反代）；重测成功后更新 `apiIpRanked`、清除成功 IP 的失败标记并清空 `routeHealth`，下一个请求直接尝试新的首选 IP；直连成功请求会清掉该 IP 的失败标记。
- **连接池卫生**：`GithubApi` 的 OkHttp 连接池空闲 30 秒回收（`ConnectionPool(5, 30s)`）、25 秒 HTTP/2 心跳（`pingInterval`）；网络切换或测速刷新后调用 `evictConnections()` 主动丢弃旧连接，避免复用半开连接。
- TLS 握手与证书校验仍按 `api.github.com`（SNI 与主机名校验不变），不安装任何证书。
- 该机制只影响本 App 的 OkHttp 连接，不修改系统 DNS 或 hosts。

### 6.3 远程配置与启动探测

`NetworkConfig` 负责“配置 + 测速 + 排序”，在 `MainActivity` 启动时通过 `ensureFresh(context)` 自动执行，也可在设置页手动“立即更新”。

1. **拉取远程配置**：并发请求以下三处，取最先成功且合法的一份：
   - `https://gitee.com/mstf/github-app-store/raw/main/network-config.json`
   - `https://raw.githubusercontent.com/mosekeji/github-app-store/main/network-config.json`
   - `https://cdn.jsdelivr.net/gh/mosekeji/github-app-store@main/network-config.json`

   配置格式（仓库根目录 `network-config.json`，version 5）：

   ```json
   {
     "version": 5,
     "probe": { "url": "https://github.com/.../releases/download/v0.12.3/xingbang-v0.12.3.apk" },
     "mirrors": [
       { "base": "https://gh-proxy.org/", "scenes": ["download", "image"] },
       { "base": "https://github.chenc.dev/", "type": "noproto", "scenes": ["download"] }
     ],
     "api_mirrors": ["https://gh-proxy.org/", "..."],
     "api_ips": ["20.205.243.168", "..."],
     "note": "说明文字"
   }
   ```

   校验规则：响应体不超过 64KB（配置请求单独使用 3s / 4s / 5s 短超时）；`mirrors` 每项支持字符串前缀或对象 `{"base","type":"release|param|noproto","scenes":[...],"skipHosts":[...]}`（旧版本忽略对象新增字段）；所有下载镜像必须通过 `DownloadStore.accelUrlError` 严格校验（https、≤200 字符、无空白与账号密码、非 github.com / githubusercontent.com 自身域名、最多一个占位符且套用示例链接后域名不变）；`scenes` 只接受 `download` / `image`，缺省仅 `download`；`skipHosts` 为不转发的目标主机列表（选源时跳过）；`api_mirrors` 规范化后必须是纯 https 前缀（自动补末尾 `/`，不含查询串 / 模板 / 自身域名）；`api_ips` 必须匹配 IPv4 字面量；最多合并 16 个下载镜像、6 个 API 反代、16 个候选 IP。等价镜像（末尾斜杠、后缀、占位符套用后相同）只保留一条；`probe` 只接受 `github.com` 域下 `.apk` / `.zip` 的 https 样本地址，未配置或失效时使用内置兜底样本列表，某轮全部失败时自动轮换下一个样本重测（`probeCandidatesInternal`）。任一字段缺失时回退到上次成功结果，再回退到内置默认列表（8 个下载镜像）。

2. **缓存与重测策略**：
   - 测速结果 TTL：完整成功 6 小时，降级（部分失败）15 分钟；`ensureFresh` 发现缓存新鲜时只在后台拉取远端配置比对 `version`，版本未变直接复用缓存，不再测速；
   - 网络标识变化（Wi-Fi ↔ 移动网络）使缓存立即失效并丢弃 OkHttp 旧连接；`markDirectBlocked()`（直连 TLS 失败）会通过 60 秒节流的 `requestAutoRefresh()` 触发后台重测；
   - 全部失败时保留上一次可用结果，不把线路清空；
   - **并发刷新合并**：`refresh()` 进行中再次调用（自动刷新 + 用户点「立即更新」）会等待并共享同一次刷新的结果，不会直接返回 `false`；`updating` 状态统一驱动界面进度。

3. **四路并发测速**（全部在 IO 线程，短超时）：
   - **下载镜像延迟**：带 `Range: bytes=0-2047` 请求同一仓库的原始文件经镜像拼接后的地址，返回 2xx、读到至少 2 字节且**文件头为 ZIP（`PK`）**才可用（测速样本是 APK，返回 200 拦截页 / 错误页的镜像会被判不可用，不再排到最前），记录耗时；
   - **下载镜像吞吐**：对延迟前 4 名（`SPEED_CANDIDATES = 4`）用 `Range: bytes=0-262143` 实测最多 256KB，依次读取数据块，达到 256KB，或已读 ≥64KB 且耗时 ≥250ms，或达到 2s 即停止；文件头不是 ZIP 或读到的字节数 <16KB 时吞吐记 -1。计费网络（`isActiveNetworkMetered`）或省流量模式（`DataSaverMode`）下跳过吞吐，只测延迟；
   - **API 反代**：`GET {prefix}https://api.github.com/rate_limit`（8KB 超时保护），要求 200、响应体含 `"rate"` 且长度合理，剔除“能连但指向错误站点”的线路；
   - **候选 IP**：为每个 IP 建立专用短超时 `OkHttpClient`，指定 `InetAddress` 直连但主机名仍为 `api.github.com`，请求 `/meta`，要求 200 且包含 GitHub meta 特征字段，避免把“能握手但返回错误内容”的假边缘 IP 选入；
   - **API 直连**：按当前自定义地址 / 规范化地址请求 `/rate_limit`（如填写了 Token 则携带），记录延迟到 `apiLatencyMs`（失败为 `-1`）。

4. **结果保存与排序**：
   - `downloadMirrors()`：只保留 `scenes` 声明支持 `download` 的镜像；手动固定镜像优先 → 有实测吞吐的按 Mbps 降序 → 延迟升序 → 冷却中 → 失败 → 未测速；
   - `imageMirrors()`：只保留 `scenes` 声明支持 `image` 且未把目标主机列入 `skipHosts` 的镜像，可用镜像按测速排序；头像加载单独记录镜像失败冷却（10 分钟），与下载冷却互不影响；
   - 镜像健康：`reportMirrorFailure(url)` 累计连续失败次数，连续 2 次进入 30 分钟冷却；`reportMirrorSuccess(url)` 成功后清零失败计数并解除冷却；冷却中的镜像排到末尾但仍会重试；
   - `apiMirrorOrder()`：可用反代按延迟升序，其后是其余反代；`apiIpOrder() / apiIpCandidates()`：可用 IP 在前，其余候选在后，请求期失败的 IP 30 秒内排到最后；
   - 每次成功后持久化到 SharedPreferences，下次启动先加载缓存，再按 TTL 决定是否刷新；
   - 若全部下载镜像不可用则给出 warning；若 API 直连与所有反代均不可用则提示检查网络。

客户端超时：远程配置请求 connect 3s / read 4s / call 5s；探测客户端 connect 4s / read 5s / call 7s；单个探测失败不会阻塞整体刷新。`doRefresh` 的四路探测各自 `runCatching` 兜底，任何一路意外异常不会让「立即更新」整体失败；`refresh()` 会把具体异常原因带到 `lastError`，便于定位。

**URL 流量分类**：`TrafficClassifier`（`TrafficKind.kt`）把 URL 归为 `RELEASE_ASSET` / `RAW_FILE` / `API` / `USER_ATTACHMENT` / `WEB` / `OTHER`，供下载候选（`DownloadStore.candidateUrls`）、头像（`AvatarLoader.buildCandidates`）、README 图片（`ReadmeImageLoader.matches`）与 API 令牌校验复用；只对 https 的 GitHub 主机做镜像重写，非 GitHub 地址一律直连。规则与既有判断等价，仅做归类与白名单校验，不改变选路顺序。

**延迟复测**：首轮 2KB 探测保持全并发；对首轮成功且延迟 ≥ 350ms 的前 8 个节点并发 4 复测一次（单次超时 3.5s，仍校验 ZIP 头），取两次较小值以抑制 TLS 握手 / 建连抖动；失败节点不重试。

**镜像目录变更通知**：持久化上一轮成功拉取的远程镜像目录 `remote_catalog`；刷新后若用户固定的镜像原本在远程目录、现在不在其中，则自动恢复自动选择并在设置页提示一次（`mirrorNotice`，可关闭）；远程配置拉取失败（`remote == null`）时不做判断，避免把临时失败误报为镜像被移除。

### 6.4 Token 处理与安全

- Token 经 Android Keystore 的 AES-256-GCM 加密后保存在本机 `SharedPreferences`（`SecureStore`，格式 `enc:v1:<iv>:<ciphertext>`，旧版明文首次读取时迁移）；不写入日志、不上传到除 GitHub 之外的任何服务（除用户主动开启的 Token 转发线路）。
- 带 Token 的公开只读请求（如首页、搜索、README）：仍可作为匿名请求走公共反代（反代线路 `sendToken = false`），避免直连失败时整个应用不可用。
- 带 Token 的账号 / 私有请求：默认只走直连与自定义 API；`tokenViaMirror` 默认关闭；手动开启后若直连不通会改走公共反代，**但仅限编译期 host 白名单**（`gh-proxy.org` / `gh-proxy.com`），远程热更新新增的镜像不会收到令牌，「我的 → 账号设置」明确告知“令牌可能被线路方看到”。关闭时不生成 Token 反代线路。
- 匿名只读反代不会携带 Authorization 头；代码中通过 `Route.sendToken` 在构造请求时决定是否附加 Token，匿名线路强制使用空 Token。
- **附加 Authorization 前复核目标**：`GithubApi` 在写入 `Authorization` 前用 `TrafficClassifier.allowsAuthorization` 核对**原始目标地址**（而不是镜像重写后的地址），仅允许 `api.github.com` 或用户自定义 API 主机；与编译期镜像白名单叠加形成第二道防线。
- **设备码授权链路**：`GithubLogin` 只与 `github.com/login/device/code`、`github.com/login/oauth/access_token` 通信，参数仅 `client_id` / `device_code` / `grant_type`，不带本机已保存的 Token、不走 `NetworkConfig` 选出的任何镜像或自定义 API；scope 为 `repo read:user delete_repo`。Client ID 来自 `BuildConfig.GITHUB_CLIENT_ID`（构建期由 `XINGBANG_GITHUB_CLIENT_ID` 注入）或用户在「我的 → 账号设置」填写的值，二者皆空时登录入口会引导去配置；对应 OAuth App 必须在 GitHub 设置中启用「Device Flow」，否则 `unsupported_grant_type` / `incorrect_client_credentials` 会转为中文提示。拿到的 `access_token` 与手动 PAT 走同一套加密存储与选路 / 白名单逻辑。
- 代码中不硬编码任何令牌或密钥（发布、测试所用凭据均来自本地临时文件，不进入仓库）。

### 6.5 错误映射

`check(response)` 把 HTTP 错误转换为中文 `ApiException`：

| 状态码 | 文案 |
| --- | --- |
| 401 | GitHub 令牌无效或已过期（401），请在「我的 → 账号设置」中更新 Token 或重新授权。 |
| 403 / 429（限流 / abuse） | GitHub 接口已限流：可在「我的」登录账号或填写 Token 提高额度，或稍后再试。 |
| 403（权限不足） | 令牌权限不足（403）：{服务端信息或提示开启仓库读写权限} |
| 403（其它） | GitHub 拒绝了请求（403）：{服务端信息或“请稍后重试”} |
| 404 | 仓库或资源不存在，或当前令牌无权访问（404） |
| 422 | 请求无法处理（422）：{服务端信息} |
| ≥ 500 | GitHub 服务暂时异常（{code}），请稍后重试 |
| 其它 | 请求失败（{code}）：{服务端信息} |

服务端 `message` 与 `errors[]` 会合并展示，例如“Validation Failed（…）”。

---

## 7. 下载系统

![下载任务生命周期与失败切换](./tech/download-flow.svg)

### 7.1 数据模型

- `PendingDownload(owner, repo, tag, fileName, size, url, sha256, directOnly)`：一次下载请求的输入；`sha256` 为 Release 资产 `digest` 去掉 `sha256:` 前缀后的 64 位小写十六进制（没有摘要时为 null）；`directOnly = true` 时只使用原始 URL（用于码云 Release 附件，避免被公共镜像错误处理）。
- `DownloadTask(id, owner, repo, tag, fileName, size, url, sha256, relPath, createdAt, candidates, attempt, verify)`：已入队任务，`id` 为系统 DownloadManager 返回的任务 ID，`attempt` 为当前使用的候选线路下标，`verify` 为校验状态（null / ok / fail / skip）。
- `DownloadStatus(state, downloaded, total, reason)`：从 DownloadManager 查询到的瞬时状态。

### 7.2 候选下载地址

`candidateUrls(original)` 生成顺序：

1. 若填写了自定义下载加速地址 `download_accel` 且通过严格校验，以其生成第一条（`buildAccelUrl`：包含 `{url_raw}` 时原样替换；包含 `{url}` 时对原 URL 做 UTF-8 URL 编码后替换；否则视为前缀，去掉末尾 `/` 后拼接原 URL）；
2. 若 `mirrorsEnabled` 为真，按 `NetworkConfig.downloadMirrors()` 的测速顺序追加每个声明支持 `download` 场景的镜像生成的地址；
3. 最后追加原始 GitHub URL 作为**永远保底**的直连线路。

去重后最多保留 `MAX_CANDIDATES - 1` 条镜像/加速候选并**始终保留原始直连 URL 作为最后一条**，避免直连保底被截断。`directOnly` 任务只取 `listOf(url)`。

### 7.3 入队与系统下载

`DownloadStore.enqueue()` → `start(context, pending, candidates, attempt=0, insertAt=0)`：

- 取 `candidates[attempt]` 解析为 URI，解析失败返回 `null`（界面提示“无法开始下载：请检查下载加速地址或存储空间”）；
- 通过 `DownloadManager.Request` 设置标题（文件名）、描述（`owner/repo · tag`）、通知栏可见、允许移动网络（遵循 `wifiOnly`）、禁止漫游、按文件名推断 MIME、保存路径；
- 保存路径子目录为 `星榜/<owner>/<repo>/<tag>/<fileName>`，各段经 `sanitizeSegment` 替换 `\ / : * ? " < > |`、去掉 `..`、空值回退 `file`，防止路径穿越；
- 调用 `dm.enqueue(request)` 获得系统任务 ID，构造 `DownloadTask` 插入队列并 `persist()`；异常或无存储空间时返回 `null`。

### 7.4 生命周期、失败切换与重试

- **进度查询**：`queryStatuses(context, ids)` 一次查询多个 ID，读取 `COLUMN_STATUS`、`COLUMN_BYTES_DOWNLOADED_SO_FAR`、`COLUMN_TOTAL_SIZE_BYTES`、`COLUMN_REASON`。界面每 600ms 轮询并计算速度（相邻两次字节差 / 时间差）。
- **自动切换线路**：界面发现某个任务 `STATUS_FAILED` 且 Store 判定还有下一条候选时，调用 `DownloadStore.failover(context, task)`：
  - `next = task.attempt + 1`，若已超出候选范围则停止自动切换；
  - 移除旧的系统下载任务（`DownloadManager.remove`），用 `candidates[next]` 重新入队，新任务插在原位置，`attempt = next`；
  - 换线路后**从头下载**（不使用 Range 续传），卡片上的线路标识更新；
  - 返回 `true` 表示已重新入队。
- **手动重试** `retry(context, task)`：用 `candidateUrls(task.url)` 重新生成候选（以当前设置中的首选线路为准），从第 0 条重新入队，替换旧任务记录。
- **镜像健康反馈**：自动切换线路时调用 `NetworkConfig.reportMirrorFailure(task.url)`；下载成功时调用 `reportMirrorSuccess(url)` 清零失败计数。候选耗尽时触发网络配置异步重测。
- **列表与线程稳定性**：`load()` 跳过重复的任务 id；列表使用 `download-{id}-{index}` 复合 key，避免旧记录或重复 id 触发 Compose key 冲突崩溃；轮询循环整体捕获异常（取消异常继续抛出）并 1.5 秒后重试；`failoverFailed` 与 `resumeVerify` 回到主线程执行，`persist()` 加锁并基于快照序列化，避免后台线程并发修改任务列表。
- **启动补续** `failoverFailed(context)`：App 启动时扫描持久化的任务，对仍处于失败状态且还有候选线路的任务自动执行一次 `failover`，让上次退出前失败的下载继续尝试。
- **SHA-256 校验**：完成的任务若带 `sha256` 且尚未校验，`requestVerify` 在后台计算下载文件哈希（优先 `openDownloadedFile`，失败回退 content URI），主线程写回 `verify`；`resumeVerify(context)` 在启动时补做未完成任务。卡片显示“SHA-256 校验通过 / 校验失败…建议重试 / 无法读取文件，未校验 / 正在校验…”。
- **取消** `remove(context, id)`：从系统 DownloadManager 移除任务并删除本地记录；对于已完成任务，删除记录与删除文件由界面区分（`removeRecord(id)` 仅删本地记录，不删除已下载文件）。
- **持久化**：每次任务入队、切换、移除、校验结果回写后把 `tasks` 序列化为 JSON 写回 `xingbang_downloads`；启动时 `load()` 恢复，忽略损坏记录与重复 id。

### 7.5 打开与文件类型

- `open(context, task)`：`DownloadManager.getUriForDownloadedFile(id)` 获取 content URI，按扩展名推断 MIME 后 `ACTION_VIEW` 打开，并授予读权限；没有可用应用时 Toast 提示。
- `guessMime(fileName)` 至少覆盖 `apk`（`application/vnd.android.package-archive`）、`zip`、`tar.gz`/`tgz`、`deb`、`dmg`、`exe`、`msi`、`apk` 等常见资产类型；未知类型回退 `application/octet-stream`。

### 7.6 权限与网络约束

- Android 8/9（API 26–28）首次下载前请求 `WRITE_EXTERNAL_STORAGE`，拒绝则提示“没有存储权限，无法保存到系统下载目录”；Android 10+ 写入公共下载目录不需要该权限。
- Android 13+ 首次下载顺带请求 `POST_NOTIFICATIONS`，拒绝只影响通知展示，不影响下载。
- `wifiOnly` 开启时 `setAllowedOverMetered(false)`，移动网络下 DownloadManager 会等待 Wi-Fi。
- 同一线路内断网/切网由系统 DownloadManager 负责断点续传；只有线路失败并切换时才重新从头下载。

---

## 8. README 渲染与项目汉化

![README 项目汉化与渐进渲染流程](./tech/translation-flow.svg)

### 8.1 README 获取与渲染

- `GithubApi.getReadme()` 调用 `/repos/{owner}/{name}/readme`，读取 `content`（Base64 解码为 UTF-8）、`name`、`html_url`；判断是否为 Markdown（`.md` / `.markdown` 才可渲染）。
- `MarkdownView.kt` 的 `ReadmeWebView`：
  - 以 `AndroidView` 包裹 `SwipeRefreshLayout` + `WebView`，用 `webRef` 保存 WebView 引用（避免依赖 `getChildAt(0)`，SwipeRefreshLayout 自带下拉指示器子 View）；
  - WebView 开启 JavaScript，关闭 DOM Storage、文件访问、内容访问，禁止混合内容；背景色随浅色/深色主题；
  - 页面导航：`http/https` 链接一律交给系统浏览器打开，其余留在 WebView 内；
  - 通过 `loadDataWithBaseURL("https://raw.githubusercontent.com/{owner}/{repo}/{branch}/", html, "text/html", "UTF-8", null)` 加载，使 README 中的相对图片路径能正确解析；
  - HTML 内置：
    - `marked.min.js` 解析 Markdown（`gfm: true, breaks: false`），`DOMPurify` 净化后写入 `#content`；脚本中的 `</script` 与 `</` 做转义，Markdown 文本用 `JSONObject.quote` 注入，避免闭合标签注入；
    - 相对链接改写为 `https://github.com/{owner}/{repo}/blob/{branch}/…`（锚点 `#` 除外）；图片加 `loading="lazy"`，加载失败隐藏；
    - `WebViewClient.shouldInterceptRequest` 接入 `ReadmeImageLoader`：仅拦截 `raw.githubusercontent.com`、`github.com/user-attachments/`、`user-images.githubusercontent.com`，直连与至多两个 `image` 场景镜像并行竞速，校验 PNG/JPEG/GIF/WebP/BMP/SVG 文件头、单张 5MB，并有内存 8MB / 磁盘 150 张（20MB）缓存；未命中或全部失败返回 `null` 由 WebView 走原链接，全程不携带 Token；
    - 解析脚本异常时（极旧 WebView）退回显示 `<pre>` 原文并给出提示文案；
    - 非 Markdown 的 README 直接以提示 + `<pre>` 转义文本展示；
    - 内联 CSS 定义标题、段落、代码块、引用、表格、图片等排版，浅色/深色各一套颜色。
  - 仅在 `doc` 对应的 HTML 变化时重新加载；`refreshing` 控制下拉指示器；`onRelease` 销毁 WebView 防止泄漏。

### 8.2 渐进式汉化时序

`DetailScreen` 中，README 加载完成后进入翻译流程（仅当“自动翻译”开启、README 可渲染且被判定为非中文时）：

1. README 原文 `ReadmeDoc` 一旦返回即设置 `readme` 状态，`ReadmeWebView` 立刻渲染原文——用户第一眼看到的是原文而非等待圈；
2. 翻译协程先 `withFrameNanos {}` + `delay(100)`，确保原文至少完成一帧渲染，再在 `Dispatchers.Default` 上执行 `MarkdownTranslator.translate(...)`；
3. 翻译期间 `translating = true`，顶部显示进度（已完成字符 / 总字符，回调经主线程 `Handler` 投递到状态）；
4. 完成后若得到不同的 Markdown，写入 `translatedText`，界面据 `showOriginal` 选择显示译文或原文，WebView 随 HTML 变化整体替换；
5. 用户可随时切换“查看原文 / 查看译文”、重试翻译或下拉刷新 README；
6. 失败或服务不可用时保留原文，并提示“翻译服务暂不可用，可在「设置 → 项目汉化」配置翻译接口”；
7. 译文超长时（超过 18000 字符）只翻译前一部分，其余保留原文并给出截断提示。

### 8.3 语言检测与结构化解析

**语言检测 `LangDetect`**：

- `isChinese(text)`：取前 8000 字符，统计 CJK 字符（汉字等）与拉丁字母数量；当 `cjk / (cjk + latin) >= 0.16` 时判定为中文（阈值低是为了兼容“中文为主、夹杂英文术语”的 README）。
- `isChineseMarkdown(md)`：先用 `MarkdownTranslator.stripNonProse(md)` 去掉围栏代码块、行内代码、注释、图片、链接 URL、HTML 标签，再对剩余自然语言做 `isChinese` 判定，避免代码里的英文导致中文项目被误判。

**结构化解析 `MarkdownTranslator.parse(md)`**：逐行处理，保持 Markdown 结构：

- 围栏代码块（```` ``` ```` / `~~~`，含缩进 ≤3 空格）与其内部、HTML 注释 `<!-- -->` 内、缩进代码（≥4 空格或 Tab）、水平分割线、表格分隔行 `|---|:---:|` 等 → `Part.Fixed`，整行原样保留；
- 其余行解析为 `Part.Trans(raw, prefix, masked, repl)`：
  - `prefix` 保存 Markdown 前缀：标题 `#`、引用 `>`、列表标记 `-`/`*`/`+`/`1.`、任务框 `[ ]` 等；
  - 行内代码、图片 `![alt](url)`、链接 `[text](url)`、裸 URL、HTML 标签、行内公式/强调标记等被替换为占位符 `⟦N⟧`，替换内容存入 `repl`；
  - 链接 `[text](url)` 的可见文字若包含字母，作为独立子项（`LinkSub`）额外加入翻译列表；
  - 整行去掉占位符后不含任何英文字母（`[A-Za-z]{2,}`）的片段视为无需翻译（`Fixed`），避免纯符号行被送去翻译。
- **回填与校验** `restore`：把译文中的 `⟦N⟧` 还原为原始片段与子译文；若占位符缺失或数量对不上则放弃该段；表格行额外校验译文与原文的竖线 `|` 数量一致，不一致时回退该行原文，保证表格不被破坏。

### 8.4 切批与并行

- 解析得到的待翻译项按原文顺序收集；累计字符数超过 `MAX_TRANSLATE_CHARS = 18000` 的后续项不翻译（置 `truncated = true`）。
- 切批规则：依次累加，单批不超过 `BATCH_CHARS = 1300` 字符且不超过 `BATCH_ITEMS = 28` 条（至少一条）。
- 并行执行：`coroutineScope { for (batch in batches) launch { ... } }`，每个批次调用 `Translator.translateBatch(texts)`；`Translator` 内部用 `Semaphore(4)` 限制同时进行的网络请求数，因此长 README 的多个批次可以并发等待、乱序返回但按索引回填。
- 进度回调用 `AtomicInteger` 累计已完成字符数，按总字符数上报。

### 8.5 翻译引擎链与降级

`Translator.translateBatch(texts)`：

1. 逐条清理（去首尾空白），空串直接返回原样；先查 `TranslationCache`（内存 LRU → 磁盘文件），命中的直接填充；
2. 未命中的文本合并成一次引擎请求，经 `Semaphore(4)` 限流后执行 `requestWithFallback`。

**引擎链 `chain()`**（由 `translate_engine` 决定）：

| 设置 | 顺序 |
| --- | --- |
| `auto`（默认） | 若配置了翻译 Key 且地址合法：自定义 OpenAI 兼容 → Google → MyMemory；否则 Google → MyMemory |
| `google` | Google → MyMemory |
| `custom` | 自定义（未配置 Key/地址则直接失败）→ Google → MyMemory |

- `lastEngine` 记录上一次成功的引擎，下一批优先尝试它以保持译文风格一致并减少失败开销；失败自动降级到下一个引擎。
- **自定义 OpenAI 兼容**：`POST {base}/chat/completions`，`temperature = 0.2`，非流式；system prompt 要求“逐行翻译、保持行数一致、保留 Markdown 标记与 `⟦数字⟧` 占位符、只输出译文”；请求超时 45 秒；返回内容按行切分，行数与输入不一致时视为失败降级。
- **Google gtx**：`GET translate.googleapis.com/translate_a/single`，把多条文本用换行拼接，单次不超过 4800 字符；返回文本按行切分，行数不一致则改为逐条重试，避免串行；仍失败则降级。
- **MyMemory**：逐条请求 `api.mymemory.translated.net/get`，单条不超过 450 字符；结果取 `responseData.translatedText`。

### 8.6 翻译缓存

- 键为文本的 SHA-1 十六进制串（UTF-8）。
- 内存：`LinkedHashMap`（accessOrder = true）最多 1200 条，超出淘汰最久未用。
- 磁盘：`filesDir/translate_cache/<sha1>`，纯文本 UTF-8；每写入约 40 条触发一次裁剪，按最后修改时间删除超出 900 个的最旧文件；`count()` 统计文件数，设置页显示并可“清空缓存”。
- 缓存在 `Translator.init(context)` 后启用；未初始化或目录不可用时仅使用内存。
- 同一段文本（如列表描述、重复的脚注）只翻译一次，二次打开详情页通常零网络请求即可得到译文。

### 8.7 列表描述翻译

- `HomeScreen` 的项目描述通过通用组件 `rememberAutoTranslated` 处理：开启“翻译列表描述”且描述被判定为非中文时，先用 `Translator.translate(text)`（单行短文本）异步翻译，完成后显示中文；同时受全局翻译开关与引擎链约束。
- 项目详情页的描述翻译同理；翻译期间保留原文，不阻塞卡片渲染。

---

## 9. 版本更新与发布

![版本更新检查与双源发布链路](./tech/update-flow.svg)

### 9.1 检查机制

`UpdateManager` 负责一切版本检查：

- **触发**：启动时 `UpdateManager.check(manual = false)`；设置页点击“检查更新”时 `check(manual = true)`。`checking` 为真时直接返回，防止并发重复检查。
- **更新源**：`SettingsStore.updateSource`，默认 `gitee`（码云），可选 `github`。按“主源 → 备选源”的顺序尝试，主源网络失败、限流或解析失败自动切换另一源，两个都失败才报错。
  - 码云：`GET https://gitee.com/api/v5/repos/mstf/github-app-store/releases/latest`
  - GitHub：`GET https://api.github.com/repos/mosekeji/github-app-store/releases/latest`；**并行竞速**官方直连（若已填写 Token 则附带 `Authorization: Bearer …`）、`NetworkConfig.apiMirrorOrder()` 中已测速的反代与编译期可信镜像（`gh-proxy.org` / `gh-proxy.com`，不带 Token），取第一条成功返回的有效 Release 信息，避免国内网络下死等直连；更新检查客户端 connect 5s / read 8s / call 12s。
- **解析**：读取 `tag_name`、`name`、`body`、`assets[]`：
  - 码云：取首个 `.apk` 资产（优先文件名含“星榜”或 `xingbang` 的），URL 取 `browser_download_url` 或 `download_url`；
  - GitHub：取首个 `xingbang` 命名字样的 `.apk` 资产，页面地址取 `html_url`；
  - 更新说明 `cleanNotes` 做轻量清理：`###` 标题转为 `【…】`，`- ` / `* ` 列表转为 `• `，最多 900 字符，弹窗中最多显示 10 行；
  - 缺少 `tag_name` 或返回非 JSON 时视为该源失败。
- **提示文案**：
  - 手动检查开始：`正在检查更新…`（并显示进度圈）；
  - 有新版本：`发现新版本 {tag} · 来源：码云/GitHub`；
  - 无新版本：`已是最新版本 v{当前版本} · 来源：…`；若发生主源回退，追加 ` · {主源}源不可用，已自动回退{实际来源}`，避免「选了 GitHub 却显示码云」被误判为开关失效；
  - 手动检查失败：`检查失败：{friendly(e)}`（如“网络连接失败，请检查网络或切换更新源”/“网络异常，请稍后重试”）；
  - 启动检查失败：静默，不写错误提示，不打扰用户。
- 设置页切换更新源时清空 `lastCheckMessage`，避免显示旧来源的结果。

### 9.2 版本比较

`isNewer(latest, current)`：

- 去掉前导 `v`，截断 `-` 之前的预发布后缀，用正则提取连续数字段；
- 从高位到低位逐段比较，缺失段按 0 补齐；`latest` 更大返回 `true`，相等或更小返回 `false`；
- 例：`0.10.0 > 0.9.0`、`v0.8.0 == 0.8.0`、`0.8.1 > 0.8.0`。

### 9.3 弹窗与下载

- 有新版本时 `UpdateManager.pendingUpdate = UpdateInfo`；`MainActivity` 的可组合读取该状态并显示 `AlertDialog`：
  - 标题：“发现新版本 {tag}”；
  - 正文：当前版本与来源、更新说明（空说明回退“修复问题并提升使用体验。”）；
  - 确认按钮：存在 APK 资产时为“立即更新”，否则为“打开下载页”；
  - 取消按钮“稍后”：仅关闭并清空 `pendingUpdate`，下次启动会再次提示。
- “立即更新”：
  - 清空 `pendingUpdate`，构造 `PendingDownload(owner="mosekeji", repo="github-app-store", tag=info.tag, fileName=info.apkName 或 xingbang-{tag}.apk, size=info.apkSize, url=info.apkUrl, directOnly = url 含 gitee.com)`；
  - 走与普通下载相同的权限检查与 `startDownload` 入队，随后切到“下载”Tab 展示进度；
  - 码云附件 `directOnly = true`，只直连码云，不拼公共下载镜像；GitHub 资产正常走“自定义加速 → 测速镜像 → 直连”的候选线路；
  - 下载完成后由用户点击任务，`DownloadManager` 的 content URI 唤起系统安装器。
- 无 APK 资产时“打开下载页”用 `ACTION_VIEW` 打开 `pageUrl`（码云 / GitHub 的 Release 标签页）。
- Manifest 声明 `REQUEST_INSTALL_PACKAGES`，但 App 不静默安装，实际安装始终由系统安装器确认。

### 9.4 维护者发布流程

每次发版按以下顺序执行，技术要求与发布物保持一致：

1. 修改 `app/build.gradle.kts` 中的 `versionCode`（递增）与 `versionName`；
2. 同步更新本文档中受影响的章节、`docs/ACCELERATION.md` 与 `README.md`（**直接改写正文，不追加更新日志式条目**），如有网络配置变化同步提交 `network-config.json`（含 `version` 与 `probe` 样本）；
3. `./gradlew assembleRelease` 生成 APK；
4. 提交并推送代码，打同名标签（当前为 `v0.13.1`）到 GitHub 与码云；
5. 在两个平台创建同名 Release：GitHub 上传 `xingbang-v{版本}.apk`，码云上传 `GitHub星榜-v{版本}.apk`，填写更新说明；
6. 下载两处附件并校验 SHA-256 与本地 APK 一致；
7. 旧版本 App 启动检查或手动检查即可发现新版本，弹窗引导用户经内置下载器更新。

发布要点：码云 API 创建 Release 时必须提供 `target_commitish`（填当前提交 SHA）；码云 `releases/latest` 返回的 `assets` 中 APK 文件名需可识别；GitHub 与码云的 `tag_name` 保持完全一致。

---

## 10. 视觉与组件

### 10.1 主题

`Theme.kt` 定义浅色 / 深色两套 Material 3 配色，默认跟随系统 `isSystemInDarkTheme()`：

- 品牌主色为绿色：浅色 `primary = #12A150`、背景 `#F6F8FB`、表面白色；深色 `primary = #4ADE80`、背景 `#0B1220`、表面 `#111A2B`；
- 辅助色蓝色（`#2563EB` / `#7AB6FF`）用于链接与次级强调；错误色红色（`#D92D20` / `#F97066`）；
- 所有界面通过 `MaterialTheme.colorScheme` 取色，不硬编码主题无关的颜色。

### 10.2 头像

`Avatars.kt`：

- `OwnerAvatar(owner, size)` 优先加载 `https://github.com/{owner}.png?size=160`（`OwnerAvatar` 可传 `avatarUrl`），失败或未加载完成时显示名称首字符（支持汉字）的彩色底圆角方块；
- `AvatarLoader` 使用 `LruCache<String, Bitmap>(96)` 内存缓存；失败记录时间戳并做 3 分钟短时失败缓存，避免滚动列表时反复请求导致卡顿；
- 请求带 `User-Agent` 与 `Accept: image/*`，超时 6s/8s/12s，不携带 Token。

### 10.3 通用组件（`Components.kt`）

| 组件 | 作用 |
| --- | --- |
| `rememberAutoTranslated(text, enabled)` | 列表/详情中的短文本自动翻译状态机，返回当前展示文本与是否翻译中 |
| `RepoCard(repo, rank, topBadge, followed, onToggleFollow, onClick)` | 榜单/搜索/关注列表卡片：名次、头像、全名、榜首称号备注（`topBadge` 由当前档位的 `badge` 传入）、已关注书签角标、描述（可翻译）、语言色点、Star、Fork；长按弹出「关注项目 / 取消关注」唯一菜单项；外层容器为 `TintedCard`（Top 1 走强调渐变，其余纯 surface） |
| `TintedCard(modifier, cornerRadius, accent, borderColor, innerModifier, content)` | 统一圆角卡片容器：`drawRoundRect` 单层自绘不透明底色/渐变 + 描边，不使用 shadow/blur/半透明叠层；`innerModifier` 在裁剪后应用 clickable，保证水波纹被圆角裁掉 |
| `RepoMetaRow(repo, showForks)` | 语言、Star、Fork 一行元信息；详情卡片 `showForks = false` |
| `OwnerAvatar(owner, size)` | 头像与首字母回退 |
| `MessageState` | 空态 / 错误态 + 重试按钮的统一布局 |
| `SectionLabel`、`PillTag` | 设置分区标题、彩色标签 |
| `formatCount` / `formatSize` / `formatDate` / `languageColor` | 数字千分位/万、文件大小、日期与语言配色 |

---

## 11. 安全与隐私

| 风险点 | 处理方式 |
| --- | --- |
| Token 泄露到网络线路 | 匿名反代不携带 Token；Token 反代默认关闭，开启后带 Token 请求在直连失败时才走公共反代；「我的 → 账号设置」明确提示线路方可见令牌 |
| 设备码授权链路 | 授权端点只直连 `github.com`，不经镜像 / 反代 / 自定义 API，不携带已保存 Token；授权码约 15 分钟有效，轮询协程可随时取消；Client ID 非密钥，Client Secret 不需要也不内置 |
| Token 本地存储 | 经 Android Keystore 的 AES-256-GCM 加密后存应用私有 `SharedPreferences`（`SecureStore`），旧版明文首次读取时迁移；`allowBackup = false` 不进云备份；界面输入为密码样式；不写日志 |
| WebView 注入 | `marked` + `DOMPurify` 净化；Markdown 文本 JSON 转义注入；关闭 DOM Storage / 文件访问 / 混合内容；外部链接交系统浏览器 |
| 路径穿越 | 下载子目录每段替换非法字符并去除 `..` |
| 明文 HTTP | `usesCleartextTraffic=false` 且 `network_security_config` 全局禁止明文；远程配置、镜像、API 地址均要求 `https://` |
| 写操作重复提交 | `executeJson` 只在连接建立前换线；否则直接返回错误 |
| 虚假镜像 / 假 IP | 探测不仅要求连通，还校验 `/rate_limit`、`/meta` 内容特征；TLS 证书仍按 `api.github.com` 校验 |
| 第三方可见信息 | 使用公共镜像 / 反代 / 免费翻译时，对方可见请求 URL、目标地址与来源 IP；文档与设置页均向用户说明 |
| 关注与分享数据 | 关注快照只写入本机 `SharedPreferences`，不上传；分享只通过系统 `ACTION_SEND` 发送用户点击的文本（名称、地址、描述），不含 Token 与其他本地数据 |

App 不包含统计 SDK、广告 SDK、崩溃上报；不申请通讯录、位置、相机等无关权限。

---

## 12. 权限清单

| 权限 | 用途 | 申请时机 |
| --- | --- | --- |
| `INTERNET` | 所有网络请求 | 安装时 |
| `ACCESS_NETWORK_STATE` | 判断网络状态 / 下载约束 | 安装时 |
| `WRITE_EXTERNAL_STORAGE`（maxSdkVersion 28） | Android 8/9 保存到公共下载目录 | 首次下载且系统低于 Android 10 时动态申请 |
| `POST_NOTIFICATIONS` | Android 13+ 展示下载通知 | 首次下载时动态申请（拒绝不影响下载） |
| `REQUEST_INSTALL_PACKAGES` | 打开下载完成的 APK 交给系统安装器 | 安装时声明，安装仍由系统确认 |

---

## 13. 构建与配置

- 工具链：Kotlin 2.0.21、Compose Compiler 插件、AGP 8.7.3、Gradle 8.9、JDK 17、compileSdk 35、minSdk 26、targetSdk 35。
- 主要依赖：Compose BOM `2024.10.01`、Material 3、material-icons-extended、`androidx.activity:activity-compose`、`androidx.core:core-ktx`、`androidx.swiperefreshlayout:swiperefreshlayout:1.1.0`、OkHttp `4.12.0`；WebView 渲染使用仓库内 `assets/marked.min.js`（4.3.0）与 `assets/purify.min.js`，不依赖外网 CDN。
- 构建命令：

  ```bash
  ./gradlew assembleDebug     # 调试包
  ./gradlew assembleRelease   # 发布包
  ```

  产物位于 `app/build/outputs/apk/`。离线环境可在命令前加 `--offline` 并设置 `GRADLE_USER_HOME`（缓存齐全时）。
- **签名**：`release` 构建使用项目正式签名（RSA 2048，有效期 10000 天，证书 `CN=Xingbang`）。密钥库路径、别名与密码由 `local.properties`（已在 `.gitignore` 中忽略）或环境变量 `XINGBANG_STORE_FILE` / `XINGBANG_STORE_PASSWORD` / `XINGBANG_KEY_ALIAS` / `XINGBANG_KEY_PASSWORD` 提供，未配置时回退 debug 签名并打印警告；证书 SHA-256 公开在 README「签名指纹」，发布前用 `apksigner verify --print-certs` 核对。0.12.5 起由 debug 签名迁移（v0.13.1 沿用同一证书），旧版用户需先卸载重装（关注列表可导出后导入）；密钥库与密码必须离线备份，丢失后无法再给现有用户发更新。`isMinifyEnabled = true` + `isShrinkResources = true`，启用 R8 代码压缩与资源压缩（规则见 `app/proguard-rules.pro`），0.12.1 起安装包由约 11.4 MB 降到约 1.7 MB。`allowBackup = false`，Token 与翻译 Key 不进入系统云备份。
- **远程配置**：仓库根目录 `network-config.json` 即 App 启动拉取的配置源，修改后推送到两个平台的主分支即可热更新线路，无需发版（详细格式见 6.3）。

---

## 14. 已知限制与演进方向

| 现状 | 说明 / 可能演进 |
| --- | --- |
| 榜单 / 搜索最多 1000 条 | 已做网络分页（每页 30 条，最多 34 页），但 GitHub Search 只返回前 1000 条结果，不是真无限；滚到底自动追加或下拉刷新追加，每次动作吃 1 次搜索配额（匿名 10 次/分钟、带 Token 30 次/分钟），限流时显示「重试」 |
| 榜单口径 | 日/周/月规则一致（同一 `stars:>=1000` 门槛 + 窗口内有推送，只差 1/7/30 天）、新秀榜按“近 7 天新建 + 近 3 天有推送 + 50 Star”、总榜按“全历史累计 Star（万星以上）”，均按总 Star 排序，不是 Star 净增榜；三档头部自然重合属据实结果，不加人为分层；增量榜需自建快照差分或 GraphQL 星标时间线 |
| 匿名 API 反代依赖第三方 | 公共反代可能下线或限流，通过远程 `network-config.json` 热更新线路 |
| 翻译质量 | 取决于所选引擎；长文档只翻译前 18000 字符，超出部分保留原文并提示 |
| 仅支持 GitHub 公开资源 | 不提供 Issue / PR / Gist 浏览，不提供推送通知 |
| Release 仅列最近 10 条 | 可按需增加“加载更多” |
| 更新安装 | 走系统安装器，需要用户确认；不提供静默自更新 |
| 大文件分段并发下载 | 已评估但暂缓：镜像 Range / 206 支持不一，优先做单流断点续传与跨线路校验；切换线路后仍从 0 重新下载 |
| 签名 | 发布包使用项目正式签名（RSA 2048，证书 SHA-256 见 README「签名指纹」）；0.12.5 起由 debug 签名迁移、v0.13.1 沿用同一证书，旧版用户需先卸载重装 |
| 关注仅为本地列表 | 最多 200 个项目；进入关注页自动刷新快照（10 分钟节流，受 API 额度限制），离线时展示本地快照；不跨设备同步，不提供“全部清空”，需逐个取消关注 |

---

## 15. 源码索引

| 关注点 | 文件 |
| --- | --- |
| 导航、启动任务、下载权限、更新弹窗 | `MainActivity.kt` |
| 数据模型、18 个分类、周期配置 | `Models.kt` |
| 设置项读写与默认值 | `SettingsStore.kt` |
| API 线路、缓存、DNS、错误映射、账号与仓库接口 | `GithubApi.kt` |
| 远程配置、测速、候选 IP / 镜像排序 | `NetworkConfig.kt` |
| 下载队列、failover、重试、打开文件 | `DownloadStore.kt` / `DownloadsScreen.kt` |
| README 渲染 | `MarkdownView.kt` |
| 语言检测、翻译解析、引擎链、缓存 | `Translate.kt` |
| 详情页、Star 按钮、版本手风琴下载弹层 | `DetailScreen.kt` |
| Release 更新日志解析（ReleaseNotesParser） | `ReleaseNotes.kt` |
| 账号登录（设备码流程）、账号设置面板、仓库管理、发布 Release | `MeScreen.kt` / `GithubLogin.kt` |
| 关注存储、按更新时间排序、切换、快照 JSON、上限、刷新应用 | `FollowStore.kt` / `Models.kt` |
| 关注列表刷新（额度预算、并发、熔断） | `FollowRefresher.kt` / `GithubApi.kt`（`refreshRepo`、`coreRateLimit`） |
| 榜单关注入口、关注列表、分享文本与分享 Intent | `HomeScreen.kt` / `DetailScreen.kt` |
| 设置界面（含关于与更新；不含 Token / 账号选项） | `SettingsScreen.kt` |
| 版本检查与双源回退 | `UpdateManager.kt` |
| 主题、通用组件、头像 | `Theme.kt` / `Components.kt` / `Avatars.kt` |
| 网络配置资源 | `app/src/main/res/xml/network_security_config.xml`、`network-config.json` |
| 加速方案的开源借鉴、镜像实测与后续跟踪 | `docs/ACCELERATION.md` |
| 原理图与界面截图 | `docs/tech/*.svg`、`docs/screenshots/*.png` |
