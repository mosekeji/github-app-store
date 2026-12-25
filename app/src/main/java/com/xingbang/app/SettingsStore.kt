package com.xingbang.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object SettingsStore {
    private const val PREFS = "xingbang_settings"
    private const val KEY_API_BASE = "api_base"
    private const val KEY_TOKEN = "github_token"
    private const val KEY_ACCEL = "download_accel"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val KEY_MIRRORS_ENABLED = "mirrors_enabled"

    private lateinit var prefs: SharedPreferences
    private var initialized = false

    var apiBase by mutableStateOf("https://api.github.com")
        private set
    var githubToken by mutableStateOf("")
        private set
    var downloadAccel by mutableStateOf("")
        private set
    var wifiOnly by mutableStateOf(false)
        private set
    var mirrorsEnabled by mutableStateOf(true)
        private set

    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        apiBase = prefs.getString(KEY_API_BASE, null)?.takeIf { it.isNotBlank() } ?: "https://api.github.com"
        githubToken = prefs.getString(KEY_TOKEN, "") ?: ""
        downloadAccel = prefs.getString(KEY_ACCEL, "") ?: ""
        wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false)
        mirrorsEnabled = prefs.getBoolean(KEY_MIRRORS_ENABLED, true)
        initialized = true
    }

    fun updateApiBase(value: String) {
        apiBase = value
        prefs.edit().putString(KEY_API_BASE, value).apply()
    }

    fun updateGithubToken(value: String) {
        githubToken = value
        prefs.edit().putString(KEY_TOKEN, value).apply()
    }

    fun updateDownloadAccel(value: String) {
        downloadAccel = value
        prefs.edit().putString(KEY_ACCEL, value).apply()
    }

    fun updateWifiOnly(value: Boolean) {
        wifiOnly = value
        prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()
    }

    /** 是否使用自动更新的公共加速线路（自定义地址优先级更高，直连永远保底）。 */
    fun updateMirrorsEnabled(value: Boolean) {
        mirrorsEnabled = value
        prefs.edit().putBoolean(KEY_MIRRORS_ENABLED, value).apply()
    }

    val normalizedApiBase: String
        get() = apiBase.trim().trimEnd('/').ifBlank { "https://api.github.com" }
}
