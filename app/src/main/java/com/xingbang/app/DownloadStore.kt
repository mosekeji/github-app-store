package com.xingbang.app

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object DownloadStore {
    private const val PREFS = "xingbang_downloads"
    private const val KEY_TASKS = "tasks"
    private const val MAX_CANDIDATES = 8
    private const val MAX_ACCEL_LENGTH = 200

    private lateinit var prefs: android.content.SharedPreferences
    private var initialized = false
    val tasks = mutableStateListOf<DownloadTask>()

    /** 校验在后台线程读文件算哈希，结果投递到主线程更新任务列表。 */
    private val verifyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val verifying = ConcurrentHashMap.newKeySet<Long>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        load()
        initialized = true
    }

    private fun load() {
        tasks.clear()
        val raw = prefs.getString(KEY_TASKS, "[]") ?: "[]"
        try {
            val arr = JSONArray(raw)
            val seenIds = HashSet<Long>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                val id = o.optLong("id")
                // 旧记录损坏或重复写入时跳过重复 id，避免列表 key 冲突导致崩溃。
                if (!seenIds.add(id)) continue
                val candidates = decodeCandidates(o.optJSONArray("candidates"))
                    .ifEmpty { listOf(url) }
                tasks.add(
                    DownloadTask(
                        id = id,
                        owner = o.optString("owner"),
                        repo = o.optString("repo"),
                        tag = o.optString("tag"),
                        fileName = o.optString("fileName"),
                        size = o.optLong("size"),
                        url = url,
                        relPath = o.optString("relPath"),
                        createdAt = o.optLong("createdAt"),
                        candidates = candidates,
                        attempt = o.optInt("attempt", 0).coerceIn(0, candidates.lastIndex.coerceAtLeast(0)),
                        sha256 = o.optString("sha256").takeIf { it.isNotBlank() },
                        verify = o.optString("verify").takeIf { it.isNotBlank() }
                    )
                )
            }
        } catch (_: Exception) {
            // 忽略损坏的本地记录
        }
    }

    private fun decodeCandidates(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val list = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotBlank()) list.add(s)
        }
        return list
    }

    /** 序列化写入本地；先复制快照再遍历，避免与其它线程修改列表时抛出并发修改异常。 */
    @Synchronized
    private fun persist() {
        if (!initialized) return
        val snapshot = tasks.toList()
        val arr = JSONArray()
        snapshot.forEach { t ->
            val cand = JSONArray()
            t.candidates.forEach { cand.put(it) }
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("owner", t.owner)
                    .put("repo", t.repo)
                    .put("tag", t.tag)
                    .put("fileName", t.fileName)
                    .put("size", t.size)
                    .put("url", t.url)
                    .put("relPath", t.relPath)
                    .put("createdAt", t.createdAt)
                    .put("candidates", cand)
                    .put("attempt", t.attempt)
                    .put("sha256", t.sha256 ?: "")
                    .put("verify", t.verify ?: "")
            )
        }
        prefs.edit().putString(KEY_TASKS, arr.toString()).apply()
    }

    /**
     * 拼接镜像下载地址，支持多类公益镜像的写法：
     * - `https://mirror/` 前缀：mirror/https://github.com/owner/repo/...
     * - `https://mirror/#noproto` 去掉协议的路径：mirror/github.com/owner/repo/...
     * - `https://mirror/#release` release 短路径：mirror/owner/repo/tag/file
     * - `https://mirror/#param` 参数式：mirror/?url=<encoded>
     * - 含 `{url}` / `{url_raw}` 的模板
     */
    /**
     * 校验自定义 / 远程加速地址（借鉴 github-chinese 的严格模板校验）：
     * 必须 https、长度不超过 200、不含空白与账号密码、仅允许一个占位符且必须出现在域名之后、
     * 拒绝 GitHub 自身域名（github.com / *.githubusercontent.com）避免把请求绕回自己形成循环，
     * 并用示例下载链接实际套用一遍，确保套用后域名不变。返回错误原因，合法返回 null。
     */
    fun accelUrlError(raw: String): String? {
        val a = raw.trim()
        if (a.isEmpty()) return "请填写加速地址"
        if (a.length > MAX_ACCEL_LENGTH) return "地址过长（最多 $MAX_ACCEL_LENGTH 个字符）"
        if (!a.startsWith("https://")) return "加速地址必须以 https:// 开头"
        if (a.any { it.isWhitespace() }) return "地址不能包含空格或换行"
        if (a.contains("@")) return "地址不能包含账号或密码"
        val suffix = listOf("#noproto", "#release", "#param").firstOrNull { a.endsWith(it) }
        if (suffix == null && a.contains("#")) return "不支持该 # 后缀，仅支持 #noproto / #release / #param"
        val base = if (suffix != null) a.removeSuffix(suffix) else a
        // 用字面量计数而不用正则：Android 的 ICU 正则要求 `{` 与 `}` 同时转义（`\{url(?:_raw)?\}`），
        // 写法不对会抛 PatternSyntaxException，既会让输入框校验闪退，也会让刷新直接失败。
        val placeholderCount = base.split("{url}").size - 1 + (base.split("{url_raw}").size - 1)
        if (placeholderCount > 1) return "只能包含一个 {url} 或 {url_raw} 占位符"
        if (placeholderCount == 0 && base.contains("{url")) return "占位符写法错误，仅支持 {url} / {url_raw}"
        val body = if (placeholderCount > 0) base.substringBefore("{url") else base
        val parsedPrefix = body.toHttpUrlOrNull() ?: return "地址格式无效"
        if (isSelfHost(parsedPrefix.host)) return "不能填写 GitHub 自身域名"
        if (placeholderCount == 0 && suffix == null) {
            // 纯前缀：去掉末尾斜杠后仍必须是合法地址（避免 "https://" 之类）
            if (parsedPrefix.host.isBlank()) return "地址格式无效"
        }
        val sample = buildAccelUrl(NetworkConfig.sampleProbeUrl(), a)
        val sampleUrl = sample.toHttpUrlOrNull() ?: return "模板套用后的地址无效"
        if (!sampleUrl.host.equals(parsedPrefix.host, ignoreCase = true)) return "模板不能修改目标域名"
        if (isSelfHost(sampleUrl.host)) return "不能填写 GitHub 自身域名"
        return null
    }

    private fun isSelfHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "github.com" || h.endsWith(".github.com") ||
            h == "githubusercontent.com" || h.endsWith(".githubusercontent.com")
    }

    /** 校验失败只返回 false，绝不让 UI 线程因为校验异常闪退。 */
    fun isValidAccel(raw: String): Boolean = runCatching { accelUrlError(raw) == null }.getOrDefault(false)

    /** 等价地址归一（末尾斜杠、后缀与占位符写法套用后相同视为同一线路），用于去重。 */
    fun canonicalAccel(raw: String): String =
        runCatching { buildAccelUrl(NetworkConfig.sampleProbeUrl(), raw.trim()) }.getOrDefault(raw.trim())

    fun buildAccelUrl(original: String, accel: String): String {
        val raw = accel.trim()
        if (raw.isEmpty()) return original
        return when {
            raw.contains("{url_raw}") -> raw.replace("{url_raw}", original)
            raw.contains("{url}") -> raw.replace("{url}", URLEncoder.encode(original, "UTF-8"))
            raw.endsWith("#noproto") -> {
                val path = original.removePrefix("https://").removePrefix("http://")
                raw.removeSuffix("#noproto").trimEnd('/') + "/" + path
            }
            raw.endsWith("#release") -> {
                val path = original
                    .removePrefix("https://github.com/")
                    .removePrefix("http://github.com/")
                    .replace("releases/download/", "")
                raw.removeSuffix("#release").trimEnd('/') + "/" + path
            }
            raw.endsWith("#param") -> {
                val base = raw.removeSuffix("#param").trimEnd('/')
                val sep = if (base.contains("?")) "&" else "?"
                base + sep + "url=" + URLEncoder.encode(original, "UTF-8")
            }
            else -> raw.trimEnd('/') + "/" + original
        }
    }

    /**
     * 下载候选线路顺序：
     * 用户自定义加速地址（若有）→ 自动更新的镜像（按测速延迟排序）→ GitHub 直连（永远保底）。
     */
    fun candidateUrls(original: String): List<String> {
        // 只有 GitHub 自身的 https 地址才允许镜像重写，其它来源直接原样下载。
        if (!TrafficClassifier.isMirrorableUrl(original)) return listOf(original)
        val out = ArrayList<String>()
        val custom = SettingsStore.downloadAccel.trim()
        if (custom.isNotEmpty() && isValidAccel(custom)) out.add(buildAccelUrl(original, custom))
        if (SettingsStore.mirrorsEnabled) {
            NetworkConfig.downloadMirrors().forEach { prefix ->
                if (prefix.isNotBlank() && prefix.trim() != custom) out.add(buildAccelUrl(original, prefix))
            }
        }
        // 镜像再多也必须给直连留一个位置：先取前 N-1 条线路，再把直连放到末尾。
        val viaMirror = out.distinct().take(MAX_CANDIDATES - 1)
        return (viaMirror + original).distinct()
    }

    private fun sanitizeSegment(value: String): String =
        value.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace("..", "_").trim().ifBlank { "file" }

    @Synchronized
    fun enqueue(context: Context, pending: PendingDownload): Long? {
        val candidates = if (pending.directOnly) listOf(pending.url) else candidateUrls(pending.url)
        return start(context, pending, candidates, 0, 0)
    }

    /** 用指定候选线路的第 attempt 条创建系统下载任务。 */
    @Synchronized
    private fun start(
        context: Context,
        pending: PendingDownload,
        candidates: List<String>,
        attempt: Int,
        insertAt: Int
    ): Long? {
        if (candidates.isEmpty()) return null
        // 从指定位置起找第一条能解析成合法 URL 的候选；非法地址自动跳过，避免整单下载失败。
        var idx = attempt.coerceIn(0, candidates.lastIndex)
        var uri: Uri? = null
        while (idx < candidates.size) {
            val parsed = candidates[idx].toHttpUrlOrNull()?.toString()?.let(Uri::parse)
            if (parsed != null) {
                uri = parsed
                break
            }
            idx++
        }
        val target = uri ?: return null
        val safeOwner = sanitizeSegment(pending.owner)
        val safeRepo = sanitizeSegment(pending.repo)
        val safeTag = sanitizeSegment(pending.tag)
        val safeName = sanitizeSegment(pending.fileName)
        val subPath = "星榜/$safeOwner/$safeRepo/$safeTag/$safeName"
        val dm = context.getSystemService(DownloadManager::class.java) ?: return null

        val request = DownloadManager.Request(target)
            .setTitle(pending.fileName)
            .setDescription("${pending.owner}/${pending.repo} · ${pending.tag}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(!SettingsStore.wifiOnly)
            .setAllowedOverRoaming(false)
            .setMimeType(guessMime(pending.fileName))
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, subPath)

        val id = try {
            dm.enqueue(request)
        } catch (_: Exception) {
            return null
        }
        val task = DownloadTask(
            id = id,
            owner = pending.owner,
            repo = pending.repo,
            tag = pending.tag,
            fileName = pending.fileName,
            size = pending.size,
            url = pending.url,
            relPath = subPath,
            createdAt = System.currentTimeMillis(),
            candidates = candidates,
            attempt = idx,
            sha256 = pending.sha256,
            verify = null
        )
        if (insertAt in 0..tasks.size) tasks.add(insertAt, task) else tasks.add(0, task)
        persist()
        return id
    }

    /**
     * 当前线路失败时自动切到下一条候选（换线路后从头下载）。
     * 返回 true 表示已用新线路重新入队。
     */
    @Synchronized
    fun failover(context: Context, task: DownloadTask): Boolean {
        val index = tasks.indexOfFirst { it.id == task.id }
        if (index < 0) return false
        // 记下当前线路失败，连续失败的镜像会短暂冷却并排到候选末尾。
        val failedUrl = task.candidates.getOrNull(task.attempt) ?: task.url
        NetworkConfig.reportMirrorFailure(failedUrl)
        var next = task.attempt + 1
        if (next >= task.candidates.size) {
            NetworkConfig.requestAutoRefresh()
            return false
        }
        try {
            context.getSystemService(DownloadManager::class.java)?.remove(task.id)
        } catch (_: Exception) {
        }
        tasks.removeAt(index)
        persist()
        val pending = PendingDownload(
            task.owner, task.repo, task.tag, task.fileName, task.size, task.url, sha256 = task.sha256
        )
        while (next < task.candidates.size) {
            val newId = start(context, pending, task.candidates, next, insertAt = index.coerceAtMost(tasks.size))
            if (newId != null) return true
            next++
        }
        return false
    }

    /** 用户点「重试」：重新生成候选列表，从第一条开始。 */
    @Synchronized
    fun retry(context: Context, task: DownloadTask): Long? {
        val index = tasks.indexOfFirst { it.id == task.id }.takeIf { it >= 0 } ?: 0
        try {
            context.getSystemService(DownloadManager::class.java)?.remove(task.id)
        } catch (_: Exception) {
        }
        tasks.removeAll { it.id == task.id }
        persist()
        val pending = PendingDownload(
            task.owner, task.repo, task.tag, task.fileName, task.size, task.url, sha256 = task.sha256
        )
        // 只有 GitHub 域名上的文件才走镜像；码云等更新包保持直连，避免拼出无效地址。
        val isGitHub = task.url.toHttpUrlOrNull()?.host?.equals("github.com", ignoreCase = true) == true
        val candidates = if (isGitHub) candidateUrls(task.url) else listOf(task.url)
        return start(context, pending, candidates, 0, insertAt = index.coerceAtMost(tasks.size))
    }

    /** 扫描所有失败的下载任务，还有剩余候选线路的自动切换重试。返回切换数量。 */
    @Synchronized
    fun failoverFailed(context: Context): Int {
        val snapshot = tasks.toList()
        if (snapshot.isEmpty()) return 0
        val statuses = queryStatuses(context, snapshot.map { it.id })
        var count = 0
        for (t in snapshot) {
            val st = statuses[t.id] ?: continue
            if (st.state == DownloadManager.STATUS_FAILED && t.attempt + 1 < t.candidates.size) {
                if (failover(context, t)) count++
            }
        }
        return count
    }

    /** 取消 / 删除失败任务：同时让系统下载管理器删除对应记录与临时文件。 */
    @Synchronized
    fun remove(context: Context, id: Long) {
        try {
            context.getSystemService(DownloadManager::class.java)?.remove(id)
        } catch (_: Exception) {
        }
        tasks.removeAll { it.id == id }
        persist()
    }

    /** 只移除已完成任务的记录，保留 Download/星榜 里已经下载好的文件。 */
    @Synchronized
    fun removeRecord(id: Long) {
        tasks.removeAll { it.id == id }
        persist()
    }

    /**
     * 下载完成后按 Release 的 digest 校验 SHA-256：通过记 "ok"，不匹配记 "fail"，
     * 读不到文件（厂商限制等）记 "skip"，不阻塞下载、不删除文件。同一任务只校验一次。
     */
    fun requestVerify(context: Context, task: DownloadTask) {
        val expect = task.sha256 ?: return
        // "skip" 表示上次没读到文件（厂商限制/文件尚未落盘），允许之后再试。
        if (task.verify != null && task.verify != "skip") return
        if (!verifying.add(task.id)) return
        val ctx = context.applicationContext
        verifyScope.launch {
            val actual = runCatching { computeSha256(ctx, task.id) }.getOrNull()
            verifying.remove(task.id)
            val result = when {
                actual == null -> "skip"
                actual.equals(expect, ignoreCase = true) -> "ok"
                else -> "fail"
            }
            mainHandler.post { applyVerify(task.id, result) }
        }
    }

    @Synchronized
    private fun applyVerify(id: Long, result: String) {
        val index = tasks.indexOfFirst { it.id == id }
        if (index >= 0 && (tasks[index].verify == null || tasks[index].verify == "skip")) {
            tasks[index] = tasks[index].copy(verify = result)
            persist()
        }
    }

    /** 启动时补校验：上次退出一段时间后已完成但还没校验的任务。 */
    fun resumeVerify(context: Context) {
        val pending = tasks.filter { it.sha256 != null && (it.verify == null || it.verify == "skip") }
        if (pending.isEmpty()) return
        val statuses = queryStatuses(context, pending.map { it.id })
        pending.forEach { task ->
            if (statuses[task.id]?.state == DownloadManager.STATUS_SUCCESSFUL) requestVerify(context, task)
        }
    }

    /** 通过 DownloadManager 打开已完成文件并计算 SHA-256；打不开返回 null。 */
    private fun computeSha256(context: Context, id: Long): String? {
        val dm = context.getSystemService(DownloadManager::class.java) ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0L
        fun digestStream(stream: java.io.InputStream): String {
            stream.use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    total += n
                }
            }
            if (total <= 0) return ""
            val sb = StringBuilder(64)
            for (b in md.digest()) sb.append(String.format("%02x", b.toInt() and 0xFF))
            return sb.toString()
        }
        val pfd: ParcelFileDescriptor? = runCatching { dm.openDownloadedFile(id) }.getOrNull()
        if (pfd != null) {
            val hex = runCatching {
                digestStream(ParcelFileDescriptor.AutoCloseInputStream(pfd))
            }.getOrNull()
            if (!hex.isNullOrBlank()) return hex
        }
        val uri = runCatching { dm.getUriForDownloadedFile(id) }.getOrNull() ?: return null
        return runCatching {
            context.contentResolver.openInputStream(uri)?.let { digestStream(it) }?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun queryStatuses(context: Context, ids: List<Long>): Map<Long, DownloadStatus> {
        if (ids.isEmpty()) return emptyMap()
        val dm = context.getSystemService(DownloadManager::class.java) ?: return emptyMap()
        val out = HashMap<Long, DownloadStatus>()
        try {
            dm.query(DownloadManager.Query().setFilterById(*ids.toLongArray())).use { cursor ->
                if (cursor == null) return out
                val idIdx = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val bytesIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val reasonIdx = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)
                while (cursor.moveToNext()) {
                    out[cursor.getLong(idIdx)] = DownloadStatus(
                        state = cursor.getInt(statusIdx),
                        downloaded = if (bytesIdx >= 0) cursor.getLong(bytesIdx) else 0L,
                        total = if (totalIdx >= 0) cursor.getLong(totalIdx) else -1L,
                        reason = if (reasonIdx >= 0) cursor.getInt(reasonIdx) else 0
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun open(context: Context, task: DownloadTask): Boolean {
        val dm = context.getSystemService(DownloadManager::class.java) ?: return false
        return try {
            val uri = dm.getUriForDownloadedFile(task.id) ?: return false
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, guessMime(task.fileName))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "打开 ${task.fileName}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "gz", "tgz" -> "application/gzip"
        "tar" -> "application/x-tar"
        "7z" -> "application/x-7z-compressed"
        "rar" -> "application/vnd.rar"
        "exe", "msi" -> "application/vnd.microsoft.portable-executable"
        "dmg", "pkg" -> "application/x-apple-diskimage"
        "deb" -> "application/vnd.debian.binary-package"
        "rpm" -> "application/x-rpm"
        "pdf" -> "application/pdf"
        "txt", "md" -> "text/plain"
        else -> "application/octet-stream"
    }

    fun failureText(reason: Int): String = when (reason) {
        DownloadManager.ERROR_CANNOT_RESUME -> "无法继续下载"
        DownloadManager.ERROR_DEVICE_NOT_FOUND -> "存储设备不可用"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "文件已存在"
        DownloadManager.ERROR_FILE_ERROR -> "文件写入失败"
        DownloadManager.ERROR_HTTP_DATA_ERROR -> "网络数据错误"
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "存储空间不足"
        DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "重定向过多"
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "下载地址返回异常状态"
        DownloadManager.ERROR_UNKNOWN -> "未知错误"
        else -> "错误码 $reason"
    }
}

data class DownloadTask(
    val id: Long,
    val owner: String,
    val repo: String,
    val tag: String,
    val fileName: String,
    val size: Long,
    val url: String,
    val relPath: String,
    val createdAt: Long,
    val candidates: List<String> = emptyList(),
    val attempt: Int = 0,
    /** Release 资产自带的 SHA-256；为空表示不校验。 */
    val sha256: String? = null,
    /** 校验结果：null 未校验，"ok" 通过，"fail" 不匹配，"skip" 读不到文件。 */
    val verify: String? = null
) {
    /** 当前使用的线路主机名，如 gh-proxy.com 或 raw.githubusercontent.com（直连）。 */
    val lineHost: String
        get() = candidates.getOrNull(attempt)?.toHttpUrlOrNull()?.host
            ?: url.toHttpUrlOrNull()?.host
            ?: "直连"

    val lineLabel: String
        get() = if (candidates.size > 1) "线路 ${attempt + 1}/${candidates.size} · $lineHost" else "直连 · $lineHost"
}

data class DownloadStatus(
    val state: Int,
    val downloaded: Long,
    val total: Long,
    val reason: Int
)

object AccelTester {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    private class ProbeTestFailure(message: String, val tryNextProbe: Boolean) : IOException(message)

    fun test(accel: String): Result<Long> {
        val a = accel.trim()
        DownloadStore.accelUrlError(a)?.let { return Result.failure(IOException(it)) }
        var lastError: String = "连接失败"
        for (probe in NetworkConfig.probeCandidates()) {
            val outcome = testOne(a, probe)
            outcome.getOrNull()?.let { return Result.success(it) }
            val failure = outcome.exceptionOrNull() ?: IOException("测试失败")
            lastError = failure.message ?: "连接失败"
            // 连接超时 / 不可达是加速地址本身的问题，换样本只会重复等待；HTTP 错误或返回非 ZIP 才换下一个样本。
            if (failure !is ProbeTestFailure || !failure.tryNextProbe) break
        }
        return Result.failure(IOException(lastError))
    }

    private fun testOne(a: String, probeUrl: String): Result<Long> {
        val target = DownloadStore.buildAccelUrl(probeUrl, a)
        return try {
            val request = Request.Builder()
                .url(target)
                .header("Range", "bytes=0-65535")
                .header("User-Agent", "Xingbang/${BuildConfig.VERSION_NAME} (Android)")
                .build()
            val start = System.nanoTime()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(ProbeTestFailure("HTTP ${response.code}", tryNextProbe = true))
                }
                val bytes = response.body?.bytes()
                if (bytes == null || bytes.size < 2) {
                    return Result.failure(ProbeTestFailure("返回内容为空", tryNextProbe = true))
                }
                // 测速样本是 APK / ZIP，文件头必须是 ZIP（PK），防止把返回拦截页/错误页的地址判成可用。
                if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) {
                    return Result.failure(
                        ProbeTestFailure("返回内容不是有效文件（可能被拦截或返回了错误页）", tryNextProbe = true)
                    )
                }
                Result.success((System.nanoTime() - start) / 1_000_000)
            }
        } catch (e: Exception) {
            Result.failure(IOException(e.message ?: "连接失败"))
        }
    }
}
