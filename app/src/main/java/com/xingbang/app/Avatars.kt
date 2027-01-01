package com.xingbang.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * 项目 / 用户头像加载：
 * - 列表卡片优先显示 GitHub 头像（owner.avatar_url）；直连与支持图片场景的加速镜像并行竞速，
 *   谁先返回有效图片用谁，全部失败才回退到项目/用户首字母（支持汉字）；
 * - 内存 LruCache + 磁盘缓存 + 失败短时缓存，避免滚动列表时重复请求或卡在加载中；
 * - 同一 URL 的并发请求合并为一次（inflight 去重），网络请求上限 4 路并发；
 * - 某个镜像取图失败会单独冷却 10 分钟，不影响它继续作为下载镜像使用；
 * - 头像请求不携带 Token，单张上限 5MB。
 */
internal object AvatarLoader {
    private const val TARGET_PX = 160
    private const val FAIL_TTL = 3 * 60 * 1000L
    private const val MAX_DISK_FILES = 400
    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_MIRRORS = 2
    private const val MIRROR_FAIL_TTL = 10 * 60 * 1000L
    private const val OVERALL_TIMEOUT_MS = 12_000L

    private val cache = LruCache<String, Bitmap>(96)
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val mirrorFailedAt = ConcurrentHashMap<String, Long>()
    private val inflight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
    private val gate = Semaphore(4)
    @Volatile
    private var diskDir: File? = null

    fun init(context: Context) {
        if (diskDir != null) return
        diskDir = File(context.applicationContext.filesDir, "avatars").apply { runCatching { mkdirs() } }
    }

    private fun diskName(urlKey: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val hex = md.digest(urlKey.toByteArray()).joinToString("") { String.format("%02x", it) }
        return "$hex.png"
    }

    private fun readDisk(k: String): Bitmap? {
        val f = diskDir?.let { File(it, diskName(k)) } ?: return null
        if (!f.isFile || f.length() <= 0) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    private fun writeDisk(k: String, bmp: Bitmap) {
        val dir = diskDir ?: return
        runCatching {
            val f = File(dir, diskName(k))
            if (!f.exists()) {
                val tmp = File(dir, "${f.name}.tmp")
                tmp.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 90, out) }
                if (!tmp.renameTo(f)) tmp.delete()
                val files = dir.listFiles() ?: return
                if (files.size > MAX_DISK_FILES) {
                    files.sortedBy { it.lastModified() }.take(files.size - MAX_DISK_FILES).forEach { it.delete() }
                }
            }
            f.setLastModified(System.currentTimeMillis())
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun key(url: String): String = url.trim()

    fun peek(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        return cache.get(key(url))
    }

    private data class Candidate(val url: String, val mirror: String? = null)

    suspend fun load(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        val k = key(url)
        cache.get(k)?.let { return it }
        val last = failedAt[k]
        val now = System.currentTimeMillis()
        if (last != null && now - last < FAIL_TTL) return null
        // 磁盘命中直接回填内存，重开 App / 换页时不重复下载。
        withContext(Dispatchers.IO) { readDisk(k) }?.let {
            cache.put(k, it)
            return it
        }
        // 同一头像被多张卡片同时请求时只发一次网络请求。
        val mine = CompletableDeferred<Bitmap?>()
        val running = inflight.putIfAbsent(k, mine)
        if (running != null) return running.await()
        try {
            val bmp = fetchWithFallback(k, url.trim())
            mine.complete(bmp)
            return bmp
        } catch (t: Throwable) {
            mine.complete(null)
            throw t
        } finally {
            inflight.remove(k, mine)
        }
    }

    /** 直连优先，同时并发尝试至多两个支持图片场景的镜像；任一先返回有效图片即采用。 */
    private fun buildCandidates(raw: String): List<Candidate> {
        val direct = buildUrl(raw)
        val out = ArrayList<Candidate>()
        out.add(Candidate(direct))
        val accelEnabled = runCatching { SettingsStore.avatarAccel && SettingsStore.mirrorsEnabled }.getOrDefault(false)
        if (!accelEnabled || !TrafficClassifier.isMirrorableUrl(direct)) return out
        val now = System.currentTimeMillis()
        val mirrors = runCatching {
            NetworkConfig.imageMirrors(direct)
                .filter { (mirrorFailedAt[it] ?: 0L) <= now }
        }.getOrDefault(emptyList()).take(MAX_MIRRORS)
        mirrors.forEach { prefix ->
            val built = runCatching { DownloadStore.buildAccelUrl(direct, prefix) }.getOrNull()
            if (!built.isNullOrBlank() && built != direct) out.add(Candidate(built, prefix))
        }
        return out
    }

    private suspend fun fetchWithFallback(k: String, raw: String): Bitmap? {
        val candidates = buildCandidates(raw)
        val bmp = gate.withPermit {
            withTimeoutOrNull(OVERALL_TIMEOUT_MS) { race(candidates) }
        }
        if (bmp != null) {
            cache.put(k, bmp)
            failedAt.remove(k)
            withContext(Dispatchers.IO) { writeDisk(k, bmp) }
        } else {
            failedAt[k] = System.currentTimeMillis()
        }
        return bmp
    }

    private suspend fun race(candidates: List<Candidate>): Bitmap? = coroutineScope {
        val channel = Channel<Pair<Candidate, Bitmap?>>(Channel.UNLIMITED)
        val jobs = candidates.map { candidate ->
            launch {
                val result = try {
                    fetchOne(candidate.url)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                channel.send(candidate to result)
            }
        }
        var winner: Bitmap? = null
        try {
            for (i in candidates.indices) {
                val (candidate, result) = channel.receive()
                if (result != null) {
                    winner = result
                    break
                }
                // 只有真正请求失败（非被取消）的镜像才记冷却，避免一个镜像的问题影响下载用途。
                if (candidate.mirror != null) {
                    mirrorFailedAt[candidate.mirror] = System.currentTimeMillis() + MIRROR_FAIL_TTL
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
            channel.close()
        }
        winner
    }

    /** 异步发请求以支持竞速取消：任一候选先成功时其余 OkHttp Call 会被 cancel，不继续占带宽。 */
    private suspend fun fetchOne(target: String): Bitmap? = suspendCancellableCoroutine { cont ->
        val req = Request.Builder()
            .url(target)
            .header("User-Agent", "Xingbang/${BuildConfig.VERSION_NAME} (Android)")
            .header("Accept", "image/*")
            .build()
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val bmp = try {
                    response.use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body ?: return@use null
                        if (body.contentLength() > MAX_BYTES) return@use null
                        val bytes = readCapped(body.byteStream(), MAX_BYTES) ?: return@use null
                        if (bytes.size < 2) return@use null
                        // 只接受常见图片文件头，拒绝镜像返回的 HTML 拦截页 / 错误文本。
                        if (!looksLikeImage(bytes)) return@use null
                        decode(bytes, TARGET_PX)
                    }
                } catch (_: Exception) {
                    null
                }
                if (cont.isActive) cont.resume(bmp)
            }
        })
    }

    private fun looksLikeImage(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes.getOrNull(2)?.toInt()?.and(0xFF) ?: 0
        val b3 = bytes.getOrNull(3)?.toInt()?.and(0xFF) ?: 0
        return (b0 == 0xFF && b1 == 0xD8) || // JPEG
            (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) || // PNG
            (b0 == 0x47 && b1 == 0x49 && b2 == 0x46) || // GIF
            (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) || // WEBP(RIFF)
            (b0 == 0x42 && b1 == 0x4D) // BMP
    }

    private fun readCapped(input: InputStream, maxBytes: Int): ByteArray? {
        input.use { ins ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    /** GitHub 头像支持 s 参数缩放，直接要小图，省流量也省内存。 */
    private fun buildUrl(raw: String): String {
        val trimmed = raw.trim()
        if (!TrafficClassifier.isAvatarUrl(trimmed)) return trimmed
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        return parsed.newBuilder().setQueryParameter("s", TARGET_PX.toString()).build().toString()
    }

    private fun decode(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > targetPx * 2 || bounds.outHeight / sample > targetPx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

@Composable
private fun AvatarBadge(
    url: String?,
    fallback: String,
    seed: String,
    size: Dp
) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    var bitmap by remember(url, px) { mutableStateOf(AvatarLoader.peek(url)?.asImageBitmap()) }
    LaunchedEffect(url, px) {
        if (bitmap == null && !url.isNullOrBlank()) {
            val bmp = AvatarLoader.load(url)
            if (bmp != null) bitmap = bmp.asImageBitmap()
        }
    }
    val palette = listOf(
        Color(0xFF0B7A3B), Color(0xFF2563EB), Color(0xFF7C3AED), Color(0xFF0BA5EC),
        Color(0xFFD97706), Color(0xFFDB2777), Color(0xFF0F766E), Color(0xFF4F46E5)
    )
    val bg = remember(seed) { palette[Math.floorMod(seed.hashCode(), palette.size)] }
    val label = remember(fallback) { initialOf(fallback) }
    val image = bitmap
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = fallback,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = label,
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                fontSize = (size.value * 0.42f).sp
            )
        }
    }
}

/** 项目图标：优先项目 owner 的 GitHub 头像，失败时退回项目首字母或汉字。 */
@Composable
fun ProjectAvatar(repo: Repo, size: Dp = 40.dp) {
    AvatarBadge(
        url = repo.avatarUrl,
        fallback = repo.name.ifBlank { repo.owner },
        seed = repo.fullName.ifBlank { repo.owner },
        size = size
    )
}

@Composable
fun UserAvatar(avatarUrl: String?, login: String, size: Dp = 40.dp) {
    AvatarBadge(url = avatarUrl, fallback = login, seed = login, size = size)
}

fun initialOf(text: String?): String {
    val t = text?.trim().orEmpty()
    val c = t.firstOrNull { it.isLetterOrDigit() } ?: t.firstOrNull() ?: 'G'
    return if (c in 'a'..'z') c.uppercaseChar().toString() else c.toString()
}
