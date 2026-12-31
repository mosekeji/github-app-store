package com.xingbang.app

import android.content.Context
import android.util.LruCache
import android.webkit.WebResourceResponse
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * README 图片加速：WebView 的 shouldInterceptRequest 把 GitHub 图片主机交给这里，
 * 直连与至多两个声明支持 image 场景的镜像并行竞速，先返回有效图片者胜出；
 * 只接受真实图片文件头（拒绝 HTML 拦截页），单张上限 5MB，内存 + 磁盘缓存；全部失败返回 null，
 * 由 WebView 回退为直接加载原始地址。外部图床（shields.io 等）不拦截、不经过镜像。
 */
internal object ReadmeImageLoader {
    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_DISK_FILES = 150
    private const val MAX_DISK_BYTES = 20L * 1024 * 1024
    private const val FAIL_TTL = 3 * 60 * 1000L
    private const val MAX_MIRRORS = 2
    private const val WAIT_TIMEOUT_MS = 6500L
    private const val MEMORY_CACHE_BYTES = 8 * 1024 * 1024

    data class ImageData(val bytes: ByteArray, val mime: String)

    private val memory = object : LruCache<String, ImageData>(MEMORY_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageData): Int = value.bytes.size
    }
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val gate = Semaphore(4, true)

    @Volatile
    private var diskDir: File? = null

    fun init(context: Context) {
        if (diskDir != null) return
        diskDir = File(context.applicationContext.filesDir, "readme_images").apply { runCatching { mkdirs() } }
    }

    private val dispatcher = Dispatcher().apply {
        maxRequests = 24
        maxRequestsPerHost = 8
    }

    private val client = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val UA get() = "Xingbang/${BuildConfig.VERSION_NAME} (Android)"

    /** 只拦截 GitHub 的 README 图片主机；外部图床保持直连。 */
    fun matches(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        if (u.scheme != "https") return false
        val host = u.host.lowercase()
        return when {
            host == "raw.githubusercontent.com" -> true
            host == "user-images.githubusercontent.com" -> true
            host == "github.com" -> u.encodedPath.startsWith("/user-attachments/")
            else -> false
        }
    }

    /** WebView 回调使用：匹配并成功取到有效图片才返回响应，否则返回 null 走原始地址。 */
    fun responseFor(url: String): WebResourceResponse? {
        if (!matches(url)) return null
        // 遵循「图片经加速线路加载」开关与总加速开关；关闭时交回 WebView 直连，行为与旧版一致。
        val enabled = runCatching { SettingsStore.avatarAccel && SettingsStore.mirrorsEnabled }.getOrDefault(false)
        if (!enabled) return null
        val data = load(url) ?: return null
        val encoding = if (data.mime == "image/svg+xml") "UTF-8" else null
        return try {
            WebResourceResponse(
                data.mime,
                encoding,
                200,
                "OK",
                mapOf("Cache-Control" to "max-age=86400", "Access-Control-Allow-Origin" to "*"),
                ByteArrayInputStream(data.bytes)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun load(url: String): ImageData? {
        val key = url.trim()
        if (key.isEmpty()) return null
        memory.get(key)?.let { return it }
        val now = System.currentTimeMillis()
        val lastFail = failedAt[key]
        if (lastFail != null && now - lastFail < FAIL_TTL) return null
        readDisk(key)?.let {
            memory.put(key, it)
            failedAt.remove(key)
            return it
        }
        val acquired = try {
            gate.tryAcquire(1500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }
        if (!acquired) return null
        try {
            memory.get(key)?.let { return it }
            val targets = ArrayList<String>()
            targets.add(key)
            runCatching { NetworkConfig.imageMirrors(key) }.getOrDefault(emptyList())
                .take(MAX_MIRRORS)
                .forEach { mirror ->
                    val built = runCatching { DownloadStore.buildAccelUrl(key, mirror) }.getOrNull()
                    if (!built.isNullOrBlank() && built !in targets) targets.add(built)
                }
            val data = race(targets)
            if (data != null) {
                memory.put(key, data)
                failedAt.remove(key)
                writeDisk(key, data)
                return data
            }
            failedAt[key] = System.currentTimeMillis()
            return null
        } finally {
            gate.release()
        }
    }

    private fun race(targets: List<String>): ImageData? {
        val queue = LinkedBlockingQueue<Any>()
        val failure = Any()
        val calls = ArrayList<Call>()
        for (target in targets) {
            val request = try {
                Request.Builder()
                    .url(target)
                    .header("User-Agent", UA)
                    .header("Accept", "image/*")
                    .build()
            } catch (_: Exception) {
                continue
            }
            val call = client.newCall(request)
            calls.add(call)
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    queue.offer(failure)
                }

                override fun onResponse(call: Call, response: Response) {
                    var data: ImageData? = null
                    try {
                        if (!call.isCanceled() && response.isSuccessful) {
                            val body = response.body
                            val length = body?.contentLength() ?: -1L
                            if (length in 0..MAX_BYTES.toLong()) {
                                val bytes = body?.byteStream()?.use { readLimited(it, MAX_BYTES) }
                                if (bytes != null) {
                                    val mime = detectMime(bytes)
                                    if (mime != null) data = ImageData(bytes, mime)
                                }
                            }
                        }
                    } catch (_: Exception) {
                        data = null
                    } finally {
                        runCatching { response.close() }
                    }
                    queue.offer(data ?: failure)
                }
            })
        }
        if (calls.isEmpty()) return null
        var remaining = calls.size
        val deadline = System.currentTimeMillis() + WAIT_TIMEOUT_MS
        return try {
            var result: ImageData? = null
            while (remaining > 0) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                val item = queue.poll(left, TimeUnit.MILLISECONDS) ?: break
                remaining--
                if (item is ImageData) {
                    result = item
                    break
                }
            }
            result
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } finally {
            calls.forEach { runCatching { it.cancel() } }
        }
    }

    private fun readLimited(ins: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = ins.read(buf)
            if (n <= 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return if (total > 0) out.toByteArray() else null
    }

    private fun detectMime(b: ByteArray): String? {
        if (b.size < 4) return null
        if (b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte()) {
            return "image/png"
        }
        if (b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        if (b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() && b[3] == '8'.code.toByte()) {
            return "image/gif"
        }
        if (b.size >= 12 &&
            b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte() &&
            b[8] == 'W'.code.toByte() && b[9] == 'E'.code.toByte() && b[10] == 'B'.code.toByte() && b[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        if (b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte()) {
            return "image/bmp"
        }
        // SVG：只接受以 XML 声明 / 注释 / <svg 开头且包含 <svg 的文本；<img> 中的 SVG 不执行脚本。
        val head = String(b, 0, minOf(b.size, 1024), Charsets.UTF_8).trimStart()
        if ((head.startsWith("<svg", ignoreCase = true) ||
                head.startsWith("<?xml", ignoreCase = true) ||
                head.startsWith("<!--")) &&
            head.contains("<svg", ignoreCase = true)
        ) {
            return "image/svg+xml"
        }
        return null
    }

    private fun hash(key: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun diskFile(key: String): File? = diskDir?.let { File(it, hash(key) + ".img") }

    private fun readDisk(key: String): ImageData? {
        val f = diskFile(key) ?: return null
        if (!f.isFile || f.length() <= 0 || f.length() > MAX_BYTES) return null
        return runCatching {
            val bytes = f.readBytes()
            val mime = detectMime(bytes)
            if (mime == null) {
                null
            } else {
                f.setLastModified(System.currentTimeMillis())
                ImageData(bytes, mime)
            }
        }.getOrNull()
    }

    private fun writeDisk(key: String, data: ImageData) {
        val dir = diskDir ?: return
        runCatching {
            val f = File(dir, hash(key) + ".img")
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeBytes(data.bytes)
            if (!tmp.renameTo(f)) {
                f.delete()
                if (!tmp.renameTo(f)) {
                    tmp.delete()
                    return
                }
            }
            f.setLastModified(System.currentTimeMillis())
            cleanup(dir)
        }
    }

    private fun cleanup(dir: File) {
        val all = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        all.filter { it.name.endsWith(".tmp") && now - it.lastModified() > 60_000L }
            .forEach { runCatching { it.delete() } }
        val images = all.filter { it.name.endsWith(".img") }.sortedBy { it.lastModified() }
        var total = images.sumOf { it.length() }
        var count = images.size
        for (f in images) {
            if (count <= MAX_DISK_FILES && total <= MAX_DISK_BYTES) break
            total -= f.length()
            count--
            runCatching { f.delete() }
        }
    }
}
