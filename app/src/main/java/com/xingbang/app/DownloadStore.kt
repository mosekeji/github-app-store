package com.xingbang.app

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.mutableStateListOf
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object DownloadStore {
    private const val PREFS = "xingbang_downloads"
    private const val KEY_TASKS = "tasks"

    private lateinit var prefs: android.content.SharedPreferences
    private var initialized = false
    val tasks = mutableStateListOf<DownloadTask>()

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
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                tasks.add(
                    DownloadTask(
                        id = o.optLong("id"),
                        owner = o.optString("owner"),
                        repo = o.optString("repo"),
                        tag = o.optString("tag"),
                        fileName = o.optString("fileName"),
                        size = o.optLong("size"),
                        url = o.optString("url"),
                        relPath = o.optString("relPath"),
                        createdAt = o.optLong("createdAt")
                    )
                )
            }
        } catch (_: Exception) {
            // 忽略损坏的本地记录
        }
    }

    private fun persist() {
        val arr = JSONArray()
        tasks.forEach { t ->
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
            )
        }
        prefs.edit().putString(KEY_TASKS, arr.toString()).apply()
    }

    fun buildAccelUrl(original: String, accel: String): String {
        val a = accel.trim()
        if (a.isEmpty()) return original
        return when {
            a.contains("{url_raw}") -> a.replace("{url_raw}", original)
            a.contains("{url}") -> a.replace("{url}", URLEncoder.encode(original, "UTF-8"))
            else -> a.trimEnd('/') + "/" + original
        }
    }

    private fun sanitizeSegment(value: String): String =
        value.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace("..", "_").trim().ifBlank { "file" }

    fun enqueue(context: Context, pending: PendingDownload): Long? {
        val accel = SettingsStore.downloadAccel.trim()
        val targetUrl = buildAccelUrl(pending.url, accel)
        val uri = targetUrl.toHttpUrlOrNull()?.toString()?.let(Uri::parse) ?: return null
        val safeOwner = sanitizeSegment(pending.owner)
        val safeRepo = sanitizeSegment(pending.repo)
        val safeTag = sanitizeSegment(pending.tag)
        val safeName = sanitizeSegment(pending.fileName)
        val subPath = "星榜/$safeOwner/$safeRepo/$safeTag/$safeName"
        val dm = context.getSystemService(DownloadManager::class.java) ?: return null

        val request = DownloadManager.Request(uri)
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
        tasks.add(
            0,
            DownloadTask(
                id = id,
                owner = pending.owner,
                repo = pending.repo,
                tag = pending.tag,
                fileName = pending.fileName,
                size = pending.size,
                url = pending.url,
                relPath = subPath,
                createdAt = System.currentTimeMillis()
            )
        )
        persist()
        return id
    }

    /** 取消 / 删除失败任务：同时让系统下载管理器删除对应记录与临时文件。 */
    fun remove(context: Context, id: Long) {
        try {
            context.getSystemService(DownloadManager::class.java)?.remove(id)
        } catch (_: Exception) {
        }
        tasks.removeAll { it.id == id }
        persist()
    }

    /** 只移除已完成任务的记录，保留 Download/星榜 里已经下载好的文件。 */
    fun removeRecord(id: Long) {
        tasks.removeAll { it.id == id }
        persist()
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
    val createdAt: Long
)

data class DownloadStatus(
    val state: Int,
    val downloaded: Long,
    val total: Long,
    val reason: Int
)

object AccelTester {
    private const val PROBE = "https://raw.githubusercontent.com/github/gitignore/main/README.md"
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    fun test(accel: String): Result<Long> {
        val a = accel.trim()
        if (a.isEmpty()) return Result.failure(IOException("请先填写加速地址"))
        if (!a.startsWith("https://")) return Result.failure(IOException("加速地址必须以 https:// 开头"))
        val target = DownloadStore.buildAccelUrl(PROBE, a)
        return try {
            val request = Request.Builder()
                .url(target)
                .header("Range", "bytes=0-65535")
                .header("User-Agent", "Xingbang/0.1 (Android)")
                .build()
            val start = System.nanoTime()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return Result.failure(IOException("HTTP ${response.code}"))
                val bytes = response.body?.bytes()
                if (bytes == null || bytes.isEmpty()) return Result.failure(IOException("返回内容为空"))
                Result.success((System.nanoTime() - start) / 1_000_000)
            }
        } catch (e: Exception) {
            Result.failure(IOException(e.message ?: "连接失败"))
        }
    }
}
