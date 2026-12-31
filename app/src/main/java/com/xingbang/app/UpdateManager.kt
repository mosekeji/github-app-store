package com.xingbang.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 版本更新检查：
 * - 每次启动自动检查一次，有新版本时由根界面弹窗提示；
 * - 设置 → 关于 → 版本 可手动检查；
 * - 更新源支持码云（默认，国内更稳）与 GitHub：GitHub 源并行竞速官方接口与可信 API 反代，
 *   主源失败时自动尝试另一源，并在检查结果中注明发生了回退。
 */
object UpdateManager {
    private const val UA = "Xingbang-UpdateChecker/1.0 (Android)"
    private const val GITEE_LATEST = "https://gitee.com/api/v5/repos/mstf/github-app-store/releases/latest"
    private const val GITHUB_LATEST = "https://api.github.com/repos/mosekeji/github-app-store/releases/latest"
    private const val GITEE_PAGE = "https://gitee.com/mstf/github-app-store/releases/tag"
    private const val GITHUB_PAGE = "https://github.com/mosekeji/github-app-store/releases/tag"

    // 更新检查是轻量请求，超时不宜过长：主源卡住时要尽快交给备用线路，避免用户等半分钟。
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    /** 编译期可信的 API 反代前缀：GitHub 源在国内网络下用它竞速，不携带 Token。 */
    private val TRUSTED_GITHUB_MIRRORS = listOf("https://gh-proxy.org/", "https://gh-proxy.com/")

    data class UpdateInfo(
        val tag: String,
        val title: String,
        val notes: String,
        val apkName: String,
        val apkUrl: String?,
        val apkSize: Long,
        val pageUrl: String,
        val source: String
    ) {
        val sourceLabel: String get() = sourceName(source)
    }

    /** 检查中（设置页显示转圈）。 */
    var checking by mutableStateOf(false)
        private set
    /** 手动检查的结果提示。 */
    var lastCheckMessage by mutableStateOf<String?>(null)
    /** 待提示的新版本；根界面监听后弹窗，关闭时置空。 */
    var pendingUpdate by mutableStateOf<UpdateInfo?>(null)

    fun sourceName(source: String): String = if (source == "github") "GitHub" else "码云"

    private fun cleanNotes(body: String): String =
        body.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                when {
                    line.startsWith("###") -> "【${line.trimStart('#').trim()}】"
                    line.startsWith("- ") || line.startsWith("* ") -> "• ${line.substring(2).trim()}"
                    else -> line
                }
            }
            .joinToString("\n")
            .take(900)

    private fun parseGitee(json: JSONObject): UpdateInfo {
        val tag = json.optString("tag_name").trim()
        if (tag.isEmpty()) throw IOException("码云 Release 缺少版本号")
        var apkName = ""
        var apkUrl: String? = null
        var apkSize = 0L
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val n = a.optString("name")
                if (!n.endsWith(".apk", ignoreCase = true)) continue
                val url = a.optString("browser_download_url").ifBlank { a.optString("download_url") }
                if (url.isNotBlank()) {
                    apkName = n
                    apkUrl = url
                    apkSize = a.optLong("size")
                    if (apkName.contains("星榜") || apkName.contains("xingbang")) break
                }
            }
        }
        return UpdateInfo(
            tag = tag,
            title = json.optString("name").ifBlank { tag },
            notes = cleanNotes(json.optString("body")),
            apkName = apkName,
            apkUrl = apkUrl,
            apkSize = apkSize,
            pageUrl = "$GITEE_PAGE/$tag",
            source = "gitee"
        )
    }

    private fun parseGithub(json: JSONObject): UpdateInfo {
        val tag = json.optString("tag_name").trim()
        if (tag.isEmpty()) {
            val msg = json.optString("message")
            throw IOException(if (msg.isNotBlank()) "GitHub：${msg.take(60)}" else "GitHub Release 缺少版本号")
        }
        var apkName = ""
        var apkUrl: String? = null
        var apkSize = 0L
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val n = a.optString("name")
                if (!n.endsWith(".apk", ignoreCase = true)) continue
                val url = a.optString("browser_download_url")
                if (url.isNotBlank()) {
                    apkName = n
                    apkUrl = url
                    apkSize = a.optLong("size")
                    if (apkName.contains("xingbang", ignoreCase = true)) break
                }
            }
        }
        return UpdateInfo(
            tag = tag,
            title = json.optString("name").ifBlank { tag },
            notes = cleanNotes(json.optString("body")),
            apkName = apkName,
            apkUrl = apkUrl,
            apkSize = apkSize,
            pageUrl = json.optString("html_url").ifBlank { "$GITHUB_PAGE/$tag" },
            source = "github"
        )
    }

    private fun fetchUrl(url: String, source: String, withToken: Boolean): UpdateInfo {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
        if (withToken) {
            val token = runCatching { SettingsStore.githubToken.trim() }.getOrDefault("")
            if (token.isNotEmpty()) builder.header("Authorization", "Bearer $token")
        }
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                throw IOException("${sourceName(source)} 返回 HTTP ${response.code}")
            }
            val json = runCatching { JSONObject(body) }.getOrElse {
                throw IOException("${sourceName(source)} 返回格式异常")
            }
            return if (source == "github") parseGithub(json) else parseGitee(json)
        }
    }

    /** GitHub 源候选线路：官方直连（可带 Token）+ 已测速 API 反代 + 编译期可信镜像。 */
    private fun githubCandidates(): List<Pair<String, Boolean>> {
        val list = ArrayList<Pair<String, Boolean>>()
        list.add(GITHUB_LATEST to true)
        val extra = runCatching { NetworkConfig.apiMirrorOrder() }.getOrDefault(emptyList())
        (extra + TRUSTED_GITHUB_MIRRORS)
            .map { it.trim() }
            .filter { it.startsWith("https://") && !it.contains("api.github.com") }
            .distinct()
            .take(4)
            .forEach { list.add(it.trimEnd('/') + "/" + GITHUB_LATEST to false) }
        return list
    }

    /** 并行竞速：取第一条成功返回的有效 Release 信息；全部失败才抛错交给上层回退。 */
    private suspend fun fetchGithub(): UpdateInfo = coroutineScope {
        val candidates = githubCandidates()
        val results = Channel<Result<UpdateInfo>>(candidates.size)
        val jobs = candidates.map { (url, withToken) ->
            launch(Dispatchers.IO) {
                runCatching { results.send(runCatching { fetchUrl(url, "github", withToken) }) }
            }
        }
        try {
            var winner: UpdateInfo? = null
            var last: Throwable? = null
            var remaining = candidates.size
            while (winner == null && remaining > 0) {
                remaining--
                results.receive().fold(
                    onSuccess = { winner = it },
                    onFailure = { last = it }
                )
            }
            winner ?: throw (last ?: IOException("GitHub 线路均不可用"))
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    private suspend fun fetch(source: String): UpdateInfo =
        if (source == "github") fetchGithub()
        else withContext(Dispatchers.IO) { fetchUrl(GITEE_LATEST, "gitee", false) }

    private fun versionParts(version: String): List<Int> =
        Regex("\\d+")
            .findAll(version.trim().removePrefix("v").substringBefore('-'))
            .map { it.value.toIntOrNull() ?: 0 }
            .toList()

    /** 比较版本号：latest 是否比 current 新（分段数字比较，忽略前缀 v）。 */
    fun isNewer(latest: String, current: String): Boolean {
        val a = versionParts(latest)
        val b = versionParts(current)
        if (a.isEmpty()) return false
        val count = maxOf(a.size, b.size)
        for (i in 0 until count) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun friendly(e: Throwable): String {
        val raw = (e.message ?: "").trim()
        return when {
            raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ||
                raw.contains("timed out", ignoreCase = true) ||
                e is java.net.UnknownHostException ||
                e is java.net.SocketTimeoutException -> "网络连接失败，请检查网络或切换更新源"
            raw.isEmpty() -> "网络异常，请稍后重试"
            else -> raw.take(80)
        }
    }

    /**
     * 检查更新。manual=true 时会写入 [lastCheckMessage] 供设置页展示；
     * 启动自动检查失败时静默，不打扰用户。
     */
    suspend fun check(manual: Boolean) {
        if (checking) return
        checking = true
        if (manual) lastCheckMessage = "正在检查更新…"
        val primary = SettingsStore.updateSource
        val order = if (primary == "github") listOf("github", "gitee") else listOf("gitee", "github")
        var found: UpdateInfo? = null
        var lastError: Throwable? = null
        try {
            for (src in order) {
                try {
                    found = fetch(src)
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }
            val info = found ?: throw (lastError ?: IOException("无法连接更新服务器"))
            val current = BuildConfig.VERSION_NAME
            // 主源失败自动回退时把原因写清楚，避免「选了 GitHub 却显示来源：码云」被当成开关失效。
            val fallback = if (info.source != primary)
                " · ${sourceName(primary)}源不可用，已自动回退${info.sourceLabel}" else ""
            if (isNewer(info.tag, current)) {
                if (!manual && SettingsStore.skippedUpdateTag == info.tag) {
                    // 用户点过「稍后」：本次不再弹窗，手动检查仍会提示。
                    lastCheckMessage = "发现新版本 ${info.tag}（已选择稍后）· 来源：${info.sourceLabel}$fallback"
                } else {
                    pendingUpdate = info
                    lastCheckMessage = "发现新版本 ${info.tag} · 来源：${info.sourceLabel}$fallback"
                }
            } else {
                lastCheckMessage = "已是最新版本 v$current · 来源：${info.sourceLabel}$fallback"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (manual) lastCheckMessage = "检查失败：${friendly(e)}"
        } finally {
            checking = false
        }
    }
}
