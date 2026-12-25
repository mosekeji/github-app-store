# GitHub 应用商店（星榜）

一个应用商店式的 Android GitHub 客户端：首页是热门项目排行榜，按分类浏览，打开项目直接看 README，并在应用内选择 Release 文件下载。

> 本项目是非官方客户端，与 GitHub, Inc. 无任何关联。

## 功能

- **热门榜单**：日 / 周 / 月榜切换，支持搜索项目
- **分类浏览**：18 个编辑分类，分类内按热度排行
- **项目详情**：顶部一键「下载 Release」，正文渲染 README（支持徽章、图片、代码块）
- **Release 下载**：选择版本与文件，带平台标签与推荐标记
- **下载管理**：进度、速度、暂停 / 继续、取消、断点续传；完成后保存到系统下载目录 `Download/星榜/<owner>/<repo>/<tag>/<file>`
- **下载加速**：直连、第三方镜像、自定义加速代理地址（可单独设置并测试）
- **我的**：Token 登录 GitHub，查看账号信息，管理自己的仓库（新建、修改、删除、Star、发布 Release）

## 技术栈

- Kotlin + Jetpack Compose（Material 3）
- minSdk 26 / targetSdk 35
- OkHttp 4.12
- 本地 `SharedPreferences` 保存设置与下载记录
- README 使用内置 `marked` + `DOMPurify` 在 WebView 中安全渲染

## 构建

需要 JDK 17 与 Android SDK（compileSdk 35）。

```bash
./gradlew assembleDebug       # 调试包
./gradlew assembleRelease     # 发布包
```

产物位置：`app/build/outputs/apk/`。

> 当前 Release 使用 debug 签名，正式发布前请替换为自己的 keystore。

## 网络说明

- 元数据默认直连 GitHub API，也可在「设置」中填写 GitHub Token 提升配额。
- Release 文件下载支持自定义加速代理：前缀拼接（如 `https://gh-proxy.org/` + 原始 URL）或 `{url}` 模板；失败自动回退直连。
- 不内嵌 VPN / 全局代理，不修改系统 hosts 或 DNS。

## 下载

在 [Releases](../../releases) 页面下载最新 APK。

## 许可证

MIT
