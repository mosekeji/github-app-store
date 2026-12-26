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
