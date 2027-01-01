package com.xingbang.app

import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ApiException(val status: Int, message: String) : IOException(message)

object GithubApi {
    private val UA get() = "Xingbang/${BuildConfig.VERSION_NAME} (Android; https://github.com)"
    private const val CANONICAL = "https://api.github.com"

    /**
     * 应用内 DNS（借鉴 FastGithub「解析结果测速 + 优选 IP」的思路，但不改系统 DNS、不装证书）：
     * api.github.com 只返回测速选出的首选 IP，失败后由上层立刻切到反代线路，
     * 不再在同一个直连线路里逐个 IP 等超时（SNI 阻断时换 IP 无效）。
     */
    /** 最近一次 DNS 选中的 api.github.com 直连 IP，用于请求失败时上报具体 IP。 */
    @Volatile
    private var currentApiIp: String? = null

    private val githubDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (hostname == "api.github.com") {
                val ip = runCatching { NetworkConfig.apiIpCandidates().firstOrNull() }.getOrNull()
                if (!ip.isNullOrBlank()) {
                    val parsed = runCatching { InetAddress.getByName(ip) }.getOrNull()
                    if (parsed != null) {
                        currentApiIp = ip
                        return listOf(parsed)
                    }
                }
                currentApiIp = null
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    /**
     * 连接池卫生（借鉴 FastGithub v2.7.2）：
     * 30 秒回收空闲连接、25 秒 HTTP/2 心跳，避免网络抖动后残留半开连接；
     * 网络切换或测速刷新后调用 evictConnections() 主动丢弃旧连接。
     */
    private val client = OkHttpClient.Builder()
        .dns(githubDns)
        .connectionPool(ConnectionPool(5, 30, TimeUnit.SECONDS))
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .callTimeout(50, TimeUnit.SECONDS)
        .build()

    /** 丢弃连接池中的旧连接，让后续请求用新网络/新候选 IP 重新建连。 */
    fun evictConnections() {
        runCatching { client.connectionPool.evictAll() }
    }

    /**
     * 关注列表批量刷新专用的短超时客户端：共用连接池与 DNS，但单次请求最多等 10 秒，
     * 避免批量刷新时被某条慢线路拖住整个页面。
     */
    private val quickClient = client.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private data class CacheEntry(val value: Any, val at: Long)
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private const val CACHE_TTL = 5 * 60 * 1000L

    /**
     * 编译期白名单：只有这些镜像主机允许携带 Authorization。
     * 远程 network-config.json 新增的镜像即使被填进 api_mirrors，也只能匿名使用，不能接触 Token。
     */
    private val TRUSTED_TOKEN_MIRROR_HOSTS = setOf("gh-proxy.org", "gh-proxy.com")

    /** 清除内存缓存；clearDisk=true 用于退出登录 / 切换账号时一并清理磁盘缓存（含私有仓库数据）。 */
    fun clearCache(clearDisk: Boolean = false) {
        cache.clear()
        if (clearDisk) ApiDiskCache.clear()
    }

    private fun scopeKey(url: String): String =
        "${SettingsStore.githubToken.hashCode()}|${SettingsStore.normalizedApiBase}|$url"

    /** 弱网 / 限流 / 服务端异常时允许回退磁盘旧快照；404、401 等真实结果不回退。 */
    private fun canUseStale(e: Exception): Boolean = when (e) {
        is ApiException -> e.status == 0 || e.status == 403 || e.status == 429 || e.status >= 500
        is IOException -> true
        else -> false
    }

    /**
     * 读接口的 L1 内存缓存 + L2 磁盘缓存（ETag / Last-Modified 条件请求）：
     * - 内存命中（5 分钟内）直接返回；
     * - 否则带 If-None-Match / If-Modified-Since 请求，304 复用磁盘正文并刷新时间戳；
     * - 200 重新解析并落盘；非强制刷新时，弱网 / 限流 / 5xx 回退未过期的旧快照。
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> cachedJson(url: String, force: Boolean, parse: (String) -> T): T {
        // 把 Token 与 API 地址纳入缓存键：切换账号、填写/清空 Token 或改自定义 API 后自然失效。
        val scope = scopeKey(url)
        val now = System.currentTimeMillis()
        if (!force) {
            val hit = cache[scope]
            if (hit != null && now - hit.at < CACHE_TTL) return hit.value as T
        }
        val disk = ApiDiskCache.read(scope)
        val headers = if (disk != null) {
            buildMap {
                disk.etag?.let { put("If-None-Match", it) }
                disk.lastModified?.let { put("If-Modified-Since", it) }
            }
        } else emptyMap()
        try {
            execute(url, headers = headers).use { response ->
                if (response.code == 304 && disk != null) {
                    val value = runCatching { parse(disk.body) }.getOrNull()
                    if (value != null) {
                        ApiDiskCache.touch(scope)
                        cache[scope] = CacheEntry(value, System.currentTimeMillis())
                        return value
                    }
                    // 本地缓存损坏：删除后用普通 GET 重取一次，避免每次条件请求都得到 304 却解析失败。
                    ApiDiskCache.remove(scope)
                    cache.remove(scope)
                    execute(url).use { plain ->
                        check(plain)
                        val body = plain.body?.string() ?: ""
                        val parsed = parse(body)
                        cache[scope] = CacheEntry(parsed, System.currentTimeMillis())
                        if (plain.code == 200) {
                            ApiDiskCache.write(scope, body, plain.header("ETag"), plain.header("Last-Modified"))
                        }
                        return parsed
                    }
                }
                check(response)
                val body = response.body?.string() ?: ""
                val value = parse(body)
                cache[scope] = CacheEntry(value, System.currentTimeMillis())
                if (response.code == 200) {
                    ApiDiskCache.write(scope, body, response.header("ETag"), response.header("Last-Modified"))
                }
                return value
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (!force && disk != null && !disk.isExpired() && canUseStale(e)) {
                val fallback = runCatching { parse(disk.body) }.getOrNull()
                if (fallback != null) return fallback
                ApiDiskCache.remove(scope)
            }
            if (e is ApiException && (e.status == 404 || e.status == 410 || e.status == 401)) {
                cache.remove(scope)
                ApiDiskCache.remove(scope)
            }
            throw e
        }
    }

    /** 仅读取磁盘快照，供界面冷启动时先展示旧数据，再由正常请求刷新。 */
    private fun diskBody(url: String): String? = ApiDiskCache.read(scopeKey(url))?.body

    /**
     * 一条 API 线路：base 为自定义 API 地址或直连地址；prefix=true 时为镜像/反代前缀拼接。
     * sendToken 表示该线路是否允许携带 Authorization（公共反代默认只能匿名请求）。
     */
    private data class Route(
        val label: String,
        val base: String,
        val prefix: Boolean,
        val sendToken: Boolean = true
    ) {
        fun resolve(canonical: String): String =
            if (prefix) base + canonical else base + canonical.removePrefix(CANONICAL)
    }

    /** 统一生成规范 URL（https://api.github.com/...），实际请求时再按候选线路映射。 */
    private fun apiUrl(path: String, vararg query: Pair<String, String>): String {
        val builder = (CANONICAL + path).toHttpUrlOrNull()?.newBuilder()
            ?: throw ApiException(0, "API 地址无效：$CANONICAL")
        query.forEach { (k, v) -> builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    private fun customBase(): String {
        val base = runCatching { SettingsStore.normalizedApiBase }.getOrDefault(CANONICAL)
        return if (base == CANONICAL) "" else base
    }

    /** 账号/私有类接口强制只走可信线路，绝不交给公共反代。 */
    private fun isPrivateApi(canonical: String): Boolean {
        val path = canonical.removePrefix(CANONICAL)
        return path.startsWith("/user") || path.startsWith("/notifications") ||
            path.startsWith("/applications") || path.startsWith("/app/") ||
            path.startsWith("/installation") || path.startsWith("/gists")
    }

    /** 运行期线路健康记忆：true=本次运行成功过，false=失败过；没有记录表示未知。 */
    private val routeHealth = ConcurrentHashMap<String, Boolean>()

    /** 测速结果刷新后清空线路健康记录，让新排序生效。 */
    fun clearRouteHealth() {
        routeHealth.clear()
    }

    private fun routeKey(r: Route): String =
        (if (r.prefix) "p:" else "d:") + r.base + (if (r.sendToken) "+t" else "-a")

    /**
     * 候选线路：
     * 1. 自定义 API 地址（用户自己填的，可信，可携带 Token）
     * 2. 直连 api.github.com（配合优选 IP 的 OkHttp Dns，可携带 Token）
     * 3. 未登录或公开只读接口：匿名公共 API 反代（不携带 Token）
     * 4. 开关「Token 经加速线路」开启且带 Token 时：追加可携带 Token 的公共反代
     *
     * 顺序不再固定为「直连优先」：启动探测发现直连不可用时匿名反代排前面；
     * 再叠加运行期成功/失败记忆（失败过的排最后、成功过的排最前），
     * 避免每次请求都先在不通的直连上等到超时，详情页因此变快。
     */
    private fun routesFor(canonical: String, hasToken: Boolean, write: Boolean): List<Route> {
        val custom = ArrayList<Route>()
        val others = ArrayList<Route>()
        val customBase = customBase()
        val isCustom = customBase.isNotEmpty() && customBase.startsWith("https://")
        if (isCustom) {
            custom.add(Route("自定义 API", customBase, false, sendToken = true))
        }
        val direct = Route("直连", CANONICAL, false, sendToken = true)
        val mirrors = runCatching { NetworkConfig.apiMirrorOrder() }.getOrDefault(emptyList())
            .filter { it.startsWith("https://") && it.length <= 200 }
        val anonMirrors = if (!write && !isPrivateApi(canonical)) {
            mirrors.map { prefix ->
                Route(prefix.toHttpUrlOrNull()?.host ?: prefix, prefix, true, sendToken = false)
            }
        } else emptyList()
        // 带 Token 的镜像线路：仅当用户明确开启「经加速线路转发 Token」时启用，
        // 且只允许编译期白名单内的可信镜像主机；远程配置新增的镜像永远只能匿名使用。
        // 保留私有接口（如「我的」/user、/user/repos）与写操作经白名单镜像转发的能力，
        // 否则直连被阻断的网络里账号页与打星、建仓等操作会整体不可用。
        val tokenMirrors = if (hasToken && SettingsStore.tokenViaMirror) {
            mirrors.mapNotNull { prefix ->
                val host = prefix.toHttpUrlOrNull()?.host?.lowercase() ?: return@mapNotNull null
                if (host !in TRUSTED_TOKEN_MIRROR_HOSTS) return@mapNotNull null
                Route("$host（令牌）", prefix, true, sendToken = true)
            }
        } else emptyList()

        // 启动探测（或上次探测缓存）认为直连不可用时，匿名反代优先；否则直连优先。
        // 直连可用 = 系统 DNS 探测通过 或 至少有一个测速通过的 api.github.com 候选 IP。
        val directUsable = runCatching { NetworkConfig.directApiUsable() }.getOrDefault(true)
        if (directUsable || anonMirrors.isEmpty()) {
            others.add(direct)
            others.addAll(anonMirrors)
        } else {
            others.addAll(anonMirrors)
            others.add(direct)
        }
        others.addAll(tokenMirrors)

        return (custom + others)
            .sortedWith(
                compareBy<Route> {
                    when (routeHealth[routeKey(it)]) {
                        true -> 0
                        null -> 1
                        else -> 2
                    }
                }.thenBy { if (isCustom && it.base == customBase) 0 else 1 }
            )
            .distinctBy { routeKey(it) }
    }

    /** 403 限流 / 429 / 5xx 时换下一条线路再试（仅只读请求会多线路）。 */
    private fun shouldFailover(code: Int): Boolean = code == 403 || code == 429 || code >= 500

    /** 是否直连 api.github.com 的线路（反代前缀与自定义地址不算）。 */
    private fun isDirectRoute(route: Route): Boolean = !route.prefix && route.base == CANONICAL

    private fun isCanceled(e: Throwable?, call: okhttp3.Call? = null): Boolean {
        if (call?.isCanceled() == true) return true
        if (e is kotlinx.coroutines.CancellationException) return true
        val msg = e?.message?.lowercase() ?: return false
        // OkHttp 主动取消时抛 IOException("Canceled")；"Socket closed" 可能是真实断连，仅在调用已标记取消时才算取消。
        return msg.contains("canceled") || msg.contains("cancelled")
    }

    /** 直连 TLS 握手失败先标记阻断，再后台重测；取消请求不触发。 */
    private fun noteRouteFailure(route: Route, e: IOException) {
        if (isCanceled(e)) return
        if (e is SSLException && isDirectRoute(route)) {
            NetworkConfig.markDirectBlocked()
        }
        NetworkConfig.requestAutoRefresh()
    }

    /** 连接阶段就失败的异常，请求尚未发到服务端，重试不会造成写操作重复执行。 */
    private fun isConnectFailure(e: IOException): Boolean =
        e is ConnectException || e is UnknownHostException || e is NoRouteToHostException || e is SSLException ||
            (e is SocketTimeoutException && (e.message?.contains("connect", ignoreCase = true) == true))

    /** 附加 Authorization 前的第二道校验：只允许原始目标为 api.github.com 或自定义 API 主机。 */
    private fun allowsAuth(targetUrl: String): Boolean {
        val customHost = runCatching { customBase().toHttpUrlOrNull()?.host }.getOrNull()
        return TrafficClassifier.allowsAuthorization(targetUrl, customHost)
    }

    private fun newRequest(
        url: String,
        accept: String = "application/vnd.github+json",
        tokenOverride: String? = null,
        headers: Map<String, String> = emptyMap(),
        authTarget: String = url
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", "2022-11-28")
        headers.forEach { (k, v) -> builder.header(k, v) }
        val token = (tokenOverride ?: SettingsStore.githubToken).trim()
        if (token.isNotEmpty() && allowsAuth(authTarget)) builder.header("Authorization", "Bearer $token")
        return builder.build()
    }

    private fun execute(
        url: String,
        accept: String = "application/vnd.github+json",
        tokenOverride: String? = null,
        headers: Map<String, String> = emptyMap()
    ): Response {
        val token = (tokenOverride ?: SettingsStore.githubToken).trim()
        val routes = routesFor(url, hasToken = token.isNotEmpty(), write = false)
        var firstError: IOException? = null
        var lastResponse: Response? = null
        for ((index, route) in routes.withIndex()) {
            val finalUrl = route.resolve(url)
            val routeToken = if (route.sendToken) tokenOverride else ""
            val request = try {
                newRequest(finalUrl, accept, routeToken, headers, authTarget = url)
            } catch (e: IllegalArgumentException) {
                throw ApiException(0, "请求地址无效：${e.message ?: finalUrl}")
            }
            val call = client.newCall(request)
            val response = try {
                call.execute()
            } catch (e: IOException) {
                routeHealth[routeKey(route)] = false
                if (firstError == null) firstError = e
                if (!isCanceled(e, call) && isDirectRoute(route)) {
                    NetworkConfig.reportApiIpFailure(currentApiIp)
                }
                if (!isCanceled(e, call) && isConnectFailure(e)) noteRouteFailure(route, e)
                continue
            }
            if (isDirectRoute(route)) NetworkConfig.reportApiIpSuccess(currentApiIp)
            if (index < routes.lastIndex && shouldFailover(response.code)) {
                routeHealth[routeKey(route)] = false
                lastResponse?.close()
                lastResponse = response
                continue
            }
            routeHealth[routeKey(route)] = true
            lastResponse?.close()
            return response
        }
        lastResponse?.let { return it }
        if (firstError != null && !isCanceled(firstError)) NetworkConfig.requestAutoRefresh()
        val detail = firstError?.message ?: "请检查网络"
        val tried = if (routes.size > 1) {
            "（已自动尝试 ${routes.size} 条线路：${routes.joinToString(" / ") { it.label }}）"
        } else ""
        throw ApiException(0, "网络连接失败：$detail$tried")
    }

    /**
     * 发送带 JSON 请求体的写操作（POST / PATCH / PUT / DELETE）。
     * 只在「连接尚未建立」的失败（不会已到达服务端）时换下一条线路，避免写操作重复执行。
     */
    private fun executeJson(
        method: String,
        url: String,
        body: JSONObject? = null,
        tokenOverride: String? = null
    ): Response {
        val token = (tokenOverride ?: SettingsStore.githubToken).trim()
        val routes = routesFor(url, hasToken = token.isNotEmpty(), write = true)
        val payload = (body ?: JSONObject()).toString()
        var firstError: IOException? = null
        for ((index, route) in routes.withIndex()) {
            val finalUrl = route.resolve(url)
            val request = try {
                val builder = Request.Builder()
                    .url(finalUrl)
                    .header("User-Agent", UA)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .method(method, payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (route.sendToken && token.isNotEmpty() && allowsAuth(url)) builder.header("Authorization", "Bearer $token")
                builder.build()
            } catch (e: IllegalArgumentException) {
                throw ApiException(0, "请求地址无效：${e.message ?: finalUrl}")
            }
            val call = client.newCall(request)
            try {
                val response = call.execute()
                routeHealth[routeKey(route)] = true
                if (isDirectRoute(route)) NetworkConfig.reportApiIpSuccess(currentApiIp)
                return response
            } catch (e: IOException) {
                routeHealth[routeKey(route)] = false
                if (firstError == null) firstError = e
                if (!isCanceled(e, call) && isDirectRoute(route)) {
                    NetworkConfig.reportApiIpFailure(currentApiIp)
                }
                if (!isCanceled(e, call) && isConnectFailure(e)) noteRouteFailure(route, e)
                if (index < routes.lastIndex && !isCanceled(e, call) && isConnectFailure(e)) continue
                break
            }
        }
        if (firstError != null && !isCanceled(firstError)) NetworkConfig.requestAutoRefresh()
        throw ApiException(0, "网络连接失败：${firstError?.message ?: "请检查网络"}")
    }

    private fun errorMessage(json: String?): String {
        if (json.isNullOrBlank()) return ""
        return try {
            val obj = JSONObject(json)
            val message = obj.optString("message").takeIf { it.isNotBlank() && it != "null" } ?: ""
            val details = ArrayList<String>()
            val errs = obj.optJSONArray("errors")
            if (errs != null) {
                for (i in 0 until errs.length()) {
                    val e = errs.optJSONObject(i) ?: continue
                    val text = e.optString("message").ifBlank { e.optString("code") }.ifBlank { e.optString("field") }
                    if (text.isNotBlank() && !details.contains(text)) details.add(text)
                }
            }
            when {
                message.isNotBlank() && details.isNotEmpty() -> "$message（${details.joinToString("；")}）"
                message.isNotBlank() -> message
                details.isNotEmpty() -> details.joinToString("；")
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun check(response: Response) {
        if (response.isSuccessful) return
        val code = response.code
        val raw = try {
            response.body?.string()
        } catch (_: Exception) {
            null
        }
        val upstream = errorMessage(raw)
        val message = when {
            code == 401 -> "GitHub 令牌无效或已过期（401），请在「我的 → 账号设置」中更新 Token 或重新授权。"
            code == 403 || code == 429 -> when {
                upstream.contains("rate limit", ignoreCase = true) || upstream.contains("abuse", ignoreCase = true) ||
                    upstream.contains("secondary rate", ignoreCase = true) ->
                    "GitHub 接口已限流：可在「我的」登录账号或填写 Token 提高额度，或稍后再试。"
                upstream.contains("not accessible", ignoreCase = true) || upstream.contains("must have", ignoreCase = true) ->
                    "令牌权限不足（403）：${upstream.ifBlank { "请为该令牌开启对应的仓库读写权限" }}"
                else -> "GitHub 拒绝了请求（403）：${upstream.ifBlank { "请稍后重试" }}"
            }
            code == 404 -> "仓库或资源不存在，或当前令牌无权访问（404）"
            code == 422 -> "请求无法处理（422）${if (upstream.isNotBlank()) "：$upstream" else ""}"
            code >= 500 -> "GitHub 服务暂时异常（$code），请稍后重试"
            else -> "请求失败（$code）${if (upstream.isNotBlank()) "：$upstream" else ""}"
        }
        throw ApiException(code, message)
    }

    private fun JSONObject.str(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() && it != "null" }

    private fun parseRepo(json: JSONObject): Repo {
        val ownerObj = json.optJSONObject("owner")
        val owner = ownerObj?.optString("login") ?: ""
        val name = json.optString("name")
        return Repo(
            id = json.optLong("id"),
            owner = owner,
            name = name,
            fullName = json.optString("full_name").ifBlank { "$owner/$name" },
            description = json.str("description"),
            language = json.str("language"),
            stars = json.optInt("stargazers_count"),
            forks = json.optInt("forks_count"),
            license = json.optJSONObject("license")?.str("spdx_id"),
            defaultBranch = json.optString("default_branch").ifBlank { "main" },
            htmlUrl = json.optString("html_url").ifBlank { "https://github.com/$owner/$name" },
            avatarUrl = ownerObj?.str("avatar_url"),
            pushedAt = json.str("pushed_at"),
            createdAt = json.str("created_at"),
            isPrivate = json.optBoolean("private", false),
            isFork = json.optBoolean("fork", false),
            isArchived = json.optBoolean("archived", false),
            homepage = json.str("homepage"),
            updatedAt = json.str("updated_at")
        )
    }

    private fun parseRepos(arr: JSONArray?): List<Repo> {
        if (arr == null) return emptyList()
        val out = ArrayList<Repo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(parseRepo(o))
        }
        return out
    }

    /** 榜单 / 搜索每页条数：首屏 30 个，之后每次下拉刷新追加 30 个。 */
    const val RANK_PAGE_SIZE = 30
    /** GitHub Search 只返回前 1000 条结果，per_page=30 时最多 34 页（越界会 422，视为到底）。 */
    const val RANK_MAX_PAGE = 34

    /** 旧版整页 URL，仅用于读取升级前遗留的磁盘快照，不再发起请求。 */
    private fun searchUrl(query: String): String = apiUrl(
        "/search/repositories",
        "q" to query,
        "sort" to "stars",
        "order" to "desc",
        "per_page" to "30",
        "page" to "1"
    )

    /** 每页 URL 不同，cachedJson 的 L1/L2 缓存、ETag / 304 与强制刷新天然按页生效。 */
    private fun searchPageUrl(query: String, page: Int): String = apiUrl(
        "/search/repositories",
        "q" to query,
        "sort" to "stars",
        "order" to "desc",
        "per_page" to RANK_PAGE_SIZE.toString(),
        "page" to page.toString()
    )

    private fun parseSearchBody(body: String): List<Repo> {
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            throw ApiException(200, "返回数据格式异常")
        }
        return parseRepos(root.optJSONArray("items"))
    }

    private fun searchPage(query: String, page: Int, force: Boolean): List<Repo> =
        cachedJson(searchPageUrl(query, page), force) { parseSearchBody(it) }

    private fun rankQueries(categorySlug: String, period: PeriodOption): Pair<String, String?> {
        val today = LocalDate.now(ZoneOffset.UTC)
        val since = today.minusDays(period.days.toLong()).toString()
        val category = Catalog.categoryBySlug(categorySlug)
        // 默认按「近期有推送」，新秀榜按「近一周新建」，历史总榜不加时间窗口；
        // 查询串不同 → 缓存键天然分家。
        val condition = when {
            period.rookie -> "created:>=$since"
            period.allTime -> null
            else -> "pushed:>=$since"
        }
        // 新秀榜再叠一层「近几天仍有推送」，滤掉建完就停更的空壳项目。
        val active = if (period.rookie && period.activeDays > 0) {
            "pushed:>=${today.minusDays(period.activeDays.toLong())}"
        } else null
        // 日 / 周 / 月统一 `stars:>=1000` 门槛，只靠时间窗口区分，不做体量分层。
        val stars = "stars:>=${period.minStars}"
        val tail = listOfNotNull(condition, active, stars).joinToString(" ")
        val primary = if (category != null) "topic:${category.topic} $tail" else tail
        val fallback = if (category != null) tail else null
        return primary to fallback
    }

    /** 榜单分页：日/周/月按同一规则“窗口内有推送 + 1000 Star 门槛”，新秀榜按“近一周新建且仍有推送”，总榜按全历史累计 Star，不等同于 Star 净增。 */
    fun rankReposPage(categorySlug: String, period: PeriodOption, page: Int, force: Boolean = false): List<Repo> {
        val (primary, fallback) = rankQueries(categorySlug, period)
        return try {
            searchPage(primary, page, force)
        } catch (e: ApiException) {
            // 分类 Topic 结果不足时回退到全局榜单，避免空列表
            if (fallback != null && e.status == 422) searchPage(fallback, page, force) else throw e
        }
    }

    fun searchReposPage(keyword: String, page: Int, force: Boolean = false): List<Repo> =
        searchPage(keyword.trim(), page, force)

    /** 冷启动快照：只读磁盘缓存，不解网络；优先新分页缓存，再兼容旧版 30 条整页快照。 */
    fun rankReposPageSnapshot(categorySlug: String, period: PeriodOption): List<Repo>? {
        val (primary, fallback) = rankQueries(categorySlug, period)
        return searchPageSnapshot(primary, fallback)
    }

    fun searchReposPageSnapshot(keyword: String): List<Repo>? =
        searchPageSnapshot(keyword.trim(), null)

    private fun searchPageSnapshot(primary: String, fallback: String?): List<Repo>? {
        if (primary.isEmpty()) return null
        val queries = listOfNotNull(primary, fallback)
        for (q in queries) {
            diskBody(searchPageUrl(q, 1))?.let { body ->
                runCatching { parseSearchBody(body) }.getOrNull()?.let { return it }
            }
        }
        // 兼容升级前 per_page=30 的旧磁盘快照（与新版首屏 URL 一致时会被上面的分支命中）
        for (q in queries) {
            diskBody(searchUrl(q))?.let { body ->
                runCatching { parseSearchBody(body) }.getOrNull()?.let { return it.take(RANK_PAGE_SIZE) }
            }
        }
        return null
    }

    fun getRepo(owner: String, name: String, force: Boolean = false): Repo =
        cachedJson(apiUrl("/repos/$owner/$name"), force) { parseRepo(JSONObject(it)) }

    /**
     * 关注列表刷新：用短超时客户端查询单个仓库的最新快照，最多尝试两条线路。
     * 404（删除/无权限）与 403/429（限流）直接抛出，不继续换线路，方便上层停止后续请求并保留旧快照。
     */
    fun refreshRepo(owner: String, name: String): Repo {
        val url = apiUrl("/repos/$owner/$name")
        val token = SettingsStore.githubToken.trim()
        val routes = routesFor(url, hasToken = token.isNotEmpty(), write = false).take(2)
        var firstError: IOException? = null
        var lastApiError: ApiException? = null
        for (route in routes) {
            val finalUrl = route.resolve(url)
            val routeToken = if (route.sendToken) token else ""
            val request = newRequest(finalUrl, tokenOverride = routeToken, authTarget = url)
            val call = quickClient.newCall(request)
            val response = try {
                call.execute()
            } catch (e: IOException) {
                routeHealth[routeKey(route)] = false
                if (firstError == null) firstError = e
                if (!isCanceled(e, call) && isDirectRoute(route)) {
                    NetworkConfig.reportApiIpFailure(currentApiIp)
                }
                continue
            }
            if (isDirectRoute(route)) NetworkConfig.reportApiIpSuccess(currentApiIp)
            val code = response.code
            if (code == 404) {
                response.close()
                throw ApiException(404, "仓库不存在或当前账号无权访问（404）")
            }
            if (code == 403 || code == 429) {
                val err = try {
                    check(response)
                    ApiException(code, "请求失败（$code）")
                } catch (e: ApiException) {
                    e
                } finally {
                    response.close()
                }
                throw err
            }
            if (!response.isSuccessful) {
                val err = try {
                    check(response)
                    ApiException(code, "请求失败（$code）")
                } catch (e: ApiException) {
                    e
                } finally {
                    response.close()
                }
                routeHealth[routeKey(route)] = false
                lastApiError = err
                continue
            }
            routeHealth[routeKey(route)] = true
            try {
                val body = response.body?.string() ?: "{}"
                return parseRepo(JSONObject(body))
            } catch (e: Exception) {
                lastApiError = ApiException(code, "返回数据格式异常")
            } finally {
                response.close()
            }
        }
        throw lastApiError ?: firstError ?: ApiException(0, "刷新失败")
    }

    data class CoreRate(val remaining: Int, val resetAt: Long)

    /** 查询核心接口剩余额度；/rate_limit 本身不消耗额度，失败返回 null。 */
    fun coreRateLimit(): CoreRate? {
        val url = apiUrl("/rate_limit")
        val token = SettingsStore.githubToken.trim()
        val routes = routesFor(url, hasToken = token.isNotEmpty(), write = false).take(2)
        for (route in routes) {
            val request = newRequest(route.resolve(url), tokenOverride = if (route.sendToken) token else "", authTarget = url)
            try {
                quickClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val json = JSONObject(response.body?.string() ?: "{}")
                    val core = json.optJSONObject("resources")?.optJSONObject("core") ?: return@use
                    return CoreRate(core.optInt("remaining", 0), core.optLong("reset", 0L))
                }
            } catch (_: Exception) {
                // 尝试下一条线路
            }
        }
        return null
    }

    fun getReadme(owner: String, name: String, force: Boolean = false): ReadmeDoc? {
        return try {
            cachedJson(apiUrl("/repos/$owner/$name/readme"), force) { parseReadmeBody(it) }
        } catch (e: ApiException) {
            if (e.status == 404) null else throw e
        }
    }

    /** 详情页冷启动快照：只读磁盘缓存，网络请求负责后续校验 / 更新。 */
    fun getReadmeSnapshot(owner: String, name: String): ReadmeDoc? {
        val body = diskBody(apiUrl("/repos/$owner/$name/readme")) ?: return null
        return runCatching { parseReadmeBody(body) }.getOrNull()
    }

    private fun parseReadmeBody(body: String): ReadmeDoc {
        val json = JSONObject(body)
        val fileName = json.optString("name").ifBlank { "README.md" }
        val content = json.optString("content")
        val text = if (content.isNotBlank()) {
            try {
                String(Base64.decode(content, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: Exception) {
                ""
            }
        } else {
            ""
        }
        val renderable = fileName.endsWith(".md", true) || fileName.endsWith(".markdown", true)
        return ReadmeDoc(
            text = text,
            fileName = fileName,
            renderable = renderable,
            htmlUrl = json.str("html_url")
        )
    }

    private fun parseReleases(owner: String, name: String, arr: JSONArray): List<ReleaseInfo> {
        val out = ArrayList<ReleaseInfo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tag = o.optString("tag_name").ifBlank { o.optString("name") }
            if (tag.isBlank()) continue
            val assets = ArrayList<ReleaseAsset>()
            val assetArr = o.optJSONArray("assets")
            if (assetArr != null) {
                for (j in 0 until assetArr.length()) {
                    val a = assetArr.optJSONObject(j) ?: continue
                    val assetName = a.optString("name")
                    val downloadUrl = a.str("browser_download_url") ?: continue
                    if (assetName.isBlank()) continue
                    assets.add(
                        ReleaseAsset(
                            id = a.optLong("id"),
                            name = assetName,
                            size = a.optLong("size"),
                            downloadUrl = downloadUrl,
                            digest = a.str("digest"),
                            downloadCount = a.optInt("download_count"),
                            contentType = a.str("content_type"),
                            isSource = false
                        )
                    )
                }
            }
            val tagPath = tag.replace(" ", "%20")
            val source = listOf(
                ReleaseAsset(
                    id = -1,
                    name = "Source code (zip)",
                    size = 0,
                    downloadUrl = "https://github.com/$owner/$name/archive/refs/tags/$tagPath.zip",
                    digest = null,
                    downloadCount = 0,
                    contentType = "application/zip",
                    isSource = true
                ),
                ReleaseAsset(
                    id = -2,
                    name = "Source code (tar.gz)",
                    size = 0,
                    downloadUrl = "https://github.com/$owner/$name/archive/refs/tags/$tagPath.tar.gz",
                    digest = null,
                    downloadCount = 0,
                    contentType = "application/gzip",
                    isSource = true
                )
            )
            out.add(
                ReleaseInfo(
                    tag = tag,
                    name = o.optString("name").ifBlank { tag },
                    publishedAt = o.str("published_at") ?: o.str("created_at"),
                    prerelease = o.optBoolean("prerelease", false),
                    assets = assets,
                    sourceAssets = source,
                    notes = o.str("body").orEmpty()
                )
            )
        }
        return out
    }

    fun getReleases(
        owner: String,
        name: String,
        defaultBranch: String,
        force: Boolean = false
    ): List<ReleaseInfo> {
        val url = apiUrl("/repos/$owner/$name/releases", "per_page" to "10", "page" to "1")
        return cachedJson(url, force) { body ->
            val arr = JSONArray(body)
            val releases = parseReleases(owner, name, arr)
            if (releases.isNotEmpty()) {
                releases
            } else {
                // 没有任何 Release 时，退回到默认分支源码包，保证仍然有文件可下载
                val branch = defaultBranch.ifBlank { "main" }.replace(" ", "%20")
                val source = listOf(
                    ReleaseAsset(-1, "Source code (zip)", 0, "https://github.com/$owner/$name/archive/refs/heads/$branch.zip", null, 0, "application/zip", true),
                    ReleaseAsset(-2, "Source code (tar.gz)", 0, "https://github.com/$owner/$name/archive/refs/heads/$branch.tar.gz", null, 0, "application/gzip", true)
                )
                listOf(
                    ReleaseInfo(
                        tag = defaultBranch.ifBlank { "main" },
                        name = "默认分支源码",
                        publishedAt = null,
                        prerelease = false,
                        assets = emptyList(),
                        sourceAssets = source,
                        notes = "",
                        isBranchFallback = true
                    )
                )
            }
        }
    }

    // ---------- 账号与仓库管理（需要 Token） ----------

    /** 用给定 Token 验证身份；tokenOverride 用于登录时先验证再保存。 */
    fun getViewer(tokenOverride: String? = null): GithubUser {
        execute(apiUrl("/user"), tokenOverride = tokenOverride).use { response ->
            check(response)
            val json = JSONObject(response.body?.string() ?: "{}")
            val login = json.optString("login")
            return GithubUser(
                login = login,
                name = json.str("name"),
                avatarUrl = json.str("avatar_url"),
                bio = json.str("bio"),
                htmlUrl = json.optString("html_url").ifBlank { "https://github.com/$login" },
                publicRepos = json.optInt("public_repos"),
                privateRepos = if (json.has("total_private_repos") && !json.isNull("total_private_repos")) json.optInt("total_private_repos") else null,
                followers = json.optInt("followers"),
                following = json.optInt("following")
            )
        }
    }

    /** 当前账号名下的仓库（含私有），按最近更新排序。 */
    fun getMyRepos(page: Int = 1, perPage: Int = 30): List<Repo> {
        val url = apiUrl(
            "/user/repos",
            "affiliation" to "owner",
            "visibility" to "all",
            "sort" to "updated",
            "direction" to "desc",
            "per_page" to perPage.toString(),
            "page" to page.toString()
        )
        execute(url).use { response ->
            check(response)
            val body = response.body?.string() ?: "[]"
            return parseRepos(JSONArray(body))
        }
    }

    fun createRepo(name: String, description: String, isPrivate: Boolean, autoInit: Boolean): Repo {
        val body = JSONObject()
            .put("name", name)
            .put("description", description)
            .put("private", isPrivate)
            .put("auto_init", autoInit)
        executeJson("POST", apiUrl("/user/repos"), body).use { response ->
            check(response)
            cache.clear()
            return parseRepo(JSONObject(response.body?.string() ?: "{}"))
        }
    }

    /** 修改仓库元信息；newName 与当前不同时才提交改名。 */
    fun updateRepo(
        owner: String,
        name: String,
        newName: String? = null,
        description: String? = null,
        homepage: String? = null,
        isPrivate: Boolean? = null,
        archived: Boolean? = null
    ): Repo {
        val body = JSONObject()
        if (newName != null && newName != name) body.put("name", newName)
        if (description != null) body.put("description", description)
        if (homepage != null) body.put("homepage", homepage)
        if (isPrivate != null) body.put("private", isPrivate)
        if (archived != null) body.put("archived", archived)
        executeJson("PATCH", apiUrl("/repos/$owner/$name"), body).use { response ->
            check(response)
            cache.clear()
            return parseRepo(JSONObject(response.body?.string() ?: "{}"))
        }
    }

    fun deleteRepo(owner: String, name: String) {
        executeJson("DELETE", apiUrl("/repos/$owner/$name"), null).use { response ->
            check(response)
            cache.clear()
        }
    }

    fun isStarred(owner: String, name: String): Boolean {
        execute(apiUrl("/user/starred/$owner/$name")).use { response ->
            return when (response.code) {
                204 -> true
                404 -> false
                else -> {
                    check(response)
                    false
                }
            }
        }
    }

    fun setStarred(owner: String, name: String, starred: Boolean) {
        executeJson(if (starred) "PUT" else "DELETE", apiUrl("/user/starred/$owner/$name"), null).use { response ->
            check(response)
        }
    }

    /** 创建 Release，返回使用的 tag。 */
    fun createRelease(
        owner: String,
        name: String,
        tag: String,
        title: String,
        notes: String,
        prerelease: Boolean,
        draft: Boolean
    ) {
        val body = JSONObject()
            .put("tag_name", tag)
            .put("name", title.ifBlank { tag })
            .put("body", notes)
            .put("prerelease", prerelease)
            .put("draft", draft)
        executeJson("POST", apiUrl("/repos/$owner/$name/releases"), body).use { response ->
            check(response)
        }
    }
}
