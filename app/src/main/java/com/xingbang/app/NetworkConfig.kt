package com.xingbang.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * 网络加速配置：借鉴 FastGithub「候选节点 + 延迟探测 + 失败回退」的思路，
 * 但只作用于本 App 自己的 GitHub 公开资源下载，不做系统级代理。
 *
 * 每次启动：并发拉取远程 network-config.json（码云 → GitHub → jsDelivr）
 *          → 合并内置镜像 → 逐个测速 → 按延迟排序保存。
 * 远程配置不可用时保留本地配置；所有镜像都不可用时下载直连 GitHub。
 */
object NetworkConfig {
    private const val PREFS = "xingbang_network"
    private const val KEY_MIRRORS = "mirrors"
    private const val KEY_RANKED = "ranked"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val KEY_SOURCE = "source"
    private const val KEY_VERSION = "version"
    private const val KEY_API_LATENCY = "api_latency"
    private const val KEY_API_MIRRORS = "api_mirrors"
    private const val KEY_API_MIRROR_RANKED = "api_mirror_ranked"
    private const val KEY_API_IPS = "api_ips"
    private const val KEY_API_IP_RANKED = "api_ip_ranked"

    /** 远程配置源（并发请求，取最先成功的）；配置可随时在仓库里热更新，不用发版。 */
    private val CONFIG_URLS = listOf(
        "https://gitee.com/mstf/github-app-store/raw/main/network-config.json",
        "https://raw.githubusercontent.com/mosekeji/github-app-store/main/network-config.json",
        "https://cdn.jsdelivr.net/gh/mosekeji/github-app-store@main/network-config.json"
    )

    /** 内置兜底镜像；远程配置拿不到时使用，随后仍会逐个测速。 */
    private val DEFAULT_MIRRORS = listOf(
        "https://gh-proxy.com/",
        "https://gh-proxy.org/",
        "https://ghproxy.net/",
        "https://ghfast.top/",
        "https://gh.ddlc.top/",
        "https://mirror.ghproxy.com/"
    )

    private const val PROBE = "https://raw.githubusercontent.com/github/gitignore/main/README.md"
    private const val MAX_MIRRORS = 12

    /**
     * API 匿名只读请求可用的公共反代前缀（形如 https://gh-proxy.org/，拼接 https://api.github.com/...）。
     * 仅用于「未登录 + GET + 公开接口」的兜底；带 Token 的请求不会走这些地址。
     */
    private val DEFAULT_API_MIRRORS = listOf(
        "https://gh-proxy.org/",
        "https://gh-proxy.com/"
    )

    /** api.github.com 的候选直连 IP（应用内测速后选用，不改系统 DNS、不装证书）。 */
    private val DEFAULT_API_IPS = listOf(
        "20.205.243.168",
        "140.82.112.6",
        "140.82.113.6",
        "140.82.114.6",
        "140.82.116.6",
        "140.82.121.6",
        "20.27.177.113",
        "20.200.245.247",
        "20.233.83.145",
        "4.237.22.38",
        "4.208.26.197"
    )

    private const val API_SAMPLE = "https://api.github.com/rate_limit"
    private const val API_META = "https://api.github.com/meta"
    private const val MAX_API_IPS = 16
    private const val UA = "Xingbang/0.3 (Android)"

    /** 测速结果的复用时长：全部可用时 6 小时，仅部分可用时 15 分钟，避免每次冷启动都全量测速。 */
    private const val TTL_FULL_MS = 6 * 60 * 60 * 1000L
    private const val TTL_DEGRADED_MS = 15 * 60 * 1000L

    /** 失败/握手异常触发后台重测的最小间隔，避免网络抖动时反复测速。 */
    private const val AUTO_REFRESH_MIN_INTERVAL_MS = 60 * 1000L

    private lateinit var prefs: SharedPreferences
    private var initialized = false
    private var appContext: Context? = null
    private val autoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastAutoRefreshAt = 0L

    /** 一次镜像探测结果。 */
    data class MirrorProbe(val prefix: String, val latencyMs: Long, val ok: Boolean)

    var mirrors by mutableStateOf<List<String>>(emptyList())
        private set
    var ranked by mutableStateOf<List<MirrorProbe>>(emptyList())
        private set
    var apiLatencyMs by mutableStateOf(-1L)
        private set

    /** 公共 API 反代候选与测速结果（仅匿名 GET 兜底使用）。 */
    var apiMirrors by mutableStateOf<List<String>>(emptyList())
        private set
    var apiMirrorRanked by mutableStateOf<List<MirrorProbe>>(emptyList())
        private set

    /** api.github.com 候选 IP 与测速结果（MirrorProbe.prefix 字段存放 IP 字符串）。 */
    var apiIps by mutableStateOf<List<String>>(emptyList())
        private set
    var apiIpRanked by mutableStateOf<List<MirrorProbe>>(emptyList())
        private set
    var lastUpdatedAt by mutableStateOf(0L)
        private set
    var source by mutableStateOf("内置默认")
        private set
    var configVersion by mutableStateOf(0)
        private set
    var updating by mutableStateOf(false)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .build()

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mirrors = decodeList(prefs.getString(KEY_MIRRORS, null)).ifEmpty { DEFAULT_MIRRORS }
        ranked = decodeProbes(prefs.getString(KEY_RANKED, null))
        lastUpdatedAt = prefs.getLong(KEY_UPDATED_AT, 0L)
        source = prefs.getString(KEY_SOURCE, null)?.takeIf { it.isNotBlank() } ?: "内置默认"
        configVersion = prefs.getInt(KEY_VERSION, 0)
        apiLatencyMs = prefs.getLong(KEY_API_LATENCY, -1L)
        apiMirrors = decodeList(prefs.getString(KEY_API_MIRRORS, null)).ifEmpty { DEFAULT_API_MIRRORS }
        apiIps = decodeList(prefs.getString(KEY_API_IPS, null)).ifEmpty { DEFAULT_API_IPS }
        apiMirrorRanked = decodeProbes(prefs.getString(KEY_API_MIRROR_RANKED, null))
        apiIpRanked = decodeProbes(prefs.getString(KEY_API_IP_RANKED, null))
        initialized = true
    }

    /** 公共 API 反代按测速结果排序（可用且最快的在前，未探测的在后）。 */
    fun apiMirrorOrder(): List<String> {
        val ok = apiMirrorRanked.filter { it.ok }.sortedBy { it.latencyMs }.map { it.prefix }
        val rest = apiMirrors.filter { it !in ok }
        return (ok + rest).distinct()
    }

    /** 已测速确认可用的 api.github.com 直连 IP（延迟升序）。 */
    fun apiIpOrder(): List<String> {
        return apiIpRanked.filter { it.ok }.sortedBy { it.latencyMs }.map { it.prefix }
    }

    /**
     * api.github.com 解析候选：测速通过的 IP 优先，其后追加全部已知候选 IP，
     * 尽量避免系统 DNS 被污染时落到错误地址；全部失败才由 OkHttp 回落系统 DNS。
     */
    fun apiIpCandidates(): List<String> {
        val ok = apiIpOrder()
        val rest = apiIps.filter { it !in ok } + DEFAULT_API_IPS.filter { it !in ok && it !in apiIps }
        return (ok + rest).distinct()
    }

    /** 按当前测速结果排序的候选镜像（测速通过的按延迟升序在前，未探测/失败的保持原顺序在后）。 */
    fun downloadMirrors(): List<String> {
        if (!::prefs.isInitialized && mirrors.isEmpty()) {
            // 尚未 init 时兜底
            return DEFAULT_MIRRORS
        }
        val ok = ranked.filter { it.ok }.sortedBy { it.latencyMs }.map { it.prefix }
        val rest = mirrors.filter { it !in ok }
        return (ok + rest).distinct()
    }

    fun okCount(): Int = ranked.count { it.ok }

    private fun hasApiRoute(): Boolean =
        apiLatencyMs >= 0 || apiIpRanked.any { it.ok } || apiMirrorRanked.any { it.ok }

    private fun hasDownloadRoute(): Boolean = ranked.any { it.ok }

    /**
     * 上次测速结果是否仍可复用：全部线路可用保留 6 小时；只有 API 或下载一侧可用时保留 15 分钟；
     * 全部不可用视为过期，下次进入时重新测速。
     */
    fun isFresh(): Boolean {
        if (lastUpdatedAt <= 0) return false
        val age = System.currentTimeMillis() - lastUpdatedAt
        val apiOk = hasApiRoute()
        val dlOk = hasDownloadRoute()
        return when {
            apiOk && dlOk -> age < TTL_FULL_MS
            apiOk || dlOk -> age < TTL_DEGRADED_MS
            else -> false
        }
    }

    /** 启动时调用：测速结果仍在有效期内就直接复用，过期或上次全失败才重新测速。 */
    suspend fun ensureFresh(context: Context): Boolean {
        if (isFresh()) return false
        return refresh(context, manual = false)
    }

    /**
     * 运行期发现线路失效（连接失败 / TLS 握手失败）时调用：后台强制重测一次并刷新排序，
     * 带有最小间隔节流；不阻塞当前请求线程。
     */
    fun requestAutoRefresh() {
        val ctx = appContext ?: return
        if (updating) return
        val now = System.currentTimeMillis()
        if (now - lastAutoRefreshAt < AUTO_REFRESH_MIN_INTERVAL_MS) return
        lastAutoRefreshAt = now
        autoScope.launch { refresh(ctx, manual = false) }
    }

    /** 直连 api.github.com 在 TLS 握手阶段失败（常见于 SNI 阻断）时调用：本轮会话优先走反代。 */
    fun markDirectBlocked() {
        if (apiLatencyMs < 0) return
        apiLatencyMs = -1L
        if (::prefs.isInitialized) prefs.edit().putLong(KEY_API_LATENCY, -1L).apply()
    }

    /**
     * 启动时或手动触发：拉取远程配置 → 校验 → 并发测速 → 保存。
     * 在调用方的主线程协程里使用；内部切到 IO 完成阻塞请求。
     * 全部线路都不可用时保留上一次的有效结果，不覆盖已排好的线路。
     */
    suspend fun refresh(context: Context, manual: Boolean = false): Boolean {
        if (updating) return false
        updating = true
        lastError = null
        val result = withContext(Dispatchers.IO) { runCatching { doRefresh() }.getOrNull() }
        updating = false
        if (result == null) {
            lastError = "更新失败：请检查网络连接"
            return false
        }
        val usable = result.probes.any { it.ok } || result.apiMirrorProbes.any { it.ok } ||
            result.apiIpProbes.any { it.ok } || result.apiLatencyMs >= 0
        if (!usable) {
            lastError = result.warning ?: "更新失败：所有线路均不可用，继续使用上次结果"
            return false
        }
        mirrors = result.mirrors
        ranked = result.probes
        apiLatencyMs = result.apiLatencyMs
        apiMirrors = result.apiMirrors
        apiMirrorRanked = result.apiMirrorProbes
        apiIps = result.apiIps
        apiIpRanked = result.apiIpProbes
        lastUpdatedAt = System.currentTimeMillis()
        source = result.source
        configVersion = result.version
        lastError = result.warning
        persist()
        // 测速结果变了，之前运行期记下的线路失败状态一并清零，让新排序生效。
        runCatching { GithubApi.clearRouteHealth() }
        return true
    }

    private data class RemoteConfig(
        val mirrors: List<String>,
        val version: Int,
        val source: String,
        val apiMirrors: List<String>,
        val apiIps: List<String>
    )

    private data class RefreshResult(
        val mirrors: List<String>,
        val probes: List<MirrorProbe>,
        val apiMirrors: List<String>,
        val apiMirrorProbes: List<MirrorProbe>,
        val apiIps: List<String>,
        val apiIpProbes: List<MirrorProbe>,
        val apiLatencyMs: Long,
        val source: String,
        val version: Int,
        val warning: String?
    )

    private data class ProbeBundle(
        val dl: List<MirrorProbe>,
        val apiMirrors: List<MirrorProbe>,
        val apiIps: List<MirrorProbe>,
        val apiLatency: Long
    )

    private fun doRefresh(): RefreshResult {
        val remote = fetchRemote()
        val baseList = (remote?.mirrors?.takeIf { it.isNotEmpty() }
            ?: mirrors.takeIf { it.isNotEmpty() }
            ?: DEFAULT_MIRRORS)
            .map { it.trim() }
            .filter { it.startsWith("https://") && it.length <= 200 }
            .distinct()
            .take(MAX_MIRRORS)
        val apiMirrorList = (remote?.apiMirrors?.takeIf { it.isNotEmpty() }
            ?: apiMirrors.takeIf { it.isNotEmpty() }
            ?: DEFAULT_API_MIRRORS)
            .map { it.trim() }
            .filter { it.startsWith("https://") && it.length <= 200 }
            .distinct()
            .take(6)
        val apiIpList = (remote?.apiIps?.takeIf { it.isNotEmpty() }
            ?: apiIps.takeIf { it.isNotEmpty() }
            ?: DEFAULT_API_IPS)
            .map { it.trim() }
            .filter { it.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) }
            .distinct()
            .take(MAX_API_IPS)

        val bundle = runBlocking {
            val a = async(Dispatchers.IO) { probeMirrors(baseList) }
            val b = async(Dispatchers.IO) { probeApiMirrors(apiMirrorList) }
            val c = async(Dispatchers.IO) { probeApiIps(apiIpList) }
            val d = async(Dispatchers.IO) { probeApi() }
            ProbeBundle(a.await(), b.await(), c.await(), d.await())
        }
        val ok = bundle.dl.count { it.ok }
        val apiOk = bundle.apiIps.count { it.ok } + bundle.apiMirrors.count { it.ok }
        val warning = when {
            ok == 0 -> "所有下载加速线路均不可用，文件将直连 GitHub 下载"
            apiOk == 0 && bundle.apiLatency < 0 -> "API 直连与所有加速线路均不可用，请检查网络或切换网络后重试"
            else -> null
        }
        return RefreshResult(
            mirrors = baseList,
            probes = bundle.dl,
            apiMirrors = apiMirrorList,
            apiMirrorProbes = bundle.apiMirrors,
            apiIps = apiIpList,
            apiIpProbes = bundle.apiIps,
            apiLatencyMs = bundle.apiLatency,
            source = remote?.source ?: if (lastUpdatedAt > 0) source else "内置默认",
            version = remote?.version ?: configVersion,
            warning = warning
        )
    }

    private fun fetchRemote(): RemoteConfig? = runBlocking {
        coroutineScope {
            val jobs = CONFIG_URLS.map { url -> async { runCatching { fetchOne(url) }.getOrNull() } }
            jobs.awaitAll().firstOrNull { it != null }
        }
    }

    private fun fetchOne(url: String): RemoteConfig? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val text = response.body?.string() ?: return null
            if (text.length > 64 * 1024) return null
            val obj = JSONObject(text)
            val arr = obj.optJSONArray("mirrors") ?: return null
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val v = arr.opt(i)
                val prefix = when (v) {
                    is String -> v
                    is JSONObject -> v.optString("prefix")
                    else -> ""
                }.trim()
                if (prefix.startsWith("https://") && prefix.length <= 200) list.add(prefix)
            }
            if (list.isEmpty()) return null
            val host = url.toHttpUrlOrNull()?.host ?: ""
            val label = when {
                host.contains("gitee") -> "码云"
                host.contains("github") -> "GitHub"
                host.contains("jsdelivr") -> "jsDelivr"
                else -> host
            }
            return RemoteConfig(
                mirrors = list.distinct().take(MAX_MIRRORS),
                version = obj.optInt("version", 0),
                source = label,
                apiMirrors = readStringArray(obj.optJSONArray("api_mirrors"))
                    .filter { it.startsWith("https://") && it.length <= 200 }
                    .take(6),
                apiIps = readStringArray(obj.optJSONArray("api_ips"))
                    .filter { it.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) }
                    .take(MAX_API_IPS)
            )
        }
    }

    private fun readStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i).trim()
            if (v.isNotEmpty()) out.add(v)
        }
        return out
    }

    private fun probeMirrors(list: List<String>): List<MirrorProbe> = runBlocking {
        coroutineScope {
            list.map { prefix -> async(Dispatchers.IO) { probeOne(prefix) } }.awaitAll()
        }
    }

    private fun probeOne(prefix: String): MirrorProbe {
        val target = DownloadStore.buildAccelUrl(PROBE, prefix)
        val start = System.nanoTime()
        return try {
            val request = Request.Builder()
                .url(target)
                .header("Range", "bytes=0-2047")
                .header("User-Agent", UA)
                .build()
            probeClient.newCall(request).execute().use { response ->
                val bytes = response.body?.bytes()
                val ok = response.isSuccessful && bytes != null && bytes.isNotEmpty()
                MirrorProbe(prefix, if (ok) (System.nanoTime() - start) / 1_000_000 else -1L, ok)
            }
        } catch (_: Exception) {
            MirrorProbe(prefix, -1L, false)
        }
    }

    /** 探测公共 API 反代是否可用（匿名 /rate_limit，不消耗额外配额）。 */
    private fun probeApiMirrors(list: List<String>): List<MirrorProbe> = runBlocking {
        coroutineScope {
            list.map { prefix -> async(Dispatchers.IO) { probeApiMirrorOne(prefix) } }.awaitAll()
        }
    }

    private fun probeApiMirrorOne(prefix: String): MirrorProbe {
        val start = System.nanoTime()
        return try {
            val request = Request.Builder()
                .url(prefix + API_SAMPLE)
                .header("User-Agent", UA)
                .header("Accept", "application/vnd.github+json")
                .build()
            probeClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val ok = response.code == 200 && body.contains("\"rate\"") && body.length < 8 * 1024
                MirrorProbe(prefix, if (ok) (System.nanoTime() - start) / 1_000_000 else -1L, ok)
            }
        } catch (_: Exception) {
            MirrorProbe(prefix, -1L, false)
        }
    }

    /**
     * 逐个候选 IP 探测 api.github.com：指定 IP 建连（TLS SNI 与证书校验仍按 api.github.com），
     * 要求 HTTP 200 且返回有效的 /meta 内容，避免把“能握手但指向错误站点”的假边缘 IP 选进来。
     */
    private fun probeApiIps(list: List<String>): List<MirrorProbe> = runBlocking {
        coroutineScope {
            list.map { ip -> async(Dispatchers.IO) { probeApiIpOne(ip) } }.awaitAll()
        }
    }

    private fun probeApiIpOne(ip: String): MirrorProbe {
        val start = System.nanoTime()
        return try {
            val ipClient = OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(7, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        listOf(InetAddress.getByName(ip))
                })
                .build()
            val request = Request.Builder()
                .url(API_META)
                .header("User-Agent", UA)
                .header("Accept", "application/vnd.github+json")
                .build()
            ipClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val ok = response.code == 200 &&
                    (body.contains("verifiable_password_authentication") || body.contains("ssh_key_fingerprints"))
                MirrorProbe(ip, if (ok) (System.nanoTime() - start) / 1_000_000 else -1L, ok)
            }
        } catch (_: Exception) {
            MirrorProbe(ip, -1L, false)
        }
    }

    /** 探测 GitHub API 直连（或自定义 API 地址）的延迟；不计入 API 配额。 */
    private fun probeApi(): Long {
        val base = try {
            SettingsStore.normalizedApiBase
        } catch (_: Exception) {
            "https://api.github.com"
        }
        val start = System.nanoTime()
        return try {
            val builder = Request.Builder()
                .url("$base/rate_limit")
                .header("User-Agent", UA)
                .header("Accept", "application/vnd.github+json")
            val token = try {
                SettingsStore.githubToken.trim()
            } catch (_: Exception) {
                ""
            }
            if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
            probeClient.newCall(builder.build()).execute().use { response ->
                if (response.isSuccessful) (System.nanoTime() - start) / 1_000_000 else -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun persist() {
        val mirrorArr = JSONArray()
        mirrors.forEach { mirrorArr.put(it) }
        val apiMirrorArr = JSONArray()
        apiMirrors.forEach { apiMirrorArr.put(it) }
        val apiIpArr = JSONArray()
        apiIps.forEach { apiIpArr.put(it) }
        prefs.edit()
            .putString(KEY_MIRRORS, mirrorArr.toString())
            .putString(KEY_RANKED, encodeProbes(ranked))
            .putString(KEY_API_MIRRORS, apiMirrorArr.toString())
            .putString(KEY_API_MIRROR_RANKED, encodeProbes(apiMirrorRanked))
            .putString(KEY_API_IPS, apiIpArr.toString())
            .putString(KEY_API_IP_RANKED, encodeProbes(apiIpRanked))
            .putLong(KEY_UPDATED_AT, lastUpdatedAt)
            .putString(KEY_SOURCE, source)
            .putInt(KEY_VERSION, configVersion)
            .putLong(KEY_API_LATENCY, apiLatencyMs)
            .apply()
    }

    private fun encodeProbes(list: List<MirrorProbe>): String {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject()
                    .put("p", p.prefix)
                    .put("ms", p.latencyMs)
                    .put("ok", p.ok)
            )
        }
        return arr.toString()
    }

    private fun decodeList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) list.add(s)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun decodeProbes(raw: String?): List<MirrorProbe> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<MirrorProbe>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("p")
                if (p.isNotBlank()) {
                    list.add(MirrorProbe(p, o.optLong("ms", -1L), o.optBoolean("ok", false)))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }
}
