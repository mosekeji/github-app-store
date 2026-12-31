package com.xingbang.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 项目汉化：语言检测 + README 结构化翻译 + 描述短文本翻译。
 *
 * 设计要点：
 * 1. 只翻译自然语言（标题、段落、列表项、表格文本、链接文字），代码块 / 行内代码 / URL /
 *    图片 / HTML 标签用占位符保护，翻译后原样还原，不破坏 Markdown 结构；
 * 2. README 原文先渲染，翻译在后台异步进行，完成后整体替换，不阻塞首屏；
 * 3. 译文按原文哈希落盘缓存，二次打开零网络请求；同一段文本永远只翻一次；
 * 4. 引擎可降级：自定义 OpenAI 兼容接口（如 SiliconFlow）→ Google 免费接口 → MyMemory。
 */
object LangDetect {
    /** 粗略判断一段文本是否为中文（CJK 字符占比）。 */
    fun isChinese(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val sample = text.take(8000)
        var cjk = 0
        var latin = 0
        for (ch in sample) {
            when {
                ch.code in 0x4E00..0x9FFF -> cjk++
                ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
            }
        }
        val total = cjk + latin
        if (total < 12) return cjk > 0 && cjk * 2 >= total
        return cjk.toDouble() / total >= 0.16
    }

    /** 判断 Markdown 文档是否为中文：先剔除代码块、行内代码与链接，避免英文代码干扰判断。 */
    fun isChineseMarkdown(md: String): Boolean {
        return isChinese(MarkdownTranslator.stripNonProse(md))
    }
}

/** 译文本地缓存：内存 LRU + 磁盘文件，按原文哈希存取，不依赖具体引擎。 */
object TranslationCache {
    private const val MAX_MEM = 1200
    private const val MAX_FILES = 900

    private lateinit var dir: File
    private val mem = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_MEM
    }
    private var putCount = 0

    fun init(context: Context) {
        dir = File(context.filesDir, "translate_cache")
        if (!dir.exists()) dir.mkdirs()
    }

    private fun ready(): Boolean = ::dir.isInitialized && dir.exists()

    private fun key(text: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val bytes = md.digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** 仅查内存缓存（可在主线程调用），磁盘缓存在 IO 线程里由 Translator 查。 */
    @Synchronized
    fun peek(text: String): String? = mem[key(text)]

    @Synchronized
    fun get(text: String): String? {
        val k = key(text)
        mem[k]?.let { return it }
        if (!ready()) return null
        val f = File(dir, k)
        if (!f.isFile) return null
        return try {
            val v = f.readText(Charsets.UTF_8)
            if (v.isBlank()) null else {
                mem[k] = v
                v
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun put(text: String, translated: String) {
        val k = key(text)
        mem[k] = translated
        if (!ready()) return
        try {
            File(dir, k).writeText(translated, Charsets.UTF_8)
            if (++putCount % 50 == 0) trim()
        } catch (_: Exception) {
        }
    }

    private fun trim() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach {
            try {
                it.delete()
            } catch (_: Exception) {
            }
        }
    }

    @Synchronized
    fun count(): Int {
        if (!ready()) return 0
        return dir.listFiles()?.count { it.isFile } ?: 0
    }

    @Synchronized
    fun clear() {
        mem.clear()
        if (!ready()) return
        dir.listFiles()?.forEach {
            try {
                it.delete()
            } catch (_: Exception) {
            }
        }
    }
}

object Translator {
    @Volatile
    var lastEngine: String? = null
        private set

    const val E_GOOGLE = "google"
    const val E_MEMORY = "mymemory"
    const val E_CUSTOM = "custom"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val gate = Semaphore(4)

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0 Mobile Safari/537.36"

    fun init(context: Context) {
        TranslationCache.init(context)
    }

    private fun customReady(): Boolean =
        SettingsStore.translateApiKey.isNotBlank() && SettingsStore.translateApiBase.isNotBlank()

    private fun chain(): List<String> {
        val sel = SettingsStore.translateEngine
        val base = when (sel) {
            E_GOOGLE -> listOf(E_GOOGLE, E_MEMORY)
            E_CUSTOM -> listOf(E_CUSTOM, E_GOOGLE, E_MEMORY)
            else -> {
                val l = ArrayList<String>()
                if (customReady()) l.add(E_CUSTOM)
                l.add(E_GOOGLE)
                l.add(E_MEMORY)
                l
            }
        }
        // 只有「自动」模式才参考上次成功的引擎；用户明确指定引擎时始终按设定顺序优先，
        // 避免自定义引擎偶发失败一次后就被永久排在后面。
        val explicit = sel == E_GOOGLE || sel == E_CUSTOM
        val lg = lastEngine
        return if (!explicit && lg != null && lg in base) listOf(lg) + base.filter { it != lg } else base
    }

    /**
     * 批量翻译：逐条查缓存，缺失的合并成一次请求（调用方已按长度分好组）。
     * 返回与输入等长的列表，失败位置为 null。
     */
    suspend fun translateBatch(texts: List<String>): List<String?> = withContext(Dispatchers.IO) {
        val out = arrayOfNulls<String>(texts.size)
        val missing = ArrayList<Int>()
        for ((i, raw) in texts.withIndex()) {
            val t = raw.trim()
            if (t.isEmpty()) {
                out[i] = raw
                continue
            }
            val hit = TranslationCache.get(t)
            if (hit != null) out[i] = hit else missing.add(i)
        }
        if (missing.isEmpty()) return@withContext out.toList()
        val payload = missing.map { texts[it].trim() }
        val res = gate.withPermit { requestWithFallback(payload) }
        if (res != null) {
            for ((k, idx) in missing.withIndex()) {
                val tr = res.getOrNull(k)
                if (!tr.isNullOrBlank()) {
                    out[idx] = tr
                    TranslationCache.put(texts[idx].trim(), tr)
                }
            }
        }
        out.toList()
    }

    /** 列表卡片描述专用：同一时刻只跑一条，避免滚动列表时几十张卡同时发起翻译、抢占网络。 */
    private val listGate = Semaphore(1)

    suspend fun translateForList(text: String): String? = listGate.withPermit { translate(text) }

    /** 翻译单段短文本（项目描述等），失败返回 null。 */
    suspend fun translate(text: String): String? {
        val t = text.replace('\n', ' ').replace('\r', ' ').trim()
        if (t.isEmpty()) return t
        if (LangDetect.isChinese(t)) return t
        return translateBatch(listOf(t))[0]
    }

    private fun clean(s: String): String =
        s.replace("\u200b", "").replace("\u200c", "").replace("\ufeff", "").trim()

    private fun requestWithFallback(texts: List<String>): List<String>? {
        for (engine in chain()) {
            val out = try {
                when (engine) {
                    E_CUSTOM -> if (customReady()) openAi(texts) else null
                    E_GOOGLE -> google(texts)
                    else -> memory(texts)
                }
            } catch (_: Exception) {
                null
            }
            if (out != null && out.size == texts.size && out.none { it.isBlank() }) {
                lastEngine = engine
                return out
            }
        }
        return null
    }

    // ---------- Google 免费接口（gtx） ----------

    private fun google(texts: List<String>): List<String>? {
        val joined = texts.joinToString("\n")
        if (joined.length > 4800) return null
        val url = ("https://translate.googleapis.com/translate_a/single").toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", "auto")
            .addQueryParameter("tl", "zh-CN")
            .addQueryParameter("dt", "t")
            .addQueryParameter("q", joined)
            .build()
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("google ${resp.code}")
            val body = resp.body?.string() ?: throw IOException("empty body")
            val arr = JSONArray(body)
            val seg = arr.optJSONArray(0) ?: throw IOException("bad body")
            val sb = StringBuilder()
            for (i in 0 until seg.length()) {
                val s = seg.optJSONArray(i)
                if (s != null) sb.append(s.optString(0))
            }
            val text = clean(sb.toString())
            val lines = text.split("\n")
            if (lines.size == texts.size) return lines.map { clean(it) }
            if (texts.size > 1) {
                // 行数没对齐：逐条重试，保证不串行
                val out = ArrayList<String>()
                for (t in texts) {
                    val one = google(listOf(t)) ?: return null
                    out.add(one[0])
                }
                return out
            }
            return listOf(text)
        }
    }

    // ---------- MyMemory 免费兜底 ----------

    private fun memory(texts: List<String>): List<String>? {
        val out = ArrayList<String>()
        for (t in texts) {
            if (t.length > 450) return null
            val url = "https://api.mymemory.translated.net/get".toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("q", t)
                .addQueryParameter("langpair", "en|zh-CN")
                .build()
            val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val obj = JSONObject(body)
                val rd = obj.optJSONObject("responseData") ?: return null
                val tr = rd.optString("translatedText")
                if (tr.isBlank() || tr.startsWith("MYMEMORY WARNING")) return null
                out.add(clean(tr))
            }
        }
        return out
    }

    // ---------- 自定义 OpenAI 兼容接口（SiliconFlow 等） ----------

    private fun openAi(texts: List<String>): List<String>? {
        val base = SettingsStore.translateApiBase.trim().trimEnd('/')
            .ifBlank { "https://api.siliconflow.cn/v1" }
        val key = SettingsStore.translateApiKey.trim()
        val model = SettingsStore.translateModel.trim().ifBlank { "Qwen/Qwen2.5-7B-Instruct" }
        val sys = "你是技术文档翻译引擎。用户会给出若干行文本（每行一条，可能含 Markdown 标记与 ⟦数字⟧ 占位符）。" +
            "请把每一行翻译成简体中文，规则：" +
            "1) 输出行数必须与输入完全一致，一行对一行，不要合并或拆分，不要输出空行；" +
            "2) 原样保留 ⟦数字⟧ 占位符、Markdown 符号（# * _ - > [ ] ( ) | 反引号）、URL、代码、命令、文件名、产品名；" +
            "3) 不要输出任何解释、编号或代码块围栏，只输出译文。"
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", texts.joinToString("\n")))
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.2)
            .put("stream", false)
            .put("messages", messages)
            .toString()
        val req = Request.Builder().url("$base/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("api ${resp.code}")
            val body = resp.body?.string() ?: return null
            val obj = JSONObject(body)
            val content = obj.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?: return null
            var c = content.trim()
            if (c.startsWith("```")) {
                c = c.substringAfter("\n", "").substringBeforeLast("```").trim()
            }
            val lines = c.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size != texts.size) return null
            return lines.map { clean(it) }
        }
    }
}

/**
 * README Markdown 结构化翻译：
 * 逐行解析，代码块/注释/HTML/缩进代码原样保留；标题、列表、引用、表格、正文提取前缀后
 * 用占位符保护行内代码/图片/链接 URL/HTML 标签，再送翻译并还原。
 */
object MarkdownTranslator {
    data class Result(val markdown: String, val translatedChars: Int, val truncated: Boolean)

    /** 单次翻译的最大正文字符数，超出部分保持原文。 */
    private const val MAX_TRANSLATE_CHARS = 18000
    private const val BATCH_CHARS = 1300
    private const val BATCH_ITEMS = 28

    private val FENCE = Regex("^\\s{0,3}(`{3,}|~{3,})(.*)$")
    private val HR = Regex("^([-*_])(\\s*\\1){2,}\\s*$")
    private val TABLE_SEP = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?$")
    private val BLOCKQUOTE = Regex("^(\\s{0,3}>\\s?){1,}")
    private val HEADING = Regex("^#{1,6}\\s+")
    private val LIST_ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])(\\s+)")
    private val TASK_BOX = Regex("^\\[[ xX]\\]\\s+")
    private val TOKEN = Regex("[⟦【]\\s*(\\d+)\\s*[⟧】]")
    private val LETTERS = Regex("[A-Za-z]{2,}")

    private data class LinkSub(val labelMasked: String, val url: String)

    private sealed class Part {
        data class Fixed(val text: String) : Part()
        data class Trans(
            val raw: String,
            val prefix: String,
            val masked: String,
            val repl: MutableList<Any>
        ) : Part()
    }

    private fun token(i: Int) = "⟦$i⟧"

    /** 移除代码块、行内代码、图片和链接地址，只留下自然语言文本，用于语言检测。 */
    fun stripNonProse(md: String): String {
        val sb = StringBuilder()
        var fence: String? = null
        var inComment = false
        for (line in md.replace("\r\n", "\n").split("\n")) {
            if (fence != null) {
                val m = FENCE.find(line)
                if (m != null) {
                    val f = m.groupValues[1]
                    if (f[0] == fence[0] && f.length >= fence.length && m.groupValues[2].isBlank()) fence = null
                }
                continue
            }
            if (inComment) {
                if (line.contains("-->")) inComment = false
                continue
            }
            val t = line.trimStart()
            if (t.startsWith("<!--")) {
                if (!line.contains("-->")) inComment = true
                continue
            }
            val fm = FENCE.find(line)
            if (fm != null) {
                fence = fm.groupValues[1]
                continue
            }
            if (line.startsWith("    ") || line.startsWith("\t")) continue
            if (t.isEmpty() || t.startsWith("|")) continue
            sb.append(t).append('\n')
        }
        val s = sb.toString()
            .replace(Regex("`+[^`\\n]*`+"), " ")
            .replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), " ")
            .replace(Regex("\\[[^\\]]*\\]\\([^)]*\\)"), " ")
            .replace(Regex("https?://\\S+"), " ")
        return s
    }

    suspend fun translate(md: String, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Result? {
        if (md.isBlank()) return null
        val parts = parse(md)
        val mainItem = IntArray(parts.size) { -1 }
        val subItems = Array(parts.size) { ArrayList<Pair<Int, Int>>() }
        val items = ArrayList<String>()
        var includedChars = 0
        var truncated = false

        for ((pi, part) in parts.withIndex()) {
            if (part !is Part.Trans) continue
            if (includedChars + part.masked.length > MAX_TRANSLATE_CHARS) {
                truncated = true
                continue
            }
            includedChars += part.masked.length
            mainItem[pi] = items.size
            items.add(part.masked)
            for ((ri, e) in part.repl.withIndex()) {
                if (e is LinkSub) {
                    val hasLetters = e.labelMasked.replace(TOKEN, "").any { it.isLetter() }
                    if (hasLetters) {
                        subItems[pi].add(ri to items.size)
                        items.add(e.labelMasked)
                    }
                }
            }
        }
        if (items.isEmpty()) return null

        val results = arrayOfNulls<String>(items.size)
        val total = items.sumOf { it.length }.coerceAtLeast(1)
        // 先按字数/条数切批，再并行翻译（Translator 内部有并发闸门），长 README 不再逐个批次串行等待。
        val batches = ArrayList<List<Int>>()
        var cursor = 0
        while (cursor < items.size) {
            val idxs = ArrayList<Int>()
            var size = 0
            while (cursor < items.size) {
                val len = items[cursor].length
                if (idxs.isNotEmpty() && (size + len > BATCH_CHARS || idxs.size >= BATCH_ITEMS)) break
                idxs.add(cursor)
                size += len
                cursor++
            }
            batches.add(idxs)
        }
        val done = AtomicInteger(0)
        coroutineScope {
            for (idxs in batches) {
                launch {
                    val texts = idxs.map { items[it] }
                    val out = Translator.translateBatch(texts)
                    for ((k, idx) in idxs.withIndex()) results[idx] = out.getOrNull(k)
                    val d = done.addAndGet(idxs.sumOf { items[it].length })
                    onProgress(d.coerceAtMost(total), total)
                }
            }
        }

        val sb = StringBuilder()
        for ((pi, part) in parts.withIndex()) {
            when (part) {
                is Part.Fixed -> sb.append(part.text)
                is Part.Trans -> {
                    val mi = mainItem[pi]
                    val main = if (mi >= 0) results[mi] else null
                    if (main == null) {
                        sb.append(part.raw)
                    } else {
                        val labels = HashMap<Int, String>()
                        var ok = true
                        for ((ri, idx) in subItems[pi]) {
                            val r = results[idx]
                            if (r == null) {
                                ok = false
                                break
                            }
                            labels[ri] = r
                        }
                        val restored = if (ok) restore(main, part.repl, labels) else null
                        val pipesOk = part.raw.count { it == '|' } == restored?.count { it == '|' }
                        if (restored != null && pipesOk) {
                            sb.append(part.prefix).append(restored)
                        } else {
                            sb.append(part.raw)
                        }
                    }
                }
            }
            if (pi < parts.lastIndex) sb.append("\n")
        }
        return Result(sb.toString(), includedChars, truncated)
    }

    private fun parse(md: String): List<Part> {
        val parts = ArrayList<Part>()
        val lines = md.replace("\r\n", "\n").split("\n")
        var fence: String? = null
        var inComment = false

        for (line in lines) {
            if (fence != null) {
                parts.add(Part.Fixed(line))
                val m = FENCE.find(line)
                if (m != null) {
                    val f = m.groupValues[1]
                    if (f[0] == fence[0] && f.length >= fence.length && m.groupValues[2].isBlank()) fence = null
                }
                continue
            }
            val trimmed = line.trimStart()
            if (inComment) {
                parts.add(Part.Fixed(line))
                if (line.contains("-->")) inComment = false
                continue
            }
            if (trimmed.startsWith("<!--")) {
                parts.add(Part.Fixed(line))
                if (!line.contains("-->")) inComment = true
                continue
            }
            val fm = FENCE.find(line)
            if (fm != null) {
                fence = fm.groupValues[1]
                parts.add(Part.Fixed(line))
                continue
            }
            if (trimmed.isEmpty()) {
                parts.add(Part.Fixed(line))
                continue
            }
            if (line.startsWith("    ") || line.startsWith("\t")) {
                parts.add(Part.Fixed(line))
                continue
            }
            if (HR.matches(trimmed) || TABLE_SEP.matches(trimmed)) {
                parts.add(Part.Fixed(line))
                continue
            }
            if (trimmed.startsWith("<") || trimmed.startsWith("&")) {
                parts.add(Part.Fixed(line))
                continue
            }

            var prefix = ""
            var rest = line
            val bq = BLOCKQUOTE.find(rest)
            if (bq != null) {
                prefix += bq.value
                rest = rest.substring(bq.value.length)
            }
            val h = HEADING.find(rest)
            if (h != null) {
                prefix += h.value
                rest = rest.substring(h.value.length)
            } else {
                val li = LIST_ITEM.find(rest)
                if (li != null) {
                    prefix += li.value
                    rest = rest.substring(li.value.length)
                    val tb = TASK_BOX.find(rest)
                    if (tb != null) {
                        prefix += tb.value
                        rest = rest.substring(tb.value.length)
                    }
                }
            }
            if (rest.isBlank()) {
                parts.add(Part.Fixed(line))
                continue
            }
            val repl = ArrayList<Any>()
            val masked = mask(rest, repl).trim()
            val prose = masked.replace(TOKEN, "")
            if (!LETTERS.containsMatchIn(prose)) {
                parts.add(Part.Fixed(line))
                continue
            }
            parts.add(Part.Trans(raw = line, prefix = prefix, masked = masked, repl = repl))
        }
        return parts
    }

    /** 把行内需要原样保留的片段替换为 ⟦n⟧ 占位符。 */
    private fun mask(s: String, repl: MutableList<Any>): String {
        val out = StringBuilder()
        var i = 0
        val n = s.length
        while (i < n) {
            val c = s[i]
            if (c == '`') {
                var j = i
                while (j < n && s[j] == '`') j++
                val ticks = s.substring(i, j)
                val end = s.indexOf(ticks, j)
                if (end >= 0) {
                    val whole = s.substring(i, end + ticks.length)
                    out.append(token(repl.size))
                    repl.add(whole)
                    i = end + ticks.length
                    continue
                }
            }
            if (c == '!' && i + 1 < n && s[i + 1] == '[') {
                val close = matchingParen(s, i + 1)
                if (close > 0) {
                    val whole = s.substring(i, close + 1)
                    out.append(token(repl.size))
                    repl.add(whole)
                    i = close + 1
                    continue
                }
            }
            if (c == '[') {
                val close = matchingParen(s, i)
                if (close > 0) {
                    val whole = s.substring(i, close + 1)
                    val sep = s.indexOf("](", i)
                    if (sep in (i + 1) until close) {
                        val label = s.substring(i + 1, sep)
                        val url = s.substring(sep + 2, close)
                        if (shouldTranslateLabel(label) && url.isNotBlank()) {
                            val linkIndex = repl.size
                            repl.add(LinkSub("", url))
                            val labelMasked = mask(label, repl)
                            repl[linkIndex] = LinkSub(labelMasked, url)
                            out.append(token(linkIndex))
                        } else {
                            out.append(token(repl.size))
                            repl.add(whole)
                        }
                        i = close + 1
                        continue
                    }
                }
            }
            if (c == '<') {
                val end = s.indexOf('>', i + 1)
                if (end > i) {
                    val next = s.getOrNull(i + 1)
                    if (next != null && (next.isLetter() || next == '/' || next == '!')) {
                        val whole = s.substring(i, end + 1)
                        out.append(token(repl.size))
                        repl.add(whole)
                        i = end + 1
                        continue
                    }
                }
            }
            if ((c == 'h' || c == 'H') &&
                (s.startsWith("http://", i, true) || s.startsWith("https://", i, true))
            ) {
                var j = i
                while (j < n && !s[j].isWhitespace() && s[j] != ')' && s[j] != '>' && s[j] != ']') j++
                val url = s.substring(i, j)
                out.append(token(repl.size))
                repl.add(url)
                i = j
                continue
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun matchingParen(s: String, openBracket: Int): Int {
        if (openBracket >= s.length || s[openBracket] != '[') return -1
        var depth = 0
        var i = openBracket
        while (i < s.length) {
            when (s[i]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) break
                }
                '\n' -> return -1
            }
            i++
        }
        if (i >= s.length || s[i] != ']') return -1
        if (i + 1 >= s.length || s[i + 1] != '(') return -1
        var paren = 0
        var j = i + 1
        while (j < s.length) {
            when (s[j]) {
                '(' -> paren++
                ')' -> {
                    paren--
                    if (paren == 0) return j
                }
                '\n' -> return -1
            }
            j++
        }
        return -1
    }

    private fun shouldTranslateLabel(label: String): Boolean {
        val t = label.trim()
        if (t.isEmpty() || t.length > 80) return false
        if (t.startsWith("!") || t.startsWith("<")) return false
        if (t.contains("http://") || t.contains("https://")) return false
        if (Regex("^[\\s\\p{P}\\p{S}\\d]+$").matches(t)) return false
        if (LangDetect.isChinese(t)) return false
        return Regex("[A-Za-z]{2,}").containsMatchIn(t)
    }

    /** 把译文中的 ⟦n⟧ 还原为原始片段；占位符丢失或残留则返回 null（该行退回原文）。 */
    private fun restore(masked: String, repl: List<Any>, labels: Map<Int, String>): String? {
        val expected = TOKEN.findAll(masked).mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()
        val seen = HashSet<Int>()
        var bad = false
        val result = TOKEN.replace(masked) { m ->
            val idx = m.groupValues[1].toIntOrNull()
            if (idx == null || idx !in repl.indices) {
                bad = true
                return@replace m.value
            }
            seen.add(idx)
            when (val e = repl[idx]) {
                is String -> e
                is LinkSub -> {
                    val lab = labels[idx]
                    if (lab == null) {
                        bad = true
                        m.value
                    } else {
                        val resolvedLabel = TOKEN.replace(lab) { lm ->
                            val li = lm.groupValues[1].toIntOrNull()
                            val rep = if (li != null) repl.getOrNull(li) else null
                            if (rep is String) rep else lm.value
                        }
                        "[" + resolvedLabel + "](" + e.url + ")"
                    }
                }
                else -> {
                    bad = true
                    m.value
                }
            }
        }
        if (bad || seen != expected || result.contains('⟦')) return null
        return result
    }
}
