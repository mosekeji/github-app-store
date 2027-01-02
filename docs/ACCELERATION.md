# GitHub 星榜 加速方案与开源借鉴

> 对应版本：`0.13.1`（2027-01-02）
>
> 本文回答三个问题：星榜现在的加速体系是怎么组织的、哪些设计借鉴自开源项目、后续优化时应该去哪里继续看。具体实现细节与配置格式见 [TECHNICAL_DESIGN.md](./TECHNICAL_DESIGN.md) 第 6、7 章。

---

## 1. 设计边界

星榜的加速只服务于本 App 自己发出的请求，边界很明确：

| 边界 | 说明 |
| --- | --- |
| **不内嵌 VPN / 全局代理** | 不创建系统 VPN、不提供全局代理、不改系统 hosts 或 DNS、不安装用户证书 |
| **不做系统级代理** | 所有选路、测速、失败切换都在 App 进程内完成；应用内 DNS 只影响本 App 的 OkHttp 连接 |
| **只加速公开资源** | 下载与图片镜像只用于公开仓库 / Release / 头像 / README 图片；匿名请求不携带 Token |
| **Token 默认不出公共线路** | 带 Token 的账号 / 私有接口默认只走直连或用户自定义 API 地址；`tokenViaMirror` 默认关闭且设置页明确提示风险；附加 Authorization 前复核原始目标主机（仅 `api.github.com` 或自定义 API） |
| **无自建后端** | 没有服务器、数据库或账号体系；`network-config.json` 是静态 JSON，托管在码云 / GitHub / jsDelivr，三处任一可读取即可 |

第三方公益镜像只能看到请求 URL 与来源 IP，不保证可用性；App 对镜像始终保留「失败回退直连」与「连续失败冷却」两道保险。

---

## 2. 总体加速方案

四个加速层 + 一份可热更新的配置，彼此独立降级：

| 层 | 负责模块 | 核心策略 |
| --- | --- | --- |
| **配置与测速** | `NetworkConfig` | 远程配置热更新 → 严格校验 → 四路并发测速 → 排序 / 冷却 / 缓存 TTL |
| **API 选路** | `GithubApi` | 自定义 API → 直连（应用内 DNS 优选 IP）→ 匿名反代；运行期健康记忆与失败换线 |
| **下载选路** | `DownloadStore` | 自定义加速地址 → 测速排序的下载镜像 → 直连；系统 DownloadManager 下载，失败换线 |
| **头像 / README 图片** | `Avatars` / `ReadmeImageLoader` | 直连与支持图片的镜像并行竞速，校验文件头，内存 + 磁盘缓存；README 图片经 `shouldInterceptRequest` 拦截 |
| **配置与安全** | `network-config.json` + `SettingsStore` | 仅 https、严格模板校验、场景声明、Token 转发默认关闭 |

### 2.1 配置与测速（`NetworkConfig`）

- **远程配置**：启动并发请求 `gitee.com/.../network-config.json` → `raw.githubusercontent.com/...` → `cdn.jsdelivr.net/...`，取最先返回且合法的一份。当前配置为 version 5，支持 `mirrors`（`base` / `type` / `scenes` / `skipHosts`）、`api_mirrors`、`api_ips` 与 `probe`（测速样本）。旧版本 App 会忽略新增字段，配置可向后兼容地热更新。
- **严格校验**：所有下载镜像、自定义地址、API 反代都必须 https、长度受限、不含账号密码、不是 GitHub 自身域名；模板最多一个占位符且在域名之后，套用示例链接后目标域名不能改变。`scenes` 只接受 `download` / `image`，缺省视为 `download`。
- **池子合并**：远程配置 + 上次缓存 + 内置默认镜像合并去重，最多 16 个下载镜像、6 个 API 反代、16 个候选 IP；远程不可用时保留上次成功结果或内置兜底。
- **测速样本配置化**：`probe` 只接受 github.com 域下 `.apk` / `.zip` 的 https 地址，另有多个内置兜底样本；某轮全部失败时轮换下一个样本再测一轮，消除固定样本失效导致的集体测速失败（`probeCandidatesInternal`）。自定义地址测试与 `canonicalAccel` 也复用该样本。
- **延迟复测（bestOfTwo）**：首轮 2KB 探测保持全并发；对成功且延迟 ≥ 350ms 的前 8 个节点并发 4 复测一次（单次超时 3.5s，仍校验 ZIP 头），取两次较小值，抑制 TLS 握手与建连抖动，失败节点不重试。
- **四路并发测速**：
  1. 下载镜像延迟：带 `Range: bytes=0-2047` 请求测速文件，要求 2xx、至少 2 字节且文件头为 ZIP（`PK`），拦截页 / 错误页直接判不可用；
  2. 下载镜像吞吐：对延迟前 4 名用 `Range: bytes=0-262143` 实测最多 256KB，计费网络或省流量模式跳过；
  3. API 匿名反代：请求 `{prefix}https://api.github.com/rate_limit`，要求 200 且响应含 `"rate"`；
  4. 候选 IP 与直连：候选 IP 以指定 IP 直连但主机名仍为 `api.github.com` 请求 `/meta`，要求含 GitHub meta 特征字段；再测 API 直连延迟。
- **缓存与恢复**：全部可用缓存 6 小时、部分可用 15 分钟；切换 Wi-Fi / 移动网络后失效；网络失败或 TLS 握手失败会触发限频后台重测；全部失败时保留上次可用结果。手动「立即更新」与自动刷新并发时共享同一次刷新结果；四路探测各自异常兜底，失败原因写入 `lastError`，避免一条正则或解析异常让整个刷新失败；固定镜像被远程配置移除时提示一次并恢复自动选择（`remote_catalog` 对比，远程拉取失败不误报）。

### 2.2 API 选路（`GithubApi`）

1. **候选顺序**：自定义 API 地址（用户显式填写，可信、可带 Token）→ 直连（应用内 DNS 返回优选 IP）→ 匿名公共反代（仅公开只读 GET，不带 Token）→ Token 公共反代（仅 `tokenViaMirror = true` 且主机在编译期白名单 `gh-proxy.org` / `gh-proxy.com` 内时）。
2. **启动探测决定初始顺序**：直连可用（直连探测通过，或至少一个候选 IP 测速通过）时直连优先；直连不可用时匿名反代优先，避免每次先等超时。
3. **运行期健康记忆**：按线路记录成功 / 失败；成功的排前、失败的沉底；刷新测速或网络切换后清空记忆并丢弃 OkHttp 旧连接。
4. **失败换线**：只读请求遇连接异常或 403 / 429 / 5xx 换下一条线路；写请求只在连接尚未建立时换线，避免重复提交。私有接口（`/user`、`/notifications`、`/applications`、`/app/`、`/installation`、`/gists`）不加入匿名反代。
5. **IP 级快速失败**：某个直连 IP 失败后标记 30 秒并排到候选末尾，只对 API IP 候选定向重测（8 秒节流），下一个请求直接尝试新 IP。
6. **连接池卫生**：30 秒回收空闲连接、25 秒 HTTP/2 心跳；切换网络或刷新测速后主动 `evictConnections()`，避免复用半开连接。
7. **响应缓存**：L1 进程内存 `ConcurrentHashMap`（TTL 5 分钟）+ L2 `ApiDiskCache` 磁盘缓存（ETag / Last-Modified 条件请求、304 复用正文、断网 / 限流 / 5xx 回退旧数据）；缓存键含 Token 哈希与 API 地址，账号切换自然失效；首页与详情页先展示磁盘快照再后台更新。

### 2.3 下载选路（`DownloadStore`）

- **候选生成**：用户自定义加速地址优先；其后是 `scenes` 含 `download` 且未把目标主机列入 `skipHosts` 的镜像，按手动固定 → 实测吞吐 → 延迟排序；直连永远排在最后保底。单任务最多 8 条候选。
- **镜像拼法兼容**：前缀（`mirror/https://github.com/...`）、`#noproto`、`#release`（Release 短路径）、`#param`（`?url=`）以及 `{url}` / `{url_raw}` 模板。
- **下载执行**：交给系统 `DownloadManager`，同一线路的网络中断由系统负责续传；保存到公共下载目录 `Download/星榜/<owner>/<repo>/<tag>/<file>`。
- **失败切换与校验**：当前线路失败自动切到下一条候选重新入队；镜像连续失败 2 次冷却 30 分钟（排到末尾但仍会重试），成功后清零。带 `digest` 的 Release 资产下载完成后校验 SHA-256 并记录结果。
- **已知限制**：切换线路后从 0 重新下载；大文件断点续传 / 可选分段并发为后续规划（见第 5 节）。

### 2.4 头像与 README 图片（`Avatars` / `MarkdownView`）

- **头像**：直连与至多 2 个声明支持 `image` 场景的镜像**并行竞速**，先返回有效图片者胜出，其余请求立即取消并关闭连接。网络并发上限 4、单张上限 5MB、12 秒总超时；接受 JPEG / PNG / GIF / WebP / BMP 文件头，拒绝 HTML 拦截页；内存 LruCache + 应用私有目录磁盘缓存（SHA-1 命名，最多 400 张，失败短缓存 3 分钟）。镜像失败单独冷却 10 分钟，不影响它的下载用途；可在设置中关闭。
- **README 图片**：`MarkdownView` 用 `shouldInterceptRequest` 接入 `ReadmeImageLoader`，仅拦截 GitHub 图片主机（`raw.githubusercontent.com`、`github.com/user-attachments/`、`user-images.githubusercontent.com`），直连与至多两个 `image` 场景镜像并行竞速，校验图片文件头、单张 5MB，内存 8MB / 磁盘 150 张（20MB）缓存；未命中或全部失败时回退原链接，不携带 Token。
- 头像与 README 图片请求均不携带 Token，只用于公开资源。

### 2.5 降级与状态提示

- 配置源全部不可用：使用上次成功结果或内置默认列表，仍会逐个测速。
- 所有下载镜像不可用：提示警告，下载走直连；所有 API 线路不可用：提示检查网络。
- 设置页「运行状态」卡展示接口线路、下载镜像、更新时间与「重新测速」；「下载线路」展示可用数量、每个镜像的延迟 / 吞吐 / 冷却状态与固定按钮；「测试加速地址」会校验返回内容是否为 ZIP，防止把拦截页判成可用。
- 错误文案附带已尝试的线路，保留重试入口；不出现无响应白屏。

---

## 3. 开源借鉴对照

| 来源项目 | 定位与许可 | 星榜借鉴的部分 | 星榜的落地与再设计 |
| --- | --- | --- | --- |
| **FastGithub**（原 `dotnetcore/FastGithub` v2.7.2；社区维护分支如 [`creazyboyone/FastGithub`](https://github.com/creazyboyone/FastGithub)） | GitHub 桌面加速工具，MIT | 候选节点 + 延迟探测 + 失败回退；解析结果测速 + 优选 IP；连接池卫生参数（30 秒空闲回收、25 秒 HTTP/2 心跳） | 只做 App 内选路，不做系统代理 / 证书；API 候选 IP 经 `/meta` 内容校验；IP 失败 30 秒标记 + 8 秒定向重测；多线路健康记忆与读写分离换线 |
| **[setube/github-chinese](https://github.com/setube/github-chinese)**（v1.9.12 审查） | GitHub 网页中文化浏览器扩展，MIT | 加速源能力声明（`unsupportedHosts`）；多场景加速；严格模板校验；健康探测缓存与故障转移；图片加速兜底（并发 / 缓存 / 单图上限） | `scenes` + `skipHosts` 场景化选源；`accelUrlError` 统一校验并做等价去重；6 小时 / 15 分钟测速 TTL 与 30 分钟失败冷却；头像从"失败后重取"升级为直连 + 镜像并行竞速、独立冷却与内存 + 磁盘缓存；README 图片拦截已落地为 `shouldInterceptRequest` + 图片镜像竞速 |
| **[hunshcn/gh-proxy](https://github.com/hunshcn/gh-proxy)** 及同类公益镜像 | GitHub 文件 / Release 加速反代，MIT | 多类镜像 URL 协议（前缀、`#release`、`#param`、`#noproto`、`{url}` 模板）；可配置镜像池与匿名 API 反代前缀的运营方式 | 只做协议兼容与池化管理，未复用代码；远程配置严格校验后热更新；失败冷却、手动固定、测速排序由星榜自行实现 |
| **[komi-store/komi-store](https://github.com/komi-store/komi-store)**（2027-01 审查） | 跨平台应用商店（Android + 桌面，KMP，约 13.5 万行），MIT | 流量类型分类（`TrafficKind` / `MirrorRewriter.classify`）；镜像目录变更通知（`MirrorRemoved`）；延迟探测两次取最小（`bestOfTwo`）；凭证 Keystore 加密；README 公开 APK 签名指纹 | 未照搬其 KMP 分层与自建后端；落地 `TrafficClassifier` 统一下载 / 头像 / README / API 判定、`Authorization` 原始目标主机复核、`mirrorNotice` 提示、慢节点复测、`SecureStore` 加密 Token / API Key、README 签名指纹；Release 资产智能匹配列为后续（见第 5 节） |
| **GitHub REST API / OkHttp / Android 平台规范** | 官方文档与平台能力 | 速率限制与条件请求规则；连接池、DNS 与请求取消；系统下载与 WebView 能力 | 已作为 ETag 磁盘缓存与 README 图片拦截的规范依据落地；下载续传仍见第 5 节 |

### 3.1 FastGithub：节点优选与回退思路

- **借鉴**：
  - 「候选节点 + 延迟探测 + 失败回退」的整体思路 → `NetworkConfig` 的多镜像 / 多 API 反代 / 多候选 IP 测速排序与失败冷却；
  - 「解析结果测速 + 优选 IP」→ `GithubApi` 的自定义 `Dns`，仅对 `api.github.com` 返回测速通过的 IP，不改系统 DNS、不装证书；
  - `v2.7.2` 的连接池卫生参数 → 30 秒空闲回收、25 秒 HTTP/2 心跳，以及网络切换 / 测速刷新后的主动断连。
- **再设计**：候选 IP 请求 `/meta` 校验内容，排除"能握手但返回错误站点"的假 IP；直连 IP 失败后 30 秒内沉底并只定向重测 API IP；只读请求可在限流 / 5xx 时换线，写请求仅在连接未建立时换线；所有逻辑收敛在 App 内，不做系统级代理、TLS 中间人或系统服务。
- **未照搬**：系统代理 / 虚拟网卡、自签证书与 TLS 解密、开机自启服务等（违反项目边界，也扩大安全面）。

### 3.2 setube/github-chinese：场景化选源与加速源治理

- **借鉴**：
  - 源能力声明（`unsupportedHosts`）→ `network-config.json` 的 `scenes` 与 `skipHosts`，下载与头像只选声明支持对应场景且不跳过目标主机的镜像；
  - 多场景加速（Release / Raw / Gist / 图片）→ 星榜先落地下载与头像两个场景，README 图片已由 `ReadmeImageLoader` 落地；
  - 严格模板校验 → `DownloadStore.accelUrlError`：必须 https、≤200 字符、无空白与账号密码、拒绝 GitHub 自身域名、占位符最多一个且在域名之后、套用示例链接后域名不变；远程镜像、自定义地址、API 反代共用同一套规则并做等价去重；
  - 健康探测缓存与故障转移 → 本地测速 TTL（完整 6 小时 / 降级 15 分钟）、镜像连续失败 2 次冷却 30 分钟、头像镜像失败单独冷却 10 分钟；探测并发执行、失败不阻塞其他结果；
  - 图片加载失败经支持的镜像重取、带并发与缓存上限 → 头像改为直连与至多 2 个图片镜像并行竞速、立即取消败者，5MB 单图上限、文件头校验、内存 + 磁盘缓存；
  - 探测结果回来前使用已有排序（其"先展示默认源、测速后原地修正"的近似做法）→ 星榜用缓存排序 + 并发刷新合并实现，界面通过「运行状态」卡在测速完成后原地更新。
- **未照搬**：浏览器扩展的 DOM 注入、页面替换、按站点授权、服务端分类 / 自定义源管理界面、三层嵌套关注分组，以及面向网页界面的三万余条词典。
- **说明**：只借鉴设计思路与取舍，未复制其 TypeScript 源码；星榜使用 Kotlin + OkHttp 原生实现。

### 3.3 gh-proxy 系公益镜像：协议兼容与池化管理

- **借鉴**：
  - 公益镜像常见的多种拼接协议：前缀、`#release` 短路径、`#param` 参数式、`#noproto` 去协议前缀、`{url}` / `{url_raw}` 模板；
  - 「远程配置驱动镜像池」的运营方式：镜像清单放在仓库根目录 JSON，热更新后客户端重新测速，不用发版；
  - 匿名 API 反代同样使用镜像前缀拼接 `https://api.github.com/...`（只用于公开只读 GET）。
- **未照搬**：未复用其 Worker 代码；星榜只负责客户端选路，不运营公共镜像。默认镜像列表来自公开可用的公益服务，`network-config.json` 可随时替换；镜像能力以实测为准（见第 4 节）。

### 3.4 平台与规范依据

- **GitHub REST API 文档**：速率限制、搜索独立限额、条件请求（`ETag` / `If-None-Match`）与 304 规则——已落地的 ETag 磁盘缓存依据；
- **OkHttp**：自定义 `Dns`、连接池、`Call.cancel()`、请求取消与连接关闭——多线路换线与头像竞速的实现基础；
- **Android 平台**：`DownloadManager`（系统下载、断点续传、通知）、`WebViewClient.shouldInterceptRequest`——下载与 README 图片拦截的基础。

### 3.5 星榜自研 / 强化的部分

以下内容并非直接来自上述项目，而是在本项目内形成或强化的实现：

- 测速样本内容校验：下载镜像延迟探测与吞吐测速都校验 ZIP 文件头，`AccelTester` 同样校验，避免返回 200 拦截页的镜像排到最前；
- 2KB 延迟 + 前 4 名 256KB Range 吞吐的两段式测速，以及计费网络 / 省流量模式跳过吞吐；
- 启动四路并发测速、并发刷新合并、网络标识变化失效、全部失败保留上次结果；
- 头像「直连 + 至多 2 个图片镜像」并行竞速与败者立即取消、独立 10 分钟失败冷却、文件头白名单与 5MB 上限；
- 只读 GET 与写请求分离的换线策略、API IP 30 秒失败标记 + 8 秒定向重测、私有接口排除匿名反代；
- 对远程配置的模板 / 域名 / 占位符统一校验与等价镜像去重。

---

## 4. 镜像能力实测记录

测试时间：2026-12-31；测试环境为当前维护环境（非中国大陆网络），结果仅作配置参考，国内实际表现可能不同。更新镜像池前请按第 6 节清单重测并刷新本表日期。

| 能力 | gh-proxy.org | gh-proxy.com | api.gitproxy.dev | ghproxy.net | ghfast.top |
| --- | --- | --- | --- | --- | --- |
| 发布文件前缀 + Range 偏移（206 + `Content-Range`） | 支持 | 支持 | 支持 | 支持 | 超时 / 不可用 |
| 测速 APK（ZIP 文件头） | 支持 | 支持 | 支持 | 支持 | 超时 / 不可用 |
| 头像 `github.com/{user}.png` | 支持 | 支持 | 支持 | 不支持 | 超时 / 不可用 |
| README `raw.githubusercontent.com` 图片 | 支持 | 支持 | 支持 | 支持 | 超时 / 不可用 |
| `github.com/user-attachments/assets/...` 图片 | 支持 | 支持 | 支持 | 403 | 超时 / 不可用 |

结论：

- `network-config.json` 中声明 `scenes: ["image"]` 的 `gh-proxy.org`、`gh-proxy.com`、`api.gitproxy.dev` 三个镜像，可同时覆盖头像、README raw 图片与 user-attachments 图片；
- `ghproxy.net` 适合下载和 raw 图片，但不适合声明支持 `image`（头像与 user-attachments 不可用）；
- `ghfast.top` 在本次测试中均不可用，仍保留在默认兜底列表中以便网络变化后重新参与测速；若持续不可用可在下一次配置更新时移除。

---

## 5. 后续优化升级：借鉴地图

以下方向为已评估的升级参考；`0.12.4` 已落地 **ETag + 落盘缓存**、**README 图片拦截**、**PROBE 移出代码 + 兜底**、**Token 路由 host 白名单** 四项，`0.12.5` 借鉴 komi-store 落地 **URL 流量分类 + Token 目标主机复核**、**镜像目录变更通知**、**延迟探测两次取最小** 三项，（对应实现见第 2 节与 [TECHNICAL_DESIGN.md](./TECHNICAL_DESIGN.md) 第 6 / 8 / 9 章），表中以「已落地」标注；其余方向升级时优先从列出的来源看最新实现，再决定落地方式。

| 方向 | 优先级 | 去哪借鉴 | 看什么 / 落地要点 |
| --- | --- | --- | --- |
| **ETag + 落盘缓存**（已落地） | P0 | GitHub REST API 文档（条件请求、速率限制）；OkHttp Caching 文档；Android 应用私有目录 | 用 `If-None-Match` / `If-Modified-Since` 做条件请求，304 复用本地正文；核心 REST 的 304 不计入主配额（Search 独立限额需另行确认）。冷启动先展示磁盘旧数据（stale-while-revalidate），失败回退旧数据；缓存键包含 Token 哈希与 API 地址；注意部分镜像不转发条件请求头。 |
| **README 图片走 `shouldInterceptRequest` + 镜像**（已落地） | P0 | Android `WebViewClient.shouldInterceptRequest` 文档；[github-chinese](https://github.com/setube/github-chinese) 的 `src/core/image-accelerate.ts`、`src/shared/accelerate.ts`；本项目 `Avatars.kt` | 只拦截白名单 GitHub 图片主机（`raw.githubusercontent.com`、`github.com/user-attachments/` 等），外部图床保持直连；直连 + 至多 2 个 `image` 镜像并行竞速，校验 `image/*` 与文件头、单图上限、并发限制、内存 + 磁盘缓存；失败返回 `null` 交回 WebView；不携带 Token。 |
| **PROBE 移出代码 + 兜底**（已落地） | P1 | [github-chinese](https://github.com/setube/github-chinese) 的 `src/shared/source-health.ts`（探测缓存、并发合并）；本项目 `network-config.json` / `NetworkConfig.kt` | 把测速样本 URL 放进远程配置并保留编译期兜底；限制为 GitHub 域名、https、ZIP 文件头；某轮全部失败时切换兜底样本再测一轮；旧版本 App 忽略新字段。 |
| **Token 路由 host 白名单**（已落地，开启后含账号接口与写操作的白名单线路） | P1 | GitHub Docs（API 凭据安全建议）；本项目 `GithubApi.routesFor` | 编译期固定允许携带 Token 的镜像主机，远程配置新增的镜像只能匿名使用；Token 经镜像只用于公开只读 GET，写请求与私有接口只走直连或用户自定义 API 地址；自定义 API 地址视为用户显式信任。 |
| **URL 流量分类 + Token 目标主机复核**（已落地） | P1 | [komi-store](https://github.com/komi-store/komi-store) 的 `TrafficKind`、`MirrorRewriter.classify/shouldRewrite`；本项目 `TrafficKind.kt` | 按 URL 归类（release 资产 / raw / API / 附件 / 其他），下载、头像、README 图片、API 四处复用；只对 https 的 GitHub 主机做镜像重写；附加 `Authorization` 前复核原始目标主机仅限 `api.github.com` 或自定义 API，作为编译期白名单之外的第二道防线。 |
| **镜像目录变更通知**（已落地） | P1 | komi-store 的 `MirrorRemoved`、`MirrorRepositoryImpl`（目录缓存 + 偏好比对） | 持久化上一轮远程目录 `remote_catalog`，固定镜像被移除时恢复自动选择并在设置页提示一次；仅远程拉取成功时判断，避免临时失败误报。 |
| **延迟探测两次取最小**（已落地） | P2 | komi-store 的 `MirrorLatencyProbeImpl.bestOfTwo`（cold / warm 两次取最小） | 首轮保持全并发；仅对成功且 ≥ 350ms 的前 8 个节点并发 4 复测一次（单次 3.5s，仍校验 ZIP 头），取较小值；不做全量翻倍并发，避免拖慢刷新。 |
| **Release 资产智能匹配（后续）** | P2 | komi-store 的 `AssetVariant` / `AssetOwnership` / `assetPlatformOf` / `newestReleasePerPlatform`、`tools/asset-replay/` 回放语料 | 解决 monorepo 多 App、同 tag 多架构包选错；同 tag `digest` 变化识别为新构建。需先攒真实仓库语料做回放测试，并保留现有「找 .apk + 平台标签」兜底。 |
| **大文件断点续传 / 可选分段并发** | P2 | [aria2](https://github.com/aria2/aria2)（GPL-2.0，仅借鉴分块调度、控制文件与校验设计，不复制代码）；gh-proxy 系镜像的 Range 行为；Android `DownloadManager` / 前台服务 / MediaStore 文档 | 先实测镜像 `Accept-Ranges` 与 206 响应，未确认前不启用并发；优先实现大文件单流 `.part` 断点续传 + 跨镜像校验（长度 / ETag 一致才续传）；分段并发仅对 >20MB 可选开启、默认关闭；注意前台服务与 Android 14 `dataSync` 类型限制。 |
| **产品向增强** | P3 | [github-chinese](https://github.com/setube/github-chinese) 最新版本 | 附件下载次数展示、许可证中文名映射、中文 README 优先、中英对照、更新时间分档着色、翻译术语表、列表触底自动加载、设置导入导出（默认排除 Token / API Key）。先做低风险静态映射与展示类改动。 |
| **持续跟踪的仓库** | — | [FastGithub 社区分支](https://github.com/creazyboyone/FastGithub)（MIT）；[GitHub520](https://github.com/521xueweihan/GitHub520)；[hunshcn/gh-proxy](https://github.com/hunshcn/gh-proxy)；[setube/github-chinese](https://github.com/setube/github-chinese)；[komi-store/komi-store](https://github.com/komi-store/komi-store) | FastGithub 分支可看候选 IP 与探测策略；GitHub520 可看 IP / hosts 变化趋势（未声明许可证，仅作数据参考，不复制代码）；gh-proxy 的 issues 可看镜像协议变化与 Range 兼容问题；github-chinese 的 releases 可看新增加速与展示功能；komi-store 的 releases 可看多 forge、资产匹配与凭证加密的新实现。 |

**许可证提醒**：FastGithub、github-chinese、hunshcn/gh-proxy 均为 MIT，可借鉴实现并保留署名；GitHub520 未声明许可证，只作数据与思路参考；aria2 为 GPL-2.0，只借鉴设计思路，不将其代码并入本项目（项目为 MIT）。

---

## 6. 定期维护清单

建议每月或每次发版前执行一遍，并把实测日期和结果更新到第 4 节：

1. **镜像能力复测**：至少覆盖头像、README raw 图片、user-attachments 图片与 Range 偏移四项，结果记入表格；失效镜像从 `network-config.json` 移除或调整 `scenes` / `skipHosts`，并递增配置 `version`（旧 App 会忽略新字段）。
2. **测速样本检查**：确认 `network-config.json` 的 `probe.url` 仍可访问且为有效 ZIP，并核对内置兜底样本至少 2 个可用；更换样本时递增配置 `version`。
3. **上游规则检查**：查看 GitHub REST API 文档的速率限制与条件请求规则、GitHub Changelog 是否影响匿名配额或搜索限额。
4. **安全与签名复核**：确认 `tokenViaMirror` 默认仍为关闭、编译期 Token host 白名单未被扩大、远程配置中没有令牌 / 密钥、新增镜像未绕过模板校验与自身域名校验；核对 README「签名指纹」与 `apksigner verify --print-certs` 输出一致；确认 Token / 翻译 Key 在 SharedPreferences 中以 `enc:v1:` 开头（未因 Keystore 降级回退明文如需排查）。
5. **文档同步**：加速策略、配置字段或镜像清单变化时，同时更新本文件、[TECHNICAL_DESIGN.md](./TECHNICAL_DESIGN.md) 第 6 / 7 章与 [README.md](../README.md) 的「网络与加速」摘要。

参考复测命令（把主机替换为待测镜像）：

```bash
# 头像（应返回图片）
curl -sL -r 0-1 -o /dev/null -w '%{http_code} %{content_type}\n' \
  'https://gh-proxy.org/https://github.com/mosekeji.png?size=160'
# README raw 图片
curl -sL -r 0-1 -o /dev/null -w '%{http_code} %{content_type}\n' \
  'https://gh-proxy.org/https://raw.githubusercontent.com/github/explore/main/topics/android/android.png'
# Release 文件 Range 偏移（应返回 206 与 Content-Range）
curl -sL -r 1000000-1001999 -o /dev/null -w '%{http_code} %header{content-range}\n' \
  'https://gh-proxy.org/https://github.com/mosekeji/github-app-store/releases/download/v0.12.3/xingbang-v0.12.3.apk'
```

---

## 7. 参考链接

- FastGithub（社区维护分支）：<https://github.com/creazyboyone/FastGithub>（原 `dotnetcore/FastGithub` v2.7.2 为后续关注来源，原仓库当前不可访问）
- setube/github-chinese：<https://github.com/setube/github-chinese>
- komi-store/komi-store：<https://github.com/komi-store/komi-store>
- hunshcn/gh-proxy：<https://github.com/hunshcn/gh-proxy>
- GitHub520：<https://github.com/521xueweihan/GitHub520>
- aria2：<https://github.com/aria2/aria2>
- GitHub REST API 文档：<https://docs.github.com/en/rest/using-the-rest-api>
- OkHttp：<https://square.github.io/okhttp/>
- Android `WebViewClient.shouldInterceptRequest`：<https://developer.android.com/reference/android/webkit/WebViewClient#shouldInterceptRequest(android.webkit.WebView,%20android.webkit.WebResourceRequest)>
- Android `DownloadManager`：<https://developer.android.com/reference/android/app/DownloadManager>

---

*本文档与代码同步维护；如发现镜像失效或有更好的开源实现，欢迎在仓库提交 Issue / PR。*
