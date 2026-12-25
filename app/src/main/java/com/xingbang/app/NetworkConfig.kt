package com.xingbang.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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
    private const val UA = "Xingbang/0.3 (Android)"

    private lateinit var prefs: SharedPreferences
    private var initialized = false

    /** 一次镜像探测结果。 */
    data class MirrorProbe(val prefix: String, val latencyMs: Long, val ok: Boolean)

    var mirrors by mutableStateOf<List<String>>(emptyList())
        private set
    var ranked by mutableStateOf<List<MirrorProbe>>(emptyList())
        private set
    var apiLatencyMs by mutableStateOf(-1L)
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
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mirrors = decodeMirrors(prefs.getString(KEY_MIRRORS, null)).ifEmpty { DEFAULT_MIRRORS }
        ranked = decodeRanked(prefs.getString(KEY_RANKED, null))
        lastUpdatedAt = prefs.getLong(KEY_UPDATED_AT, 0L)
        source = prefs.getString(KEY_SOURCE, null)?.takeIf { it.isNotBlank() } ?: "内置默认"
        configVersion = prefs.getInt(KEY_VERSION, 0)
        apiLatencyMs = prefs.getLong(KEY_API_LATENCY, -1L)
        initialized = true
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

    /**
     * 启动时或手动触发：拉取远程配置 → 校验 → 并发测速 → 保存。
     * 在调用方的主线程协程里使用；内部切到 IO 完成阻塞请求。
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
        mirrors = result.mirrors
        ranked = result.probes
        apiLatencyMs = result.apiLatencyMs
        lastUpdatedAt = System.currentTimeMillis()
        source = result.source
        configVersion = result.version
        lastError = result.warning
        persist()
        return true
    }

    private data class RemoteConfig(val mirrors: List<String>, val version: Int, val source: String)

    private data class RefreshResult(
        val mirrors: List<String>,
        val probes: List<MirrorProbe>,
        val apiLatencyMs: Long,
        val source: String,
        val version: Int,
        val warning: String?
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
        val probes = probeMirrors(baseList)
        val api = probeApi()
        val ok = probes.count { it.ok }
        return RefreshResult(
            mirrors = baseList,
            probes = probes,
            apiLatencyMs = api,
            source = remote?.source ?: if (lastUpdatedAt > 0) source else "内置默认",
            version = remote?.version ?: configVersion,
            warning = if (ok == 0) "所有加速线路均不可用，文件将直连 GitHub 下载" else null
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
                source = label
            )
        }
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
        val rankArr = JSONArray()
        ranked.forEach { p ->
            rankArr.put(
                JSONObject()
                    .put("p", p.prefix)
                    .put("ms", p.latencyMs)
                    .put("ok", p.ok)
            )
        }
        prefs.edit()
            .putString(KEY_MIRRORS, mirrorArr.toString())
            .putString(KEY_RANKED, rankArr.toString())
            .putLong(KEY_UPDATED_AT, lastUpdatedAt)
            .putString(KEY_SOURCE, source)
            .putInt(KEY_VERSION, configVersion)
            .putLong(KEY_API_LATENCY, apiLatencyMs)
            .apply()
    }

    private fun decodeMirrors(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.startsWith("https://")) list.add(s)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun decodeRanked(raw: String?): List<MirrorProbe> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<MirrorProbe>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("p")
                if (p.startsWith("https://")) {
                    list.add(MirrorProbe(p, o.optLong("ms", -1L), o.optBoolean("ok", false)))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }
}
