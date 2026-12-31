package com.xingbang.app

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * API 响应的磁盘 L2 缓存：保存响应正文与 ETag / Last-Modified，供下次冷启动时发条件请求
 * （命中 304 直接复用正文、不消耗主配额），网络失败时也可回退到未过期的旧快照。
 *
 * 存储格式：magic(4) + version(4) + savedAt(8) + etagLen(4) + lastModifiedLen(4) +
 * bodyLen(4) + etag + lastModified + body。单文件、按 key 的 SHA-256 命名，不存任何 Token。
 * 只缓存只读公开接口的 JSON/文本响应，不放下载文件；应用已设置 allowBackup=false。
 */
internal object ApiDiskCache {
    private const val MAGIC = 0x58424331 // "XBC1"
    private const val VERSION = 1
    private const val MAX_ENTRIES = 120
    private const val MAX_TOTAL_BYTES = 12L * 1024 * 1024
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    private const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    data class Entry(
        val body: String,
        val etag: String?,
        val lastModified: String?,
        val savedAt: Long
    ) {
        fun isExpired(now: Long = System.currentTimeMillis()): Boolean = now - savedAt > MAX_AGE_MS
    }

    @Volatile
    private var dir: File? = null

    fun init(context: Context) {
        if (dir != null) return
        dir = File(context.applicationContext.filesDir, "api_cache").apply { runCatching { mkdirs() } }
        synchronized(this) { dir?.let { cleanupLocked(it) } }
    }

    private fun nameFor(key: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun fileFor(key: String): File? {
        val d = dir ?: return null
        return File(d, nameFor(key) + ".bin")
    }

    /** 读取缓存；默认最大 7 天，超过视为过期。maxAgeMs <= 0 表示不限制年龄。 */
    @Synchronized
    fun read(key: String, maxAgeMs: Long = MAX_AGE_MS): Entry? {
        val f = fileFor(key) ?: return null
        if (!f.isFile || f.length() < 24 || f.length() > MAX_BODY_BYTES + 4096) return null
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(f))).use { ins ->
                val magic = ins.readInt()
                val version = ins.readInt()
                if (magic != MAGIC || version != VERSION) return@use null
                val savedAt = ins.readLong()
                val etagLen = ins.readInt()
                val lmLen = ins.readInt()
                val bodyLen = ins.readInt()
                if (etagLen !in 0..1024 || lmLen !in 0..1024 || bodyLen !in 0..MAX_BODY_BYTES) return@use null
                val etagBytes = ByteArray(etagLen).also { ins.readFully(it) }
                val lmBytes = ByteArray(lmLen).also { ins.readFully(it) }
                val bodyBytes = ByteArray(bodyLen).also { ins.readFully(it) }
                val now = System.currentTimeMillis()
                if (maxAgeMs > 0 && now - savedAt > maxAgeMs) return@use null
                val etag = String(etagBytes, Charsets.UTF_8).ifBlank { null }
                val lm = String(lmBytes, Charsets.UTF_8).ifBlank { null }
                Entry(String(bodyBytes, Charsets.UTF_8), etag, lm, savedAt)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun write(key: String, body: String, etag: String?, lastModified: String?) {
        val d = dir ?: return
        val bytes = body.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BODY_BYTES) return
        val f = File(d, nameFor(key) + ".bin")
        val tmp = File(d, f.name + ".tmp")
        try {
            val e = cleanHeader(etag).toByteArray(Charsets.UTF_8)
            val l = cleanHeader(lastModified).toByteArray(Charsets.UTF_8)
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeLong(System.currentTimeMillis())
                out.writeInt(e.size)
                out.writeInt(l.size)
                out.writeInt(bytes.size)
                out.write(e)
                out.write(l)
                out.write(bytes)
            }
            if (!tmp.renameTo(f)) {
                f.delete()
                if (!tmp.renameTo(f)) {
                    tmp.delete()
                    return
                }
            }
            cleanupLocked(d)
        } catch (_: Exception) {
            runCatching { tmp.delete() }
        }
    }

    /** 收到 304 时调用：只刷新时间戳（随机写偏移 8 的 savedAt），不重写正文。 */
    @Synchronized
    fun touch(key: String) {
        val f = fileFor(key) ?: return
        runCatching {
            RandomAccessFile(f, "rw").use { raf ->
                raf.seek(8L)
                raf.writeLong(System.currentTimeMillis())
            }
        }
    }

    @Synchronized
    fun remove(key: String) {
        fileFor(key)?.let { runCatching { it.delete() } }
    }

    @Synchronized
    fun clear() {
        dir?.listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun cleanHeader(v: String?): String =
        (v ?: "").replace('\n', ' ').replace('\r', ' ').trim().take(1024)

    private fun cleanupLocked(d: File) {
        val all = d.listFiles() ?: return
        val now = System.currentTimeMillis()
        all.filter { it.name.endsWith(".tmp") && now - it.lastModified() > 60_000L }
            .forEach { runCatching { it.delete() } }
        val bins = all.filter { it.name.endsWith(".bin") }
        bins.filter { now - it.lastModified() > MAX_AGE_MS }.forEach { runCatching { it.delete() } }
        val remain = bins.filter { it.exists() }.sortedBy { it.lastModified() }
        var total = remain.sumOf { it.length() }
        var count = remain.size
        for (f in remain) {
            if (count <= MAX_ENTRIES && total <= MAX_TOTAL_BYTES) break
            total -= f.length()
            count--
            runCatching { f.delete() }
        }
    }
}
