package com.xingbang.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** 关注的强调色：与 Star 的橙色区分，也不与主题主色冲突。 */
val FollowBlue = Color(0xFF2563EB)

/**
 * 本地「关注」存储：纯本机书签，不依赖登录、不产生任何网络请求。
 * 关注时保存 Repo 快照（名称、描述、语言、Star、头像等），关注列表离线也能直接展示。
 */
object FollowStore {
    const val MAX_ITEMS = 200
    private const val PREFS = "xingbang_follows"
    private const val KEY_ITEMS = "items"

    private lateinit var prefs: SharedPreferences
    private var initialized = false

    /** 最新关注的排在最前；Compose 直接订阅该列表。 */
    val items = mutableStateListOf<Repo>()

    val count: Int get() = items.size

    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        items.clear()
        val raw = prefs.getString(KEY_ITEMS, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    if (items.size >= MAX_ITEMS) break
                    val obj = arr.optJSONObject(i) ?: continue
                    val repo = fromJson(obj) ?: continue
                    items.add(repo)
                }
            }
        }
        initialized = true
    }

    fun isFollowed(repo: Repo): Boolean = items.any { same(it, repo) }

    fun isFollowed(owner: String, name: String): Boolean =
        items.any { it.owner.equals(owner, ignoreCase = true) && it.name.equals(name, ignoreCase = true) }

    /**
     * 切换关注状态。
     * @return true 已关注；false 已取消关注；null 已达上限（未改动）
     */
    fun toggle(repo: Repo): Boolean? {
        val idx = items.indexOfFirst { same(it, repo) }
        if (idx >= 0) {
            items.removeAt(idx)
            persist()
            return false
        }
        if (items.size >= MAX_ITEMS) return null
        items.add(0, repo)
        persist()
        return true
    }

    fun remove(owner: String, name: String) {
        val idx = items.indexOfFirst {
            it.owner.equals(owner, ignoreCase = true) && it.name.equals(name, ignoreCase = true)
        }
        if (idx >= 0) {
            items.removeAt(idx)
            persist()
        }
    }

    /**
     * 导出全部关注为 JSON 文本：包含格式版本、导出时间与 Repo 快照数组，
     * 导入时无需联网即可还原完整列表。
     */
    fun exportJson(): String {
        val snapshot = items.toList()
        val arr = JSONArray()
        snapshot.forEach { arr.put(toJson(it)) }
        val root = JSONObject()
        root.put("app", "GitHub 星榜")
        root.put("format", "xingbang-follows")
        root.put("version", 1)
        root.put("exportedAt", java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).format(java.util.Date()))
        root.put("count", snapshot.size)
        root.put("items", arr)
        return root.toString(2)
    }

    /**
     * 合并导入关注：兼容 `{ "items": [...] }` 导出文件与裸数组，数组元素可以是 Repo 对象
     * 或简写的 "owner/name" 字符串。按 owner/name 去重（忽略大小写），已存在的跳过，
     * 导入项按原顺序放在现有列表最前面；超过 MAX_ITEMS 的部分不导入。
     */
    fun importJson(raw: String): ImportResult {
        val text = raw.trim().removePrefix("\uFEFF")
        if (text.isEmpty()) return ImportResult(parsed = false)
        val arr = try {
            if (text.startsWith("[")) {
                JSONArray(text)
            } else {
                JSONObject(text).optJSONArray("items") ?: return ImportResult(parsed = false)
            }
        } catch (_: Exception) {
            return ImportResult(parsed = false)
        }
        var duplicate = 0
        var invalid = 0
        var overLimit = 0
        val incoming = ArrayList<Repo>()
        for (i in 0 until arr.length()) {
            val repo = when (val value = arr.opt(i)) {
                is JSONObject -> fromJson(value)
                is String -> parseFullName(value)
                else -> null
            }
            if (repo == null) {
                invalid++
                continue
            }
            if (incoming.any { same(it, repo) }) {
                duplicate++
                continue
            }
            incoming.add(repo)
        }
        val merged = ArrayList(items)
        var added = 0
        var insertAt = 0
        for (repo in incoming) {
            if (merged.any { same(it, repo) }) {
                duplicate++
                continue
            }
            if (merged.size >= MAX_ITEMS) {
                overLimit++
                continue
            }
            merged.add(insertAt, repo)
            insertAt++
            added++
        }
        if (added > 0) {
            items.clear()
            items.addAll(merged)
            persist()
        }
        return ImportResult(parsed = true, added = added, duplicate = duplicate, invalid = invalid, overLimit = overLimit)
    }

    /** 解析 "owner/name" 或 GitHub 项目链接为最小 Repo 快照。 */
    private fun parseFullName(value: String): Repo? {
        val cleaned = value.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .trim('/')
            .substringBefore('?')
            .substringBefore('#')
        val parts = cleaned.split('/').filter { it.isNotBlank() }
        if (parts.size != 2) return null
        val owner = parts[0]
        val name = parts[1]
        if (!validSegment(owner) || !validSegment(name)) return null
        return Repo(
            id = 0L,
            owner = owner,
            name = name,
            fullName = "$owner/$name",
            description = null,
            language = null,
            stars = 0,
            forks = 0,
            license = null,
            defaultBranch = "main",
            htmlUrl = "https://github.com/$owner/$name",
            avatarUrl = null,
            pushedAt = null,
            createdAt = null
        )
    }

    private fun validSegment(s: String): Boolean = s.isNotBlank() && s.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }

    data class ImportResult(
        val parsed: Boolean,
        val added: Int = 0,
        val duplicate: Int = 0,
        val invalid: Int = 0,
        val overLimit: Int = 0
    )

    private fun same(a: Repo, b: Repo): Boolean =
        a.owner.equals(b.owner, ignoreCase = true) && a.name.equals(b.name, ignoreCase = true)

    private fun persist() {
        if (!initialized) return
        val arr = JSONArray()
        items.forEach { arr.put(toJson(it)) }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    private fun toJson(r: Repo): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("owner", r.owner)
        put("name", r.name)
        put("fullName", r.fullName)
        put("description", r.description ?: JSONObject.NULL)
        put("language", r.language ?: JSONObject.NULL)
        put("stars", r.stars)
        put("forks", r.forks)
        put("license", r.license ?: JSONObject.NULL)
        put("defaultBranch", r.defaultBranch)
        put("htmlUrl", r.htmlUrl)
        put("avatarUrl", r.avatarUrl ?: JSONObject.NULL)
        put("pushedAt", r.pushedAt ?: JSONObject.NULL)
        put("createdAt", r.createdAt ?: JSONObject.NULL)
        put("isPrivate", r.isPrivate)
        put("isFork", r.isFork)
        put("isArchived", r.isArchived)
        put("homepage", r.homepage ?: JSONObject.NULL)
        put("updatedAt", r.updatedAt ?: JSONObject.NULL)
    }

    private fun fromJson(o: JSONObject): Repo? {
        val owner = o.optString("owner", "").ifBlank { return null }
        val name = o.optString("name", "").ifBlank { return null }
        return Repo(
            id = o.optLong("id", 0L),
            owner = owner,
            name = name,
            fullName = o.optString("fullName", "").ifBlank { "$owner/$name" },
            description = o.optNullableString("description"),
            language = o.optNullableString("language"),
            stars = o.optInt("stars", 0),
            forks = o.optInt("forks", 0),
            license = o.optNullableString("license"),
            defaultBranch = o.optString("defaultBranch", "").ifBlank { "main" },
            htmlUrl = o.optString("htmlUrl", "").ifBlank { "https://github.com/$owner/$name" },
            avatarUrl = o.optNullableString("avatarUrl"),
            pushedAt = o.optNullableString("pushedAt"),
            createdAt = o.optNullableString("createdAt"),
            isPrivate = o.optBoolean("isPrivate", false),
            isFork = o.optBoolean("isFork", false),
            isArchived = o.optBoolean("isArchived", false),
            homepage = o.optNullableString("homepage"),
            updatedAt = o.optNullableString("updatedAt")
        )
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return opt(key)?.toString()?.takeIf { it.isNotBlank() }
    }
}
