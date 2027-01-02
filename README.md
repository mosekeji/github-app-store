<p align="center"><img src="./docs/icon.png" width="112" alt="星榜图标"></p>

# GitHub 星榜

![星榜 · GitHub 应用商店 宣传海报](./docs/poster.png)

GitHub 星榜是一个应用商店式的 Android GitHub 客户端：首页是 **新秀 / 日 / 周 / 月 / 总（历史总榜）五档热门项目排行榜**，顶部标签按分类筛选，打开项目直接看 README，并在应用内选择 Release 文件下载。

当前版本 **v0.13.1**（2027-01-02）。Kotlin + Jetpack Compose（Material 3），minSdk 26；正式签名发布，Token 与翻译密钥经 Android Keystore 加密落盘；支持 GitHub 设备码登录与 Token 登录、ETag 条件缓存、下载 / 头像 / README 图片的多线路竞速、关注列表与内置版本更新检查。

> 本项目是非官方客户端，与 GitHub, Inc. 无任何关联。

- GitHub：<https://github.com/mosekeji/github-app-store>
- 码云镜像：<https://gitee.com/mstf/github-app-store>
- 安装包下载：见下方「下载」
- 宣传页：<https://mosekeji.github.io/github-app-store/>（宣传片、九宫格、二维码与文案，素材在 [`docs/`](./docs/)）

## 界面预览

> 下列为按当前实现绘制的界面示意图（预置演示数据，非真机截屏）。

<table>
<tr>
<td align="center"><img src="./docs/screenshots/01-home.png" width="200" alt="榜单首页"><br>榜单首页 · 五档周期与榜首称号</td>
<td align="center"><img src="./docs/screenshots/03-detail.png" width="200" alt="项目详情"><br>项目详情 · README 与 Release</td>
<td align="center"><img src="./docs/screenshots/05-me.png" width="200" alt="我的"><br>我的 · 账号与仓库管理</td>
<td align="center"><img src="./docs/screenshots/08-follow-list.png" width="200" alt="关注列表"><br>关注 · 按更新时间倒序</td>
</tr>
</table>

## 功能

- **热门榜单**：新秀 / 日 / 周 / 月 / 总（历史总榜）五档周期，首次打开默认新秀榜；榜首称号按档位据实标注（新秀之星 / 今日之星 / 本周之星 / 月度之星 / 星冠）；日 / 周 / 月规则一致、只差时间窗口，支持搜索项目；**首屏请求 30 个**，滚到底自动追加下一批 30 个（下拉刷新同样可追加），也可点底部按钮手动加载；按页缓存、失败可重试，到底提示「已显示全部 N 个项目」
- **分类筛选**：18 个编辑分类，首页顶部分类标签按 topic 筛选榜单
- **项目详情**：顶部一键「下载 Release」，右上角支持「分享项目」与「在浏览器打开」；正文渲染 README（徽章、图片、代码块），支持下拉刷新
- **项目图标**：列表与详情优先显示项目所属账号的 GitHub 头像；直连与支持图片的镜像并行竞速（不携带 Token），全部失败时回退为项目首字母或汉字
- **项目打星**：详情页项目简介区提供 Star 按钮，自动读取当前账号是否已 Star，避免重复打星；未登录时按钮置灰，点击提示先登录
- **项目关注**：本地书签式关注，不需要登录，仅保存在本机（最多 200 个）；底部「关注」Tab 按最近更新时间倒序展示，最新发布更新的项目排在最前（进入页面自动刷新快照，10 分钟节流，也可点「刷新」手动更新），卡片右下角显示最近更新时间（pushedAt，超过 30 天显示日期）；支持在关注页导出 / 导入 JSON 备份（自动去重合并，换机可恢复）；项目卡片长按可关注 / 取消关注（榜单卡片显示蓝色书签角标），详情页简介区 Star 旁可关注 / 取消关注
- **项目分享**：详情页顶部「分享项目」调起系统分享，分享内容包含项目名称、仓库地址与项目描述（无描述时省略该行）
- **Release 版本与更新日志**：下载弹层按版本堆叠成卡片，默认展开最新版本的更新日志，点软件名可展开 / 收起各版本日志；只有点右侧独立的「下载」按钮才会下载，文件带平台标签与推荐标记
- **下载管理**：进度、速度、取消、断点续传；失败自动切换下一条加速线路；完成后保存到系统下载目录 `Download/星榜/<owner>/<repo>/<tag>/<file>`，带 `digest` 的 Release 资产下载完成后按 SHA-256 校验并显示结果
- **自动加速线路**：每次启动拉取远程 `network-config.json` 并测速，先用 2KB 探测延迟并校验返回文件头必须是 ZIP（拦截页 / 错误页不会被排到最前），再对前 4 名用 Range 实测 256KB 吞吐；镜像按 `scenes` 声明支持下载 / 头像，失败自动回退、连续失败 2 次冷却 30 分钟，可手动固定镜像，直连永远保底；测速样本由远程配置 `probe` 指定，并内置多个兜底样本轮换，避免单个样本失效导致集体测速失败；对首轮延迟偏慢（≥ 350ms）的节点复测一次取较小值，抑制 TLS 握手抖动；远程配置移除你固定的镜像时在设置页提示一次并恢复自动选择
- **连接与恢复**：`api.github.com` 直连失败时把当前 IP 记 30 秒失败并只重测 API IP 候选（8 秒节流），下一个请求直接换候选；OkHttp 连接池 30 秒回收空闲连接、25 秒 HTTP/2 心跳，切换 Wi-Fi / 移动网络后主动丢弃旧连接
- **API 加速与缓存**：启动时测速 `api.github.com` 候选 IP 与匿名 API 反代，直连不通时自动切换；公开只读结果落盘缓存并用 ETag / Last-Modified 条件请求，304 复用正文、断网或限流时回退旧数据，改善冷启动与匿名配额；填写 Token 后公开只读请求仍保留匿名反代兜底。带 Token 的请求默认走直连或自定义 API 地址，手动开启「经加速线路转发 Token」后仅走编译期白名单内的可信镜像（`gh-proxy.org` / `gh-proxy.com`），远程配置新增的镜像始终只能匿名使用
- **README 图片加速**：WebView 通过 `shouldInterceptRequest` 拦截 GitHub 图片主机（`raw.githubusercontent.com`、`github.com/user-attachments/`、`user-images.githubusercontent.com`），直连与至多两个支持图片的镜像并行竞速，校验图片文件头并做内存 + 磁盘缓存；不命中或全部失败时回退原链接，不携带 Token
- **项目汉化**：自动检测项目语言，非中文项目的 README 与描述翻译为中文（保留 Markdown 结构、代码块与链接）；打开详情先显示原文，译文分批并行翻译完成后自动替换，可在设置中关闭
- **下载加速**：直连、第三方镜像、自定义加速代理地址（可单独设置并测试，优先级最高）
- **我的**：支持「GitHub 账号登录」（OAuth 设备码授权）与 Personal Access Token 两种方式，查看账号信息，管理自己的仓库（新建、修改、删除、Star、发布 Release）；令牌经 Android Keystore 加密后保存在本机。账号、Token 填写、令牌转发开关与 OAuth Client ID 全部集中在「我的 → 账号设置」
- **设置**：顶部锚点标签可跳转到「接口线路 / 下载线路 / 项目汉化 / 存储与下载 / 关于」；分组标题加粗加大并配图标，长说明折叠为「展开」；下载镜像列表默认折叠，点右侧按钮展开；翻译引擎选中「自定义 API」时才显示接口地址、Key 与模型配置。**设置页不保留任何 GitHub Token / 账号相关选项**
- **版本更新**：每次启动检查新版本并弹窗提示，安装包走内置下载器；「设置 → 关于 → 版本」可手动检查，更新源支持码云（默认）与 GitHub；选 GitHub 时并行竞速官方接口与可信 API 反代，主源不可用时自动回退并在结果中注明原因

## 榜单口径

| 榜单 | 时间窗口 | 查询条件 | 榜首称号 | 说明 |
| --- | --- | --- | --- | --- |
| 新秀榜（默认） | 7 天（最近一周） | `created:>=<近 7 天> pushed:>=<近 3 天> stars:>=50` | 新秀之星 | 一周内新建且近期仍有推送，按总 Star 排行 |
| 日榜 | 1 天 | `pushed:>=<近 1 天> stars:>=1000` | 今日之星 | 近一天有推送的项目 |
| 周榜 | 7 天 | `pushed:>=<近 7 天> stars:>=1000` | 本周之星 | 近一周有推送的项目 |
| 月榜 | 30 天 | `pushed:>=<近 30 天> stars:>=1000` | 月度之星 | 近一个月有推送的项目 |
| 总榜 | 全历史（无时间窗口） | `stars:>=10000` | 星冠 | 全历史累计 Star 排行，包含已停更的经典项目 |

选中分类时会在 `q` 前加 `topic:<分类 topic>`。GitHub Search 的排序只有 `sort=stars`（累计总 Star），**不支持“窗口内 Star 增量”排序**；时间窗口只做筛选。**日 / 周 / 月三档规则完全一致**：同一 `stars:>=1000` 门槛 + `pushed:>=<近 N 天>`，只有窗口长度不同，不做体量分层之类的人为干预。因此按累计总 Star 取头部时三档内容会自然重合，这是规则下的据实结果，不是数据取错；新秀榜用 `created:` 并叠加活跃条件，总榜用 `allTime` 去掉时间窗口，各自独立。`PeriodOption.rookie` 决定用 `created:` 还是 `pushed:`，`activeDays` 给新秀榜叠加活跃条件，`allTime` 表示不加时间窗口，`badge` 是榜首称号备注。五档查询串不同，`cachedJson` 的按页缓存与 ETag / 304 天然分家，切换周期会重置到第 1 页；GitHub Search 只返回前 1000 条结果，因此追加并非真无限（每页 30 条最多 34 页）。所有榜单都不等同于 Star 净增榜，做增量榜需自建快照差分或 GraphQL 星标时间线。

## 宣传素材

[`docs/index.html`](./docs/index.html) 是项目宣传页（GitHub Pages 同源），`docs/assets/` 下随仓库开源全部宣传素材：

| 素材 | 路径 | 说明 |
| --- | --- | --- |
| 抖音宣传片 | `docs/assets/video.mp4` | 71 秒竖屏 1080×1920，加速能力前置，片尾无二维码 |
| 视频封面 | `docs/assets/cover.png` | 竖屏封面 |
| 项目海报 | `docs/assets/poster.png` | 1200×1600 海报（高清版另见仓库根目录 `docs/poster.png`） |
| 朋友圈九宫格 | `docs/assets/grid/01.png` ~ `09.png` | 1080×1080，按编号顺序选图 |
| 二维码四版 | `docs/assets/qr/01.png` ~ `04.png` | 指向码云发行版，可替换九宫格第 5 张 |
| 推广文案 | `docs/PROMO_COPY.md` | 抖音标题 / 发布介绍、朋友圈短长版、九宫格顺序与审核提醒 |

界面示意图按当前实现绘制（预置演示数据），非真机截屏。

## 技术方案

完整的架构、功能细节、选路与翻译流程、发布流程见 [docs/TECHNICAL_DESIGN.md](./docs/TECHNICAL_DESIGN.md)，内含原理示意图（`docs/tech/`）与界面截图（`docs/screenshots/`）。

加速方案的总体设计、借鉴的开源项目（FastGithub、github-chinese、gh-proxy 等）、镜像实测记录与后续升级参考见 [docs/ACCELERATION.md](./docs/ACCELERATION.md)。功能变化时直接同步修订上述文档正文。

## 技术栈

- Kotlin + Jetpack Compose（Material 3）
- minSdk 26 / targetSdk 35
- OkHttp 4.12、SwipeRefreshLayout
- 本地 `SharedPreferences` 保存设置、下载记录与网络测速结果；GitHub Token 与翻译 API Key 经 Android Keystore 的 AES-256-GCM 加密后存储（旧版明文首次读取时自动迁移）
- README 使用内置 `marked` + `DOMPurify` 在 WebView 中安全渲染

## 构建

需要 JDK 17 与 Android SDK（compileSdk 35）。

```bash
./gradlew assembleDebug       # 调试包
./gradlew assembleRelease     # 发布包
```

产物位置：`app/build/outputs/apk/`。

> 发布包使用项目正式签名：`app/build.gradle.kts` 从 `local.properties`（已被忽略）或环境变量 `XINGBANG_STORE_FILE` / `XINGBANG_STORE_PASSWORD` / `XINGBANG_KEY_ALIAS` / `XINGBANG_KEY_PASSWORD` 读取 keystore 配置，未配置时回退 debug 签名并打印警告。
>
> 0.12.5 起签名由 debug 切换为正式证书（v0.13.1 沿用同一证书），已安装 0.12.4 及更早版本的设备需先卸载再安装（关注列表可先在旧版导出、装新版后导入）。

### 签名指纹

发布包 APK 签名证书 SHA-256（用于核对任意渠道下载的安装包是否官方构建）：

```
23:A5:F3:82:CD:52:78:AE:70:95:8D:6C:D3:54:FA:FB:0D:F4:01:7D:44:3E:97:F3:44:30:2A:8A:E3:5B:41:98
```

核对方式：`apksigner verify --print-certs 星榜.apk`，指纹不一致的安装包请勿安装。

## GitHub 账号登录

「我的」页提供 **GitHub 账号登录**，采用 GitHub 官方为无 Client Secret 的原生应用推荐的 OAuth 2.0 Device Flow（设备码流程），不自建后端、不内置密钥：

1. App 用 OAuth App 的 Client ID 向 `https://github.com/login/device/code` 申请一次性设备码；
2. 界面显示 8 位授权码，用户点「打开授权页面」到 `https://github.com/login/device` 输入并授权（可复制授权码）；
3. App 按 GitHub 指定的 interval 轮询 `https://github.com/login/oauth/access_token`，拿到 `access_token` 后先请求 `/user` 验证，再经 `SecureStore` 加密落盘。之后所有请求继续走 `GithubApi` 的选路、Token host 白名单与缓存逻辑，与手动 Token 登录完全一致。

授权端点只直连 `github.com`，**不经过任何加速镜像、自定义 API 地址或反代**，也不携带本机已保存的令牌；请求参数只有 `client_id` / `device_code` / `grant_type`，申请 scope 为 `repo read:user delete_repo`，对应仓库读写、账号资料与删除仓库能力。

**Client ID 配置**：设备码流程需要一个 OAuth App 的 Client ID（不是密钥）。可在 GitHub → Settings → Developer settings → OAuth Apps 新建应用，**并在该应用的设置里开启「Device Flow」**（不开启会返回授权失败），复制 Client ID 填入「我的 → 账号设置 → OAuth Client ID」；设备码流程不需要 Client Secret，回调地址可任意填。也可在构建时通过 `local.properties` 或环境变量 `XINGBANG_GITHUB_CLIENT_ID` 注入到 `BuildConfig.GITHUB_CLIENT_ID`。未配置时点登录会自动展开账号设置并提示填写。

| 好处 | 代价 / 风险 |
| --- | --- |
| 不用手工创建、复制、粘贴 Token，在网页端点几下即可完成授权 | 必须自建并配置一个 OAuth App 的 Client ID，否则账号登录不可用 |
| 权限按 scope 申请、GitHub 页面可单独撤销该应用授权，权限边界比经典 PAT 的 `repo` 全量授权更清晰 | `github.com/login/device` 与授权轮询直连官方域名，国内网络不通时该方式会失败（Token 登录仍可用） |
| 令牌由 GitHub 颁发，可随授权自动失效；仍复用本机 Keystore 加密存储 | 授权过程多一次网页跳转与约 5 秒一次的轮询，比粘贴 Token 慢 |
| 登录后可提高接口额度、启用打星与仓库管理；Token 相关配置集中在「我的」，设置页更干净 | 设备码有约 15 分钟有效期，期间需保持 App 在前台或后台未被回收 |
| 不需要 Client Secret、不需要回调服务器，开源客户端不会泄露应用密钥 | OAuth token 与 PAT 一样是 bearer 凭据，若用户额外开启「经加速线路转发 Token」，仍受该开关的隐私风险约束 |

## 网络与加速

- **API 线路自动切换**：App 启动时在本地测速 `api.github.com` 的候选 IP（只改本 App 的解析结果，不修改系统 DNS、不安装证书）与匿名 API 反代。请求按「自定义 API 地址 → 直连（优选 IP）→ 匿名公共反代」依次尝试，连不上或遇到限流/5xx 自动换下一条。**填写 Token 后**：公开只读接口（首页、搜索、README、Release 列表）仍会使用匿名反代兜底，不会因直连失败导致整个应用报错；账号/私有仓库等带 Token 的请求默认只走直连或自定义 API 地址，只有开启「经加速线路转发 Token」后才会经公共反代转发，且仅限编译期白名单内的可信镜像（`gh-proxy.org` / `gh-proxy.com`），远程热更新新增的镜像始终匿名使用（令牌可能被线路方看到，请自行评估风险，可在「我的 → 账号设置」中关闭）。公开只读响应另有 ETag / Last-Modified 落盘缓存：命中 304 复用正文，断网、限流或 5xx 时回退未过期的旧数据。
- 元数据默认直连 GitHub API；可在「我的」登录 GitHub 账号或填写 Token 提升配额，自定义 API 反代地址与线路状态仍留在「设置 → 接口线路」。
- **自动线路**：App 每次启动并发拉取仓库根目录的 [`network-config.json`](./network-config.json)（码云 → GitHub → jsDelivr，任一可用即可），校验后逐个用小文件探测延迟并排序；远程配置可随时热更新，无需发版。配置支持 `scenes`（`download` / `image`）声明镜像能力、`skipHosts` 声明不转发的目标主机；下载镜像、自定义地址与 API 反代都必须通过严格校验（仅 `https://`、不含账号密码、非 GitHub 自身域名、模板最多一个占位符且不改变目标域名）。`probe` 字段可热更新测速样本（必须是 github.com 域下 `.apk` / `.zip` 的 https 地址），App 另内置多个兜底样本，某轮全部失败时自动轮换下一个样本重测，消除固定样本失效导致的集体测速失败。
- **流量分类**：下载、头像、README 图片与 API 请求统一经 `TrafficClassifier` 归类（release 资产 / raw 文件 / API / 附件 / 其他）；只对 https 的 GitHub 主机做镜像重写，非 GitHub 地址一律直连；带 Token 的请求在附加 `Authorization` 前还会核对原始目标主机必须是 `api.github.com` 或自定义 API 地址。
- **下载选路顺序**：自定义加速地址 → 测速最快的公共镜像（仅声明支持下载场景）→ … → GitHub 直连。某条线路失败时，下载任务自动切到下一条重新入队。
- **头像加速**：头像直连与至多两个声明支持 `image` 的镜像并行竞速，先返回有效图片者胜出，其余请求立即取消；网络并发上限 4、单张上限 5MB、单镜像失败冷却 10 分钟且不影响其下载用途，可在设置中关闭。
- **README 图片拦截**：WebView 通过 `shouldInterceptRequest` 拦截 GitHub 图片主机，直连与至多两个 `image` 场景镜像并行竞速，校验图片文件头、单张 5MB，并有内存 8MB / 磁盘 150 张（20MB）缓存；未命中或全部失败时回退原链接，不携带 Token。
- **断点续传**：同一线路的下载由系统 DownloadManager 负责，网络中断后会从断点继续；切换线路重试时从头下载。
- **失败恢复**：直连 `api.github.com` 失败时按 IP 记 30 秒失败并只重测 API IP 候选（8 秒节流），成功后清空线路健康记忆；网络切换或测速刷新后丢弃 OkHttp 旧连接。
- 不内嵌 VPN / 全局代理，不修改系统 hosts 或 DNS。
- **开源借鉴与持续跟踪**：加速方案的总体结构、各项设计来自哪些开源项目、镜像能力实测与后续优化去哪里参考，统一记录在 [docs/ACCELERATION.md](./docs/ACCELERATION.md)。

## 下载

当前正式版 **v0.13.1**（`versionCode 33`，约 1.7 MB）：

- GitHub Releases：<https://github.com/mosekeji/github-app-store/releases/tag/v0.13.1>（`xingbang-v0.13.1.apk`）
- 码云发行版：<https://gitee.com/mstf/github-app-store/releases/tag/v0.13.1>（`GitHub星榜-v0.13.1.apk`）

App 内置更新检查默认走码云、可切换 GitHub，发现新版本会弹窗引导经内置下载器安装。安装包一律使用上面的正式证书签名，核对指纹见「签名指纹」。

## 许可证

MIT
