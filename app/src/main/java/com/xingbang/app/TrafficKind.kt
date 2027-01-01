package com.xingbang.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 按 URL 判定流量类型：把「镜像能力声明（scenes / skipHosts）」与「请求本身的性质」对齐，
 * 供下载、头像、README 图片与 API 四个调用点复用，避免把 API 请求、带 Token 的请求
 * 或非 GitHub 地址误交给镜像处理。
 *
 * 借鉴 komi-store 的 TrafficKind / MirrorRewriter.classify 思路，规则与既有判断保持等价：
 * 只做归类与白名单校验，不改变任何既有选路顺序。
 */
internal enum class TrafficKind {
    /** 仓库 Release 资产：github.com/{owner}/{repo}/releases/download/... 以及 objects/release-assets 域。 */
    RELEASE_ASSET,

    /** raw 文件：raw.githubusercontent.com 或 github.com/.../raw|blob/（README 图片也走这里）。 */
    RAW_FILE,

    /** GitHub 接口：api.github.com。 */
    API,

    /** 仓库附件：github.com/user-attachments/... 等。 */
    USER_ATTACHMENT,

    /** 其他 github.com 页面。 */
    WEB,

    /** 非 GitHub 地址。 */
    OTHER
}

internal object TrafficClassifier {
    fun classify(url: String): TrafficKind {
        val u = runCatching { url.toHttpUrlOrNull() }.getOrNull() ?: return TrafficKind.OTHER
        val host = u.host.lowercase()
        val path = u.encodedPath
        return when {
            host == "api.github.com" -> TrafficKind.API
            host == "raw.githubusercontent.com" || host == "user-images.githubusercontent.com" -> TrafficKind.RAW_FILE
            host == "objects.githubusercontent.com" || host == "release-assets.githubusercontent.com" -> TrafficKind.RELEASE_ASSET
            host == "github.com" && path.startsWith("/user-attachments/") -> TrafficKind.USER_ATTACHMENT
            host == "github.com" && path.contains("/releases/download/") -> TrafficKind.RELEASE_ASSET
            host == "github.com" && (path.contains("/raw/") || path.contains("/blob/")) -> TrafficKind.RAW_FILE
            host == "github.com" -> TrafficKind.WEB
            else -> TrafficKind.OTHER
        }
    }

    /** 是否允许被镜像重写 / 加速：只放行 https 的 GitHub 主机，非 GitHub 地址一律直连。 */
    fun isMirrorableUrl(url: String): Boolean {
        val u = runCatching { url.toHttpUrlOrNull() }.getOrNull() ?: return false
        if (u.scheme != "https") return false
        val host = u.host.lowercase()
        return host == "github.com" || host.endsWith(".githubusercontent.com")
    }

    /** README 图片拦截范围：与既有 shouldInterceptRequest 判断保持一致。 */
    fun isReadmeImageUrl(url: String): Boolean {
        val u = runCatching { url.toHttpUrlOrNull() }.getOrNull() ?: return false
        if (u.scheme != "https") return false
        val host = u.host.lowercase()
        return when {
            host == "raw.githubusercontent.com" -> true
            host == "user-images.githubusercontent.com" -> true
            host == "github.com" -> u.encodedPath.startsWith("/user-attachments/")
            else -> false
        }
    }

    /** 头像等 githubusercontent 图片主机（与 AvatarLoader 的判断一致）。 */
    fun isAvatarUrl(url: String): Boolean {
        val u = runCatching { url.toHttpUrlOrNull() }.getOrNull() ?: return false
        return u.scheme == "https" && u.host.lowercase().endsWith("githubusercontent.com")
    }

    /**
     * 是否允许向该请求附带 Authorization：仅 api.github.com 或用户显式配置的自定义 API 主机。
     * 与路由白名单（编译期可信镜像）叠加形成第二道防线：即使某条路径把 URL 改到了别的主机，
     * 令牌也不会被带出去。注意判断的是原始目标地址，而不是镜像重写后的地址。
     */
    fun allowsAuthorization(targetUrl: String, customApiHost: String?): Boolean {
        val u = runCatching { targetUrl.toHttpUrlOrNull() }.getOrNull() ?: return false
        if (u.scheme != "https") return false
        val host = u.host.lowercase()
        if (host == "api.github.com") return true
        return !customApiHost.isNullOrBlank() && host == customApiHost.lowercase()
    }
}
