package com.xingbang.app

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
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
    private const val KEY_MIRROR_HEALTH = "mirror_health"
    private const val KEY_NETWORK_TAG = "network_tag"
    private const val KEY_MIRROR_META = "mirror_meta"
    private const val KEY_PROBE_URL = "probe_url"
    private const val KEY_REMOTE_CATALOG = "remote_catalog"

    /** 镜像能力场景：下载加速 / 图片（头像）加速；远程配置可为每个镜像单独声明。 */
    const val SCENE_DOWNLOAD = "download"
    const val SCENE_IMAGE = "image"

    /** 远程配置源（并发请求，取最先成功的）；配置可随时在仓库里热更新，不用发版。 */
    private val CONFIG_URLS = listOf(
        "https://gitee.com/mstf/github-app-store/raw/main/network-config.json",
        "https://raw.githubusercontent.com/mosekeji/github-app-store/main/network-config.json",
        "https://cdn.jsdelivr.net/gh/mosekeji/github-app-store@main/network-config.json"
    )

    /** 内置兜底镜像；远程配置拿不到时使用，随后仍会逐个测速。 */
    private val DEFAULT_MIRRORS = listOf(
        "https://gh-proxy.org/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://ghfast.top/",
        "https://gh.ddlc.top/",
        "https://gh.acmsz.top/",
        "https://gg.z321.cc.cd/",
        "https://ghproxy.monkeyray.net/"
    )

    /**
     * 测速样本的编译期兜底（按顺序轮换）：必须是 ZIP/APK，走 github.com 文件下载链路，
     * 这样可以同时验证镜像是否转发 Release 资产（302 到 objects）与 archive 压缩包。
     * 远程 network-config.json 的 probe 字段可热更新首选样本；全部失败时依次换下一个再测。
     */
    private val FALLBACK_PROBES = listOf(
        "https://github.com/mosekeji/github-app-store/releases/download/v0.12.3/xingbang-v0.12.3.apk",
        "https://github.com/mosekeji/github-app-store/releases/download/v0.10.0/xingbang-v0.10.0.apk",
        "https://github.com/mosekeji/github-app-store/archive/refs/heads/main.zip"
    )

    /** 远程配置传入 / 上次成功使用的测速样本；空字符串表示使用内置兜底。 */
    @Volatile
    private var probeUrl: String = ""

    private const val MAX_MIRRORS = 16

    /** 内置兜底中确认可转发图片/头像的镜像（实测 avatars.githubusercontent.com 可通）。 */
    private val DEFAULT_IMAGE_MIRRORS = setOf(
        "https://gh-proxy.org/",
        "https://gh-proxy.com/",
        "https://api.gitproxy.dev/"
    )

    /** 吞吐测速：只对延迟前 N 名做，Range 读 256KB，读够 64KB 且满 250ms 或总时长 2s 即停。 */
    private const val SPEED_CANDIDATES = 4
    private const val SPEED_BYTES = 256 * 1024
    private const val SPEED_MIN_BYTES = 64 * 1024
    private const val SPEED_MIN_MS = 250L
    private const val SPEED_MAX_MS = 2000L

    /** 延迟复测：首轮偏慢的节点再测一次取较小值，抑制 TLS 握手 / 建连抖动造成的排序抖动。 */
    private const val RETEST_MIN_MS = 350L
    private const val RETEST_MAX = 8
    private const val RETEST_CONCURRENCY = 4
    private const val RETEST_TIMEOUT_MS = 3500L

    /** 同一镜像连续失败达到次数后冷却 30 分钟：排到候选末尾但不会彻底删除。 */
    private const val COOLDOWN_FAIL_THRESHOLD = 2
    private const val COOLDOWN_MS = 30 * 60 * 1000L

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
    private val UA get() = "Xingbang/${BuildConfig.VERSION_NAME} (Android)"

    /** 测速结果的复用时长：全部可用时 6 小时，仅部分可用时 15 分钟，避免每次冷启动都全量测速。 */
    private const val TTL_FULL_MS = 6 * 60 * 60 * 1000L
    private const val TTL_DEGRADED_MS = 15 * 60 * 1000L

    /** 失败/握手异常触发后台重测的最小间隔，避免网络抖动时反复测速。 */
    private const val AUTO_REFRESH_MIN_INTERVAL_MS = 60 * 1000L

    /** API 直连 IP 的请求期失败标记：失败后 30 秒内排到候选末尾，避免继续踩同一个坏 IP。 */
    private const val API_IP_FAIL_MS = 30 * 1000L

    /** 请求失败后只重测 API IP 候选的节流间隔（单域名定向恢复，不波及镜像与反代）。 */
    private const val API_IP_RETRY_MIN_INTERVAL_MS = 8 * 1000L

    private lateinit var prefs: SharedPreferences
    private var initialized = false
    private var appContext: Context? = null
    private val autoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var lastAutoRefreshAt = 0L
    @Volatile
    private var lastApiIpRefreshAt = 0L
    @Volatile
    private var apiIpRefreshing = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /** api.github.com 直连 IP -> 失败截止时间（只保存在内存，30 秒后自动失效）。 */
    private val apiIpFailUntil = ConcurrentHashMap<String, Long>()
    private var networkTag = 0L

    /** 一次镜像探测结果；speedMbps 为 -1 表示未测吞吐（如计费网络或延迟没进前列）。 */
    data class MirrorProbe(
        val prefix: String,
        val latencyMs: Long,
        val ok: Boolean,
        val speedMbps: Double = -1.0
    )

    /** 镜像运行期健康记录：fails 为连续失败次数，until 为冷却截止时间（0 表示未冷却）。 */
    data class MirrorHealth(val fails: Int, val until: Long)

    /**
     * 镜像能力声明（借鉴 github-chinese 的源能力标注）：
     * scenes 声明该镜像支持哪些场景（download 下载 / image 头像图片），
     * skipHosts 声明该镜像不转发的目标主机，选源时直接跳过，避免拿不支持该场景的镜像白试。
     */
    data class MirrorMeta(
        val scenes: Set<String> = setOf(SCENE_DOWNLOAD),
        val skipHosts: Set<String> = emptySet()
    )

    private var mirrorMeta: Map<String, MirrorMeta> = emptyMap()
    /** 上一轮成功拉取的远程镜像目录（原始值），用于检测「固定镜像被远程配置移除」。 */
    private var remoteCatalog: List<String> = emptyList()
    private val refreshLock = Any()
    private var refreshTask: CompletableDeferred<Boolean>? = null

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

    /**
     * 镜像目录变更提示（一次性）：远程配置移除用户固定/常用的镜像时告知用户，
     * 由用户手动关闭；仅在成功拉取远程配置并确认目录发生变化时产生，拉取失败不会误报。
     */
    var mirrorNotice by mutableStateOf<String?>(null)
        private set

    fun dismissMirrorNotice() {
        mirrorNotice = null
    }

    var mirrorHealth by mutableStateOf<Map<String, MirrorHealth>>(emptyMap())
        private set

    /** 远程配置单独用更短的超时：配置源全部不可达时尽快进入内置镜像测速，不拖慢启动。 */
    private val configClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()

    private val speedClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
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
        mirrorHealth = decodeHealth(prefs.getString(KEY_MIRROR_HEALTH, null))
        mirrorMeta = decodeMeta(prefs.getString(KEY_MIRROR_META, null))
        probeUrl = normalizeProbeUrl(prefs.getString(KEY_PROBE_URL, null)) ?: ""
        networkTag = prefs.getLong(KEY_NETWORK_TAG, 0L)
        remoteCatalog = decodeList(prefs.getString(KEY_REMOTE_CATALOG, null))
        initialized = true
    }

    /**
     * 当前测速样本候选（去重、按优先级）：远程配置 / 上次成功的样本 → 编译期兜底。
     * 供下载测速、自定义地址测试与模板校验共用，避免单个固定地址失效导致集体测速失败。
     */
    fun probeCandidates(): List<String> = probeCandidatesInternal(null)

    /** 本地模板校验 / 等价地址归一使用的示例链接（不发起请求）。 */
    fun sampleProbeUrl(): String = normalizeProbeUrl(probeUrl) ?: FALLBACK_PROBES.first()

    private fun probeCandidatesInternal(remoteProbe: String?): List<String> {
        val out = ArrayList<String>()
        normalizeProbeUrl(remoteProbe)?.let { if (it !in out) out.add(it) }
        normalizeProbeUrl(probeUrl)?.let { if (it !in out) out.add(it) }
        FALLBACK_PROBES.forEach { if (it !in out) out.add(it) }
        return out
    }

    /**
     * 校验测速样本地址：只允许 GitHub 域名、https、无账号密码与查询串、以 .apk / .zip 结尾，
     * 保证样本符合 ZIP 文件头校验，避免远程配置把测速流量指向任意站点或非 ZIP 资源。
     */
    private fun normalizeProbeUrl(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty() || v.length > 300 || !v.startsWith("https://") || v.any { it.isWhitespace() }) return null
        val u = v.toHttpUrlOrNull() ?: return null
        val host = u.host.lowercase()
        if (host != "github.com" && !host.endsWith(".github.com")) return null
        if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null) return null
        val path = u.encodedPath.lowercase()
        if (!path.endsWith(".apk") && !path.endsWith(".zip")) return null
        return v
    }

    private fun defaultMeta(prefix: String): MirrorMeta =
        if (prefix in DEFAULT_IMAGE_MIRRORS) {
            MirrorMeta(setOf(SCENE_DOWNLOAD, SCENE_IMAGE))
        } else {
            MirrorMeta()
        }

    fun metaFor(prefix: String): MirrorMeta = mirrorMeta[prefix] ?: defaultMeta(prefix)

    /** 设置页展示用：该镜像支持的能力。 */
    fun sceneLabel(prefix: String): String {
        val meta = metaFor(prefix)
        return buildString {
            append("下载")
            if (SCENE_IMAGE in meta.scenes) append(" · 头像")
        }
    }

    private fun supportsScene(prefix: String, scene: String, targetHost: String? = null): Boolean {
        val meta = metaFor(prefix)
        if (scene !in meta.scenes) return false
        if (!targetHost.isNullOrBlank() && meta.skipHosts.any { it.equals(targetHost, ignoreCase = true) }) return false
        return true
    }

    /**
     * 头像等图片加速可用的镜像（按测速结果排序）：
     * 只挑选声明支持 image 场景、且未把目标主机列入 skipHosts 的镜像。
     */
    fun imageMirrors(targetUrl: String? = null): List<String> {
        if (mirrors.isEmpty()) return emptyList()
        val host = targetUrl?.toHttpUrlOrNull()?.host
        val ok = ranked.filter { it.ok && supportsScene(it.prefix, SCENE_IMAGE, host) }
        val orderedOk = sortProbes(ok)
        val rest = mirrors.filter { it !in orderedOk && supportsScene(it, SCENE_IMAGE, host) }
        return (orderedOk + rest).distinct()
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
     * 请求期刚失败的 IP 排到末尾（30 秒），避免下一个请求继续落到同一个坏 IP；
     * 全部失败才由 OkHttp 回落系统 DNS。
     */
    fun apiIpCandidates(): List<String> {
        val now = System.currentTimeMillis()
        val ok = apiIpOrder()
        val rest = apiIps.filter { it !in ok } + DEFAULT_API_IPS.filter { it !in ok && it !in apiIps }
        val all = (ok + rest).distinct()
        val (healthy, failed) = all.partition { (apiIpFailUntil[it] ?: 0L) <= now }
        return healthy + failed
    }

    /** 直连 api.github.com 的请求失败时调用：当前 IP 记 30 秒失败，并后台只重测 API IP 候选。 */
    fun reportApiIpFailure(ip: String?) {
        if (ip.isNullOrBlank()) return
        apiIpFailUntil[ip] = System.currentTimeMillis() + API_IP_FAIL_MS
        requestApiIpRefresh()
    }

    /** 直连请求成功时清掉该 IP 的失败标记，让它按测速结果恢复正常排序。 */
    fun reportApiIpSuccess(ip: String?) {
        if (ip.isNullOrBlank()) return
        apiIpFailUntil.remove(ip)
    }

    /**
     * 单域名定向恢复：请求失败后只探测 API IP 候选（不重测镜像与反代），
     * 成功后更新排序并清空运行期线路健康记忆，让下一个请求优先尝试新的首选 IP。
     */
    private fun requestApiIpRefresh() {
        if (updating) return
        val now = System.currentTimeMillis()
        if (apiIpRefreshing) return
        if (now - lastApiIpRefreshAt < API_IP_RETRY_MIN_INTERVAL_MS) return
        lastApiIpRefreshAt = now
        apiIpRefreshing = true
        autoScope.launch {
            try {
                val candidates = (apiIps + DEFAULT_API_IPS).distinct()
                val probes = probeApiIps(candidates)
                if (probes.any { it.ok }) {
                    val okIps = probes.filter { it.ok }.map { it.prefix }
                    mainHandler.post {
                        apiIpRanked = probes
                        okIps.forEach { apiIpFailUntil.remove(it) }
                        if (::prefs.isInitialized) persist()
                        runCatching { GithubApi.clearRouteHealth() }
                    }
                }
            } catch (_: Exception) {
                // 定向重测失败不覆盖现有候选，留给下一次失败或全量刷新继续尝试
            } finally {
                apiIpRefreshing = false
            }
        }
    }

    /**
     * 按当前测速结果排序的候选下载镜像（只保留声明支持下载场景的镜像）：
     * 手动固定的镜像最前（若仍在池中）→ 有吞吐数据按速度降序、其余按延迟升序 →
     * 冷却中（连续失败）→ 本次失败的 → 尚未测速的。直连由 DownloadStore 追加在末尾保底。
     */
    fun downloadMirrors(): List<String> {
        if (!::prefs.isInitialized && mirrors.isEmpty()) {
            // 尚未 init 时兜底
            return DEFAULT_MIRRORS
        }
        val now = System.currentTimeMillis()
        val allowed = { p: String -> supportsScene(p, SCENE_DOWNLOAD) }
        val ok = ranked.filter { it.ok && allowed(it.prefix) }
        val healthy = sortProbes(ok.filter { !isCooling(it.prefix, now) })
        val cooling = sortProbes(ok.filter { isCooling(it.prefix, now) })
        val failed = ranked.filter { !it.ok && allowed(it.prefix) }.map { it.prefix }
        val pool = mirrors.filter(allowed)
        val ordered = (healthy + cooling + failed).distinct()
        val full = (ordered + pool.filter { it !in ordered }).distinct()
        val pin = runCatching { SettingsStore.pinnedMirror }.getOrDefault("")
        return if (pin.isNotBlank() && pool.contains(pin)) {
            (listOf(pin) + full.filter { it != pin }).distinct()
        } else full
    }

    private fun sortProbes(list: List<MirrorProbe>): List<String> {
        val fast = list.filter { it.speedMbps > 0 }.sortedByDescending { it.speedMbps }.map { it.prefix }
        val normal = list.filter { it.speedMbps <= 0 }.sortedBy { it.latencyMs }.map { it.prefix }
        return fast + normal
    }

    private fun isCooling(prefix: String, now: Long = System.currentTimeMillis()): Boolean {
        val h = mirrorHealth[prefix] ?: return false
        return h.until > now
    }

    /** 设置页读取用：当前各镜像的健康与冷却状态。 */
    fun mirrorHealthSnapshot(): Map<String, MirrorHealth> = mirrorHealth

    /**
     * 下载失败（系统下载管理器报错、自动切换线路）时调用：连续失败 2 次进入 30 分钟冷却，
     * 冷却期间排到候选末尾但仍保留，冷却过期后重新计数。
     */
    fun reportMirrorFailure(url: String) {
        val prefix = findByUrl(url) ?: return
        val now = System.currentTimeMillis()
        val old = mirrorHealth[prefix]
        val baseFails = if (old != null && (old.until == 0L || old.until > now)) old.fails else 0
        val fails = (baseFails + 1).coerceAtMost(99)
        val until = if (fails >= COOLDOWN_FAIL_THRESHOLD) now + COOLDOWN_MS else 0L
        mirrorHealth = mirrorHealth + (prefix to MirrorHealth(fails, until))
        if (::prefs.isInitialized) persist()
    }

    /** 某镜像成功完成一次下载时调用：清掉它的连续失败计数与冷却。 */
    fun reportMirrorSuccess(url: String) {
        val prefix = findByUrl(url) ?: return
        val old = mirrorHealth[prefix] ?: return
        if (old.fails == 0 && old.until == 0L) return
        mirrorHealth = mirrorHealth - prefix
        if (::prefs.isInitialized) persist()
    }

    /** 根据失败请求的 URL 主机名找回对应的镜像前缀；直连 URL 不属于任何镜像时返回 null。 */
    private fun findByUrl(url: String): String? {
        val host = url.toHttpUrlOrNull()?.host ?: return null
        return mirrors.firstOrNull { prefix ->
            val base = prefix.substringBefore('#').trimEnd('/')
            base.toHttpUrlOrNull()?.host == host
        }
    }

    fun okCount(): Int = ranked.count { it.ok }

    /** 当前活动网络的标识（API 23+）；拿不到返回 0，此时不做网络变化判断。 */
    private fun currentNetworkTag(): Long {
        val ctx = appContext ?: return 0L
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return 0L
            cm.activeNetwork?.networkHandle ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun hasApiRoute(): Boolean =
        apiLatencyMs >= 0 || apiIpRanked.any { it.ok } || apiMirrorRanked.any { it.ok }

    /**
     * API 直连是否可用：系统 DNS 直连可用，或至少有一个测速通过的 api.github.com 候选 IP
     * （请求实际会经应用内 DNS 落到该 IP）。二者任一可用即视为直连可用，避免误把可用直连排到反代后面。
     */
    fun directApiUsable(): Boolean = apiLatencyMs >= 0 || apiIpRanked.any { it.ok }

    private fun hasDownloadRoute(): Boolean = ranked.any { it.ok }

    /**
     * 上次测速结果是否仍可复用：全部线路可用保留 6 小时；只有 API 或下载一侧可用时保留 15 分钟；
     * 全部不可用视为过期，下次进入时重新测速。
     */
    fun isFresh(): Boolean {
        if (lastUpdatedAt <= 0) return false
        // Wi-Fi 与移动网络切换、或重新接入新网络后，原来的排序不一定仍然最快，重新测一次。
        val currentTag = currentNetworkTag()
        if (currentTag > 0 && networkTag > 0 && currentTag != networkTag) {
            // 网络切换后旧连接可能已经半开，先丢弃连接池再重测
            runCatching { GithubApi.evictConnections() }
            return false
        }
        val age = System.currentTimeMillis() - lastUpdatedAt
        val apiOk = hasApiRoute()
        val dlOk = hasDownloadRoute()
        return when {
            apiOk && dlOk -> age < TTL_FULL_MS
            apiOk || dlOk -> age < TTL_DEGRADED_MS
            else -> false
        }
    }

    /**
     * 启动时调用：测速结果仍在有效期内就直接复用；同时后台拉一次远程配置，
     * 只有远端 version 变化（镜像列表或候选 IP 变了）才强制重测，否则继续用缓存。
     */
    suspend fun ensureFresh(context: Context): Boolean {
        if (isFresh()) {
            autoScope.launch { checkRemoteVersion() }
            return false
        }
        return refresh(context, manual = false)
    }

    private suspend fun checkRemoteVersion() {
        if (updating) return
        val remote = withContext(Dispatchers.IO) { runCatching { fetchRemote() }.getOrNull() } ?: return
        if (remote.version <= 0 || remote.version == configVersion) return
        val ctx = appContext ?: return
        refresh(ctx, manual = false)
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
        val ipChanged = apiIpRanked.any { it.ok }
        if (apiLatencyMs < 0 && !ipChanged) return
        apiLatencyMs = -1L
        if (ipChanged) {
            apiIpRanked = apiIpRanked.map { if (it.ok) it.copy(ok = false, latencyMs = -1L) else it }
        }
        if (::prefs.isInitialized) persist()
    }

    /**
     * 启动时或手动触发：拉取远程配置 → 校验 → 并发测速 → 保存。
     * 在调用方的主线程协程里使用；内部切到 IO 完成阻塞请求。
     * 全部线路都不可用时保留上一次的有效结果，不覆盖已排好的线路。
     * 并发调用（如自动刷新进行中用户又点「立即更新」）会合并到同一次任务并共享结果，
     * 不再直接返回 false 让手动刷新看起来「没反应」。
     */
    suspend fun refresh(context: Context, manual: Boolean = false): Boolean {
        val mine = CompletableDeferred<Boolean>()
        var join: CompletableDeferred<Boolean>? = null
        var isOwner = false
        synchronized(refreshLock) {
            val running = refreshTask
            if (running != null) {
                join = running
            } else {
                refreshTask = mine
                updating = true
                isOwner = true
            }
        }
        if (!isOwner) return join!!.await()
        var ok = false
        try {
            lastError = null
            val outcome = withContext(Dispatchers.IO) { runCatching { doRefresh() } }
            val failure = outcome.exceptionOrNull()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val result = outcome.getOrNull()
            if (result == null) {
                // 把具体异常带出来，避免所有失败都只显示「请检查网络连接」难以定位。
                val reason = failure?.message?.trim().orEmpty().ifBlank {
                    failure?.javaClass?.simpleName ?: "未知错误"
                }
                lastError = "更新失败：请检查网络连接（$reason）"
            } else {
                val usable = result.probes.any { it.ok } || result.apiMirrorProbes.any { it.ok } ||
                    result.apiIpProbes.any { it.ok } || result.apiLatencyMs >= 0
                if (!usable) {
                    lastError = result.warning ?: "更新失败：所有线路均不可用，继续使用上次结果"
                } else {
                    mirrors = result.mirrors
                    ranked = result.probes
                    apiLatencyMs = result.apiLatencyMs
                    apiMirrors = result.apiMirrors
                    apiMirrorRanked = result.apiMirrorProbes
                    apiIps = result.apiIps
                    apiIpRanked = result.apiIpProbes
                    mirrorMeta = result.meta
                    if (result.probes.any { it.ok }) probeUrl = result.probeUrl
                    lastUpdatedAt = System.currentTimeMillis()
                    networkTag = currentNetworkTag()
                    source = result.source
                    configVersion = result.version
                    remoteCatalog = result.remoteCatalog
                    lastError = result.warning
                    if (result.removedPinned != null) {
                        // 固定镜像被远程配置移除：恢复自动选择并提示一次，避免用户以为线路无故失效。
                        runCatching { SettingsStore.updatePinnedMirror("") }
                        val host = result.removedPinned.substringBefore('#').toHttpUrlOrNull()?.host
                            ?: result.removedPinned
                        mirrorNotice = "固定的下载镜像 $host 已从远程配置移除，已恢复自动选择"
                    }
                    persist()
                    // 测速结果变了，之前运行期记下的线路失败状态一并清零，让新排序生效。
                    runCatching { GithubApi.clearRouteHealth() }
                    runCatching { GithubApi.evictConnections() }
                    apiIpFailUntil.clear()
                    ok = true
                }
            }
        } finally {
            synchronized(refreshLock) {
                updating = false
                refreshTask = null
            }
            mine.complete(ok)
        }
        return ok
    }

    private data class RemoteConfig(
        val mirrors: List<String>,
        val version: Int,
        val source: String,
        val apiMirrors: List<String>,
        val apiIps: List<String>,
        val meta: Map<String, MirrorMeta> = emptyMap(),
        val probeUrl: String? = null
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
        val warning: String?,
        val meta: Map<String, MirrorMeta> = emptyMap(),
        val probeUrl: String = "",
        val removedPinned: String? = null,
        val remoteCatalog: List<String> = emptyList()
    )

    private data class ProbeBundle(
        val dl: List<MirrorProbe>,
        val apiMirrors: List<MirrorProbe>,
        val apiIps: List<MirrorProbe>,
        val apiLatency: Long,
        val probeUrl: String
    )

    private data class DownloadProbeResult(val probes: List<MirrorProbe>, val probeUrl: String)

    private fun doRefresh(): RefreshResult {
        val remote = runCatching { fetchRemote() }.getOrNull()
        // 远程配置优先，但不足 MAX_MIRRORS 时用上次列表和内置镜像补足，避免远程只给少量节点时池子变小。
        // 所有镜像（含远程）都要通过严格校验；等价写法（末尾斜杠、后缀差异）只保留一条。
        val merged = ArrayList<String>()
        val seenKeys = HashSet<String>()
        val nextMeta = HashMap<String, MirrorMeta>()
        (remote?.mirrors.orEmpty() + mirrors + DEFAULT_MIRRORS).forEach { item ->
            val v = item.trim()
            if (merged.size >= MAX_MIRRORS) return@forEach
            if (runCatching { DownloadStore.accelUrlError(v) }.getOrNull() != null) return@forEach
            val key = runCatching { DownloadStore.canonicalAccel(v) }.getOrElse { v }
            if (!seenKeys.add(key)) return@forEach
            merged.add(v)
            nextMeta[v] = remote?.meta?.get(v) ?: mirrorMeta[v] ?: defaultMeta(v)
        }
        val baseList = merged
        val apiMirrorList = (remote?.apiMirrors?.takeIf { it.isNotEmpty() }
            ?: apiMirrors.takeIf { it.isNotEmpty() }
            ?: DEFAULT_API_MIRRORS)
            .mapNotNull { normalizeApiMirror(it) }
            .distinct()
            .take(6)
        val apiIpList = (remote?.apiIps?.takeIf { it.isNotEmpty() }
            ?: apiIps.takeIf { it.isNotEmpty() }
            ?: DEFAULT_API_IPS)
            .map { it.trim() }
            .filter { it.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) }
            .distinct()
            .take(MAX_API_IPS)

        val probeCandidates = probeCandidatesInternal(remote?.probeUrl)
        val bundle = runBlocking {
            // 每一路探测独立兜底：任何一路出现意外异常都不影响其余线路与整体更新结果。
            val a = async(Dispatchers.IO) {
                runCatching { probeMirrorsWithFallback(baseList, probeCandidates) }.getOrElse {
                    DownloadProbeResult(
                        baseList.map { MirrorProbe(it, -1L, false) },
                        probeCandidates.firstOrNull() ?: sampleProbeUrl()
                    )
                }
            }
            val b = async(Dispatchers.IO) {
                runCatching { probeApiMirrors(apiMirrorList) }
                    .getOrDefault(apiMirrorList.map { MirrorProbe(it, -1L, false) })
            }
            val c = async(Dispatchers.IO) {
                runCatching { probeApiIps(apiIpList) }
                    .getOrDefault(apiIpList.map { MirrorProbe(it, -1L, false) })
            }
            val d = async(Dispatchers.IO) { runCatching { probeApi() }.getOrDefault(-1L) }
            val dlResult = a.await()
            ProbeBundle(dlResult.probes, b.await(), c.await(), d.await(), dlResult.probeUrl)
        }
        val ok = bundle.dl.count { it.ok }
        val apiOk = bundle.apiIps.count { it.ok } + bundle.apiMirrors.count { it.ok }
        val warning = when {
            ok == 0 -> "所有下载加速线路均不可用，文件将直连 GitHub 下载"
            apiOk == 0 && bundle.apiLatency < 0 -> "API 直连与所有加速线路均不可用，请检查网络或切换网络后重试"
            else -> null
        }
        val nextRemote = remote?.mirrors.orEmpty()
        val pinned = runCatching { SettingsStore.pinnedMirror }.getOrDefault("")
        // 只有「成功拉取到非空远程目录」且「上一轮也有远程目录记录」时才判断移除，
        // 避免远程配置源全部不可达（remote == null）时把临时失败误报为「镜像被移除」。
        val removedPinned = if (
            remote != null && nextRemote.isNotEmpty() && pinned.isNotBlank() &&
            remoteCatalog.isNotEmpty() &&
            remoteCatalog.any { catalogKey(it) == catalogKey(pinned) } &&
            nextRemote.none { catalogKey(it) == catalogKey(pinned) }
        ) pinned else null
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
            warning = warning,
            meta = baseList.associateWith { nextMeta[it] ?: defaultMeta(it) },
            probeUrl = bundle.probeUrl,
            removedPinned = removedPinned,
            remoteCatalog = nextRemote
        )
    }

    private fun catalogKey(value: String): String =
        runCatching { DownloadStore.canonicalAccel(value) }.getOrElse { value.trim() }

    private fun fetchRemote(): RemoteConfig? = runBlocking(Dispatchers.IO) {
        coroutineScope {
            val jobs = CONFIG_URLS.map { url -> async(Dispatchers.IO) { runCatching { fetchOne(url) }.getOrNull() } }
            // 谁先成功用谁；全部失败返回 null。select 返回后其余源随作用域取消。
            val remaining = jobs.toMutableList()
            var found: RemoteConfig? = null
            while (found == null && remaining.isNotEmpty()) {
                val done = select<Pair<RemoteConfig?, Deferred<RemoteConfig?>>> {
                    remaining.forEach { job -> job.onAwait { it to job } }
                }
                remaining.remove(done.second)
                found = done.first
            }
            found
        }
    }

    /**
     * 校验并规范化 API 反代前缀：只接受 https、无账号密码、无模板/查询串、非 GitHub 自身域名，
     * 并自动补齐末尾斜杠，避免 `前缀 + 接口路径` 拼出无效地址。
     */
    private fun normalizeApiMirror(raw: String): String? {
        val v = raw.trim()
        if (v.isEmpty() || v.length > 200 || v.contains("@") || v.contains("#") ||
            v.contains("?") || v.contains("{") || !v.startsWith("https://")
        ) return null
        val base = if (v.endsWith("/")) v else "$v/"
        val baseError = runCatching { DownloadStore.accelUrlError(base) }.getOrElse { "校验异常" }
        if (baseError != null) return null
        val url = base.toHttpUrlOrNull() ?: return null
        if (url.query != null || url.fragment != null) return null
        return base
    }

    private fun fetchOne(url: String): RemoteConfig? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Cache-Control", "no-cache")
            .build()
        configClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val text = response.body?.string() ?: return null
            if (text.length > 64 * 1024) return null
            val obj = JSONObject(text)
            val arr = obj.optJSONArray("mirrors") ?: return null
            val list = ArrayList<String>()
            val meta = HashMap<String, MirrorMeta>()
            for (i in 0 until arr.length()) {
                val v = arr.opt(i)
                var prefix = ""
                var itemMeta: MirrorMeta? = null
                when (v) {
                    is String -> prefix = v
                    is JSONObject -> {
                        val base = v.optString("base").ifBlank { v.optString("prefix") }
                        prefix = when (v.optString("type")) {
                            "release" -> base + "#release"
                            "param" -> base + "#param"
                            "noproto" -> base + "#noproto"
                            else -> base
                        }
                        val scenes = readStringArray(v.optJSONArray("scenes"))
                            .filter { it == SCENE_DOWNLOAD || it == SCENE_IMAGE }
                            .toSet()
                            .ifEmpty { setOf(SCENE_DOWNLOAD) }
                        val skipHosts = readStringArray(v.optJSONArray("skipHosts"))
                            .map { it.trim().lowercase() }
                            .filter { it.isNotEmpty() }
                            .toSet()
                        itemMeta = MirrorMeta(scenes, skipHosts)
                    }
                    else -> ""
                }
                prefix = prefix.trim()
                val prefixError = runCatching { DownloadStore.accelUrlError(prefix) }.getOrElse { "校验异常" }
                if (prefixError != null) continue
                list.add(prefix)
                if (itemMeta != null) meta[prefix] = itemMeta
            }
            if (list.isEmpty()) return null
            val probeRaw = when (val p = obj.opt("probe")) {
                is String -> p
                is JSONObject -> p.optString("url")
                else -> ""
            }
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
                    .mapNotNull { normalizeApiMirror(it) }
                    .distinct()
                    .take(6),
                apiIps = readStringArray(obj.optJSONArray("api_ips"))
                    .filter { it.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")) }
                    .take(MAX_API_IPS),
                meta = meta,
                probeUrl = normalizeProbeUrl(probeRaw)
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

    /** 依次用候选测速样本探测全部下载镜像；某轮有任一镜像可用即停止，全部失败才换下一个样本。 */
    private fun probeMirrorsWithFallback(list: List<String>, candidates: List<String>): DownloadProbeResult {
        var last: List<MirrorProbe> = emptyList()
        for (probe in candidates) {
            val probes = probeMirrors(list, probe)
            if (probes.any { it.ok }) return DownloadProbeResult(probes, probe)
            last = probes
        }
        return DownloadProbeResult(last, candidates.firstOrNull() ?: sampleProbeUrl())
    }

    private fun probeMirrors(list: List<String>, probeUrl: String): List<MirrorProbe> = runBlocking {
        // 第一步：全部候选各读 2KB 测可达性与延迟，筛掉不可用节点。
        val first = coroutineScope {
            list.map { prefix -> async(Dispatchers.IO) { probeOne(prefix, probeUrl) } }.awaitAll()
        }
        // 第二步（借鉴 komi-store 的 bestOfTwo）：对首轮偏慢的节点复测一次取较小值。
        // 首轮慢往往来自 TLS 握手 / 建连，复测复用连接后更接近真实延迟，减少排序抖动；
        // 只复测成功且 >= RETEST_MIN_MS 的前 RETEST_MAX 个，并发上限 4、单次超时 3.5s，不拖慢整体刷新。
        val slow = first.filter { it.ok && it.latencyMs >= RETEST_MIN_MS }
            .sortedByDescending { it.latencyMs }
            .take(RETEST_MAX)
        val latency = if (slow.isEmpty()) first else {
            val gate = Semaphore(RETEST_CONCURRENCY)
            val again = coroutineScope {
                slow.map { p ->
                    async(Dispatchers.IO) {
                        val retry = gate.withPermit { probeOne(p.prefix, probeUrl, RETEST_TIMEOUT_MS) }
                        p.prefix to retry
                    }
                }.awaitAll().toMap()
            }
            first.map { p ->
                val r = again[p.prefix]
                if (r != null && r.ok && r.latencyMs >= 0 && r.latencyMs < p.latencyMs) {
                    p.copy(latencyMs = r.latencyMs)
                } else {
                    p
                }
            }
        }
        // 第三步：只对延迟前几名测真实吞吐（计费网络/省流量模式跳过，省流量）。
        if (!allowSpeedTest()) return@runBlocking latency
        val top = latency.filter { it.ok }.sortedBy { it.latencyMs }.take(SPEED_CANDIDATES)
        if (top.isEmpty()) return@runBlocking latency
        val speeds = coroutineScope {
            top.map { probe ->
                async(Dispatchers.IO) { probe.prefix to measureSpeed(probe.prefix, probeUrl) }
            }.awaitAll()
        }.toMap()
        latency.map { p ->
            val speed = speeds[p.prefix] ?: -1.0
            if (speed > 0) p.copy(speedMbps = speed) else p
        }
    }

    /**
     * 探测单个镜像：只读最多 2KB 即关闭响应，避免不支持 Range 的镜像把整个文件推过来。
     * 除了状态码与字节数，还校验文件头必须是 ZIP（PK）——测速样本是 APK，
     * 这样返回 200 拦截页 / 错误页的镜像不会被误判为可用并排到最前。
     * 2KB 只反映可达性和延迟，吞吐由 [measureSpeed] 对前列候选另测。
     */
    private fun probeOne(prefix: String, probeUrl: String, timeoutMs: Long = 0L): MirrorProbe {
        val start = System.nanoTime()
        return try {
            val target = DownloadStore.buildAccelUrl(probeUrl, prefix)
            val request = Request.Builder()
                .url(target)
                .header("Range", "bytes=0-2047")
                .header("User-Agent", UA)
                .build()
            val call = probeClient.newCall(request)
            if (timeoutMs > 0) call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            call.execute().use { response ->
                val buf = ByteArray(2048)
                var total = 0
                response.body?.let { body ->
                    body.byteStream().use { ins ->
                        while (total < buf.size) {
                            val n = ins.read(buf, total, buf.size - total)
                            if (n <= 0) break
                            total += n
                        }
                    }
                }
                val ok = (response.code == 200 || response.code == 206) && total >= 2 &&
                    isZipMagic(buf[0], buf[1])
                MirrorProbe(prefix, if (ok) (System.nanoTime() - start) / 1_000_000 else -1L, ok)
            }
        } catch (_: Exception) {
            MirrorProbe(prefix, -1L, false)
        }
    }

    /** APK / ZIP 文件头 "PK"；用于识别镜像返回的 HTML 拦截页或错误文本。 */
    private fun isZipMagic(b0: Byte, b1: Byte): Boolean =
        b0 == 0x50.toByte() && b1 == 0x4B.toByte()

    /**
     * 吞吐测速：Range 请求最多 256KB，读满 256KB、或读够 64KB 且已耗时 250ms、或总时长 2 秒即停，
     * 按实际读到的字节数换算 Mbps。失败、文件头不是 ZIP 或读到的数据太少返回 -1。
     */
    private fun measureSpeed(prefix: String, probeUrl: String): Double {
        val startedAt = System.nanoTime()
        var total = 0
        var headerOk = false
        val head = ByteArray(2)
        var headLen = 0
        try {
            val target = DownloadStore.buildAccelUrl(probeUrl, prefix)
            val request = Request.Builder()
                .url(target)
                .header("Range", "bytes=0-${SPEED_BYTES - 1}")
                .header("User-Agent", UA)
                .build()
            speedClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return -1.0
                val body = response.body ?: return -1.0
                body.byteStream().use { ins ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        if (headLen < 2) {
                            val need = 2 - headLen
                            val copy = minOf(need, n)
                            System.arraycopy(buf, 0, head, headLen, copy)
                            headLen += copy
                            if (headLen == 2) headerOk = isZipMagic(head[0], head[1])
                        }
                        total += n
                        val elapsed = (System.nanoTime() - startedAt) / 1_000_000
                        if (total >= SPEED_BYTES) break
                        if (total >= SPEED_MIN_BYTES && elapsed >= SPEED_MIN_MS) break
                        if (elapsed >= SPEED_MAX_MS) break
                    }
                }
            }
        } catch (_: Exception) {
            // 已读到的字节仍可给出参考速度
        }
        if (!headerOk) return -1.0
        if (total < 16 * 1024) return -1.0
        val seconds = ((System.nanoTime() - startedAt) / 1_000_000_000.0).coerceAtLeast(0.05)
        return total * 8.0 / 1_000_000.0 / seconds
    }

    /** 计费网络或开启了省流量模式时跳过吞吐测速，只保留延迟排序。 */
    private fun allowSpeedTest(): Boolean {
        val ctx = appContext ?: return true
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return false
            cm.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        } catch (_: Exception) {
            true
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

    /** 探测用共享调度器与连接池：每个 IP 单独建 client 只是换 DNS，不再各自创建线程池。 */
    private val probeDispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }
    private val probePool = okhttp3.ConnectionPool(0, 1, TimeUnit.SECONDS)

    private fun probeApiIpOne(ip: String): MirrorProbe {
        val start = System.nanoTime()
        return try {
            val ipClient = OkHttpClient.Builder()
                .dispatcher(probeDispatcher)
                .connectionPool(probePool)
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
            .putString(KEY_MIRROR_HEALTH, encodeHealth(mirrorHealth))
            .putString(KEY_MIRROR_META, encodeMeta(mirrorMeta))
            .putLong(KEY_NETWORK_TAG, networkTag)
            .putString(KEY_PROBE_URL, probeUrl)
            .putString(
                KEY_REMOTE_CATALOG,
                JSONArray().apply { remoteCatalog.forEach { put(it) } }.toString()
            )
            .apply()
    }

    private fun encodeMeta(map: Map<String, MirrorMeta>): String {
        val arr = JSONArray()
        map.forEach { (prefix, meta) ->
            arr.put(
                JSONObject()
                    .put("p", prefix)
                    .put("s", JSONArray(meta.scenes.toList()))
                    .put("h", JSONArray(meta.skipHosts.toList()))
            )
        }
        return arr.toString()
    }

    private fun decodeMeta(raw: String?): Map<String, MirrorMeta> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val arr = JSONArray(raw)
            val out = HashMap<String, MirrorMeta>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("p")
                if (p.isBlank()) continue
                val scenes = readStringArray(o.optJSONArray("s"))
                    .filter { it == SCENE_DOWNLOAD || it == SCENE_IMAGE }
                    .toSet()
                    .ifEmpty { setOf(SCENE_DOWNLOAD) }
                val skipHosts = readStringArray(o.optJSONArray("h"))
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                out[p] = MirrorMeta(scenes, skipHosts)
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun encodeProbes(list: List<MirrorProbe>): String {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(
                JSONObject()
                    .put("p", p.prefix)
                    .put("ms", p.latencyMs)
                    .put("ok", p.ok)
                    .put("spd", p.speedMbps)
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

    private fun encodeHealth(map: Map<String, MirrorHealth>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, JSONObject().put("f", v.fails).put("u", v.until)) }
        return obj.toString()
    }

    private fun decodeHealth(raw: String?): Map<String, MirrorHealth> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val out = HashMap<String, MirrorHealth>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = obj.optJSONObject(k) ?: continue
                out[k] = MirrorHealth(o.optInt("f", 0), o.optLong("u", 0L))
            }
            out
        } catch (_: Exception) {
            emptyMap()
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
                    list.add(
                        MirrorProbe(
                            prefix = p,
                            latencyMs = o.optLong("ms", -1L),
                            ok = o.optBoolean("ok", false),
                            speedMbps = o.optDouble("spd", -1.0).let { if (it.isNaN()) -1.0 else it }
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }
}
