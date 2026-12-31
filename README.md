<p align="center"><img src="./docs/icon.png" width="112" alt="星榜图标"></p>

# GitHub 星榜

![星榜 · GitHub 应用商店 宣传海报](./docs/poster.png)

GitHub 星榜是一个应用商店式的 Android GitHub 客户端：首页是热门项目排行榜，顶部标签按分类筛选，打开项目直接看 README，并在应用内选择 Release 文件下载。

> 本项目是非官方客户端，与 GitHub, Inc. 无任何关联。

- GitHub：<https://github.com/mosekeji/github-app-store>
- 码云镜像：<https://gitee.com/mstf/github-app-store>
- 安装包下载：见下方「下载」

## 功能

- **热门榜单**：日 / 周 / 月榜切换，支持搜索项目，支持下拉刷新
- **分类筛选**：18 个编辑分类，首页顶部分类标签按 topic 筛选榜单
- **项目详情**：顶部一键「下载 Release」，右上角支持「分享项目」与「在浏览器打开」；正文渲染 README（徽章、图片、代码块），支持下拉刷新
- **项目图标**：列表与详情优先显示项目所属账号的 GitHub 头像；直连与支持图片的镜像并行竞速（不携带 Token），全部失败时回退为项目首字母或汉字
- **项目打星**：详情页项目简介区提供 Star 按钮，自动读取当前账号是否已 Star，避免重复打星；未登录时按钮置灰，点击提示先登录
- **项目关注**：本地书签式关注，不需要登录，仅保存在本机（最多 200 个）；底部「关注」Tab 按最近更新时间倒序展示，最新发布更新的项目排在最前（进入页面自动刷新快照，10 分钟节流，也可点「刷新」手动更新），卡片右下角显示最近更新时间（pushedAt，超过 30 天显示日期）；支持在关注页导出 / 导入 JSON 备份（自动去重合并，换机可恢复）；项目卡片长按可关注 / 取消关注（榜单卡片显示蓝色书签角标），详情页简介区 Star 旁可关注 / 取消关注
- **项目分享**：详情页顶部「分享项目」调起系统分享，分享内容包含项目名称、仓库地址与项目描述（无描述时省略该行）
- **Release 版本与更新日志**：下载弹层按版本堆叠成卡片，默认展开最新版本的更新日志，点软件名可展开 / 收起各版本日志；只有点右侧独立的「下载」按钮才会下载，文件带平台标签与推荐标记
- **下载管理**：进度、速度、取消、断点续传；失败自动切换下一条加速线路；完成后保存到系统下载目录 `Download/星榜/<owner>/<repo>/<tag>/<file>`，带 `digest` 的 Release 资产下载完成后按 SHA-256 校验并显示结果
- **自动加速线路**：每次启动拉取远程 `network-config.json` 并测速，先用 2KB 探测延迟并校验返回文件头必须是 ZIP（拦截页 / 错误页不会被排到最前），再对前 4 名用 Range 实测 256KB 吞吐；镜像按 `scenes` 声明支持下载 / 头像，失败自动回退、连续失败 2 次冷却 30 分钟，可手动固定镜像，直连永远保底；测速样本由远程配置 `probe` 指定，并内置多个兜底样本轮换，避免单个样本失效导致集体测速失败
- **连接与恢复**：`api.github.com` 直连失败时把当前 IP 记 30 秒失败并只重测 API IP 候选（8 秒节流），下一个请求直接换候选；OkHttp 连接池 30 秒回收空闲连接、25 秒 HTTP/2 心跳，切换 Wi-Fi / 移动网络后主动丢弃旧连接
- **API 加速与缓存**：启动时测速 `api.github.com` 候选 IP 与匿名 API 反代，直连不通时自动切换；公开只读结果落盘缓存并用 ETag / Last-Modified 条件请求，304 复用正文、断网或限流时回退旧数据，改善冷启动与匿名配额；填写 Token 后公开只读请求仍保留匿名反代兜底。带 Token 的请求默认走直连或自定义 API 地址，手动开启「经加速线路转发 Token」后仅走编译期白名单内的可信镜像（`gh-proxy.org` / `gh-proxy.com`），远程配置新增的镜像始终只能匿名使用
- **README 图片加速**：WebView 通过 `shouldInterceptRequest` 拦截 GitHub 图片主机（`raw.githubusercontent.com`、`github.com/user-attachments/`、`user-images.githubusercontent.com`），直连与至多两个支持图片的镜像并行竞速，校验图片文件头并做内存 + 磁盘缓存；不命中或全部失败时回退原链接，不携带 Token
- **项目汉化**：自动检测项目语言，非中文项目的 README 与描述翻译为中文（保留 Markdown 结构、代码块与链接）；打开详情先显示原文，译文分批并行翻译完成后自动替换，可在设置中关闭
- **下载加速**：直连、第三方镜像、自定义加速代理地址（可单独设置并测试，优先级最高）
- **我的**：Token 登录 GitHub，查看账号信息，管理自己的仓库（新建、修改、删除、Star、发布 Release）
- **设置**：顶部锚点标签可跳转到「接口线路 / 下载线路 / 项目汉化 / 存储与下载 / 关于」；分组标题加粗加大并配图标，长说明折叠为「展开」；下载镜像列表默认折叠，点右侧按钮展开；翻译引擎选中「自定义 API」时才显示接口地址、Key 与模型配置
- **版本更新**：每次启动检查新版本并弹窗提示，安装包走内置下载器；「设置 → 关于 → 版本」可手动检查，更新源支持码云（默认）与 GitHub；选 GitHub 时并行竞速官方接口与可信 API 反代，主源不可用时自动回退并在结果中注明原因

## 技术方案

完整的架构、功能细节、选路与翻译流程、发布流程见 [docs/TECHNICAL_DESIGN.md](./docs/TECHNICAL_DESIGN.md)，内含原理示意图（`docs/tech/`）与界面截图（`docs/screenshots/`）。

加速方案的总体设计、借鉴的开源项目（FastGithub、github-chinese、gh-proxy 等）、镜像实测记录与后续升级参考见 [docs/ACCELERATION.md](./docs/ACCELERATION.md)。功能变化时直接同步修订上述文档正文。

## 技术栈

- Kotlin + Jetpack Compose（Material 3）
- minSdk 26 / targetSdk 35
- OkHttp 4.12、SwipeRefreshLayout
- 本地 `SharedPreferences` 保存设置、下载记录与网络测速结果
- README 使用内置 `marked` + `DOMPurify` 在 WebView 中安全渲染

## 构建

需要 JDK 17 与 Android SDK（compileSdk 35）。

```bash
./gradlew assembleDebug       # 调试包
./gradlew assembleRelease     # 发布包
```

产物位置：`app/build/outputs/apk/`。

> 当前 Release 使用 debug 签名，正式发布前请替换为自己的 keystore。

## 网络与加速

- **API 线路自动切换**：App 启动时在本地测速 `api.github.com` 的候选 IP（只改本 App 的解析结果，不修改系统 DNS、不安装证书）与匿名 API 反代。请求按「自定义 API 地址 → 直连（优选 IP）→ 匿名公共反代」依次尝试，连不上或遇到限流/5xx 自动换下一条。**填写 Token 后**：公开只读接口（首页、搜索、README、Release 列表）仍会使用匿名反代兜底，不会因直连失败导致整个应用报错；账号/私有仓库等带 Token 的请求默认只走直连或自定义 API 地址，只有开启「经加速线路转发 Token」后才会经公共反代转发，且仅限编译期白名单内的可信镜像（`gh-proxy.org` / `gh-proxy.com`），远程热更新新增的镜像始终匿名使用（令牌可能被线路方看到，请自行评估风险，可在设置中关闭）。公开只读响应另有 ETag / Last-Modified 落盘缓存：命中 304 复用正文，断网、限流或 5xx 时回退未过期的旧数据。
- 元数据默认直连 GitHub API，也可在「设置」中填写 GitHub Token 提升配额，或填写兼容 GitHub REST 的 API 反代地址。
- **自动线路**：App 每次启动并发拉取仓库根目录的 [`network-config.json`](./network-config.json)（码云 → GitHub → jsDelivr，任一可用即可），校验后逐个用小文件探测延迟并排序；远程配置可随时热更新，无需发版。配置支持 `scenes`（`download` / `image`）声明镜像能力、`skipHosts` 声明不转发的目标主机；下载镜像、自定义地址与 API 反代都必须通过严格校验（仅 `https://`、不含账号密码、非 GitHub 自身域名、模板最多一个占位符且不改变目标域名）。`probe` 字段可热更新测速样本（必须是 github.com 域下 `.apk` / `.zip` 的 https 地址），App 另内置多个兜底样本，某轮全部失败时自动轮换下一个样本重测，消除固定样本失效导致的集体测速失败。
- **下载选路顺序**：自定义加速地址 → 测速最快的公共镜像（仅声明支持下载场景）→ … → GitHub 直连。某条线路失败时，下载任务自动切到下一条重新入队。
- **头像加速**：头像直连与至多两个声明支持 `image` 的镜像并行竞速，先返回有效图片者胜出，其余请求立即取消；网络并发上限 4、单张上限 5MB、单镜像失败冷却 10 分钟且不影响其下载用途，可在设置中关闭。
- **README 图片拦截**：WebView 通过 `shouldInterceptRequest` 拦截 GitHub 图片主机，直连与至多两个 `image` 场景镜像并行竞速，校验图片文件头、单张 5MB，并有内存 8MB / 磁盘 150 张（20MB）缓存；未命中或全部失败时回退原链接，不携带 Token。
- **断点续传**：同一线路的下载由系统 DownloadManager 负责，网络中断后会从断点继续；切换线路重试时从头下载。
- **失败恢复**：直连 `api.github.com` 失败时按 IP 记 30 秒失败并只重测 API IP 候选（8 秒节流），成功后清空线路健康记忆；网络切换或测速刷新后丢弃 OkHttp 旧连接。
- 不内嵌 VPN / 全局代理，不修改系统 hosts 或 DNS。
- **开源借鉴与持续跟踪**：加速方案的总体结构、各项设计来自哪些开源项目、镜像能力实测与后续优化去哪里参考，统一记录在 [docs/ACCELERATION.md](./docs/ACCELERATION.md)。

## 下载

- GitHub Releases：<https://github.com/mosekeji/github-app-store/releases>
- 码云发行版：<https://gitee.com/mstf/github-app-store/releases>

## 许可证

MIT
