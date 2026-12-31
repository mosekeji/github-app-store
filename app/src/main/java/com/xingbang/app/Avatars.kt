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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 项目 / 用户头像加载：
 * - 列表卡片优先显示 GitHub 头像（owner.avatar_url），失败或没有头像时回退到项目/用户首字母（支持汉字）；
 * - 内存 LruCache + 磁盘缓存 + 失败短时缓存，避免滚动列表时重复请求或卡在加载中；
 * - 同一 URL 的并发请求合并为一次（inflight 去重）；
 * - 头像请求走系统网络，不携带 Token。
 */
internal object AvatarLoader {
    private const val TARGET_PX = 160
    private const val FAIL_TTL = 3 * 60 * 1000L
    private const val MAX_DISK_FILES = 400

    private val cache = LruCache<String, Bitmap>(96)
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inflight = ConcurrentHashMap<String, CompletableDeferred<Bitmap?>>()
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
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun key(url: String): String = url.trim()

    fun peek(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        return cache.get(key(url))
    }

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
            val bmp = withContext(Dispatchers.IO) {
                try {
                    val target = buildUrl(url)
                    val req = Request.Builder()
                        .url(target)
                        .header("User-Agent", "Xingbang/${BuildConfig.VERSION_NAME} (Android)")
                        .header("Accept", "image/*")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            failedAt[k] = System.currentTimeMillis()
                            return@use null
                        }
                        val bytes = resp.body?.bytes()
                        if (bytes == null || bytes.isEmpty()) {
                            failedAt[k] = System.currentTimeMillis()
                            return@use null
                        }
                        val bmp = decode(bytes, TARGET_PX)
                        if (bmp != null) {
                            cache.put(k, bmp)
                            failedAt.remove(k)
                            writeDisk(k, bmp)
                        } else {
                            failedAt[k] = System.currentTimeMillis()
                        }
                        bmp
                    }
                } catch (_: Exception) {
                    failedAt[k] = System.currentTimeMillis()
                    null
                }
            }
            mine.complete(bmp)
            return bmp
        } catch (t: Throwable) {
            mine.complete(null)
            throw t
        } finally {
            inflight.remove(k, mine)
        }
    }

    /** GitHub 头像支持 s 参数缩放，直接要小图，省流量也省内存。 */
    private fun buildUrl(raw: String): String {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return raw.trim()
        return if (parsed.host.endsWith("githubusercontent.com")) {
            parsed.newBuilder().setQueryParameter("s", TARGET_PX.toString()).build().toString()
        } else {
            raw.trim()
        }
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
