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
    private const val KEY_TRANSLATE_ENABLED = "translate_enabled"
    private const val KEY_TRANSLATE_LIST = "translate_list_desc"
    private const val KEY_TRANSLATE_ENGINE = "translate_engine"
    private const val KEY_TRANSLATE_BASE = "translate_api_base"
    private const val KEY_TRANSLATE_KEY = "translate_api_key"
    private const val KEY_TRANSLATE_MODEL = "translate_model"
    private const val KEY_TOKEN_VIA_MIRROR = "token_via_mirror"
    private const val KEY_UPDATE_SOURCE = "update_source"
    private const val KEY_PINNED_MIRROR = "pinned_mirror"
    private const val KEY_SKIPPED_UPDATE = "skipped_update_tag"
    private const val KEY_AVATAR_ACCEL = "avatar_accel"
    private const val KEY_GITHUB_CLIENT_ID = "github_client_id"
    private const val KEY_LOGIN_METHOD = "login_method"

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

    /** 项目汉化：自动检测语言，非中文自动翻译为中文。 */
    var translateEnabled by mutableStateOf(true)
        private set
    /** 列表卡片里的英文项目描述也翻译。 */
    var translateListDesc by mutableStateOf(true)
        private set
    /** auto / google / custom */
    var translateEngine by mutableStateOf("auto")
        private set
    var translateApiBase by mutableStateOf("https://api.siliconflow.cn/v1")
        private set
    var translateApiKey by mutableStateOf("")
        private set
    var translateModel by mutableStateOf("Qwen/Qwen2.5-7B-Instruct")
        private set
    /** 直连失败时是否允许带 Token 的请求经公共加速线路转发（默认开启，可在设置中关闭）。 */
    var tokenViaMirror by mutableStateOf(false)
        private set
    /** 更新检查来源：gitee（默认，码云）或 github。 */
    var updateSource by mutableStateOf("gitee")
        private set
    /** 手动固定的下载镜像（空前缀表示自动选最快）。 */
    var pinnedMirror by mutableStateOf("")
        private set
    /** 用户点了「稍后」的新版本号，自动检查时不再弹同一版本。 */
    var skippedUpdateTag by mutableStateOf("")
        private set

    /** 头像经支持的加速镜像并行加载（直连与镜像竞速，均不携带 Token）。 */
    var avatarAccel by mutableStateOf(true)
        private set

    /** GitHub 账号登录（设备码流程）使用的 OAuth App Client ID；非密钥，用户可在「我的」里填写。 */
    var githubClientId by mutableStateOf("")
        private set

    /** 当前登录方式：oauth（GitHub 账号授权）/ token（手动填写 PAT）。仅用于界面展示。 */
    var loginMethod by mutableStateOf("token")
        private set

    fun init(context: Context) {
        if (initialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        apiBase = prefs.getString(KEY_API_BASE, null)?.takeIf { it.isNotBlank() } ?: "https://api.github.com"
        githubToken = readSecret(KEY_TOKEN)
        downloadAccel = prefs.getString(KEY_ACCEL, "") ?: ""
        wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false)
        mirrorsEnabled = prefs.getBoolean(KEY_MIRRORS_ENABLED, true)
        translateEnabled = prefs.getBoolean(KEY_TRANSLATE_ENABLED, true)
        translateListDesc = prefs.getBoolean(KEY_TRANSLATE_LIST, true)
        translateEngine = prefs.getString(KEY_TRANSLATE_ENGINE, "auto") ?: "auto"
        translateApiBase = prefs.getString(KEY_TRANSLATE_BASE, null)?.takeIf { it.isNotBlank() }
            ?: "https://api.siliconflow.cn/v1"
        translateApiKey = readSecret(KEY_TRANSLATE_KEY)
        translateModel = prefs.getString(KEY_TRANSLATE_MODEL, null)?.takeIf { it.isNotBlank() }
            ?: "Qwen/Qwen2.5-7B-Instruct"
        tokenViaMirror = prefs.getBoolean(KEY_TOKEN_VIA_MIRROR, false)
        updateSource = prefs.getString(KEY_UPDATE_SOURCE, "gitee")?.takeIf { it == "github" || it == "gitee" } ?: "gitee"
        pinnedMirror = prefs.getString(KEY_PINNED_MIRROR, "") ?: ""
        skippedUpdateTag = prefs.getString(KEY_SKIPPED_UPDATE, "") ?: ""
        avatarAccel = prefs.getBoolean(KEY_AVATAR_ACCEL, true)
        githubClientId = prefs.getString(KEY_GITHUB_CLIENT_ID, "") ?: ""
        loginMethod = prefs.getString(KEY_LOGIN_METHOD, null)
            ?.takeIf { it == "oauth" || it == "token" } ?: "token"
        initialized = true
    }

    fun updateTranslateEnabled(value: Boolean) {
        translateEnabled = value
        prefs.edit().putBoolean(KEY_TRANSLATE_ENABLED, value).apply()
    }

    fun updateTranslateListDesc(value: Boolean) {
        translateListDesc = value
        prefs.edit().putBoolean(KEY_TRANSLATE_LIST, value).apply()
    }

    fun updateTranslateEngine(value: String) {
        translateEngine = value
        prefs.edit().putString(KEY_TRANSLATE_ENGINE, value).apply()
    }

    fun updateTranslateApiBase(value: String) {
        translateApiBase = value
        prefs.edit().putString(KEY_TRANSLATE_BASE, value).apply()
    }

    fun updateTranslateApiKey(value: String) {
        translateApiKey = value
        prefs.edit().putString(KEY_TRANSLATE_KEY, SecureStore.encrypt(value)).apply()
    }

    fun updateTranslateModel(value: String) {
        translateModel = value
        prefs.edit().putString(KEY_TRANSLATE_MODEL, value).apply()
    }

    fun updateTokenViaMirror(value: Boolean) {
        tokenViaMirror = value
        prefs.edit().putBoolean(KEY_TOKEN_VIA_MIRROR, value).apply()
    }

    fun updateUpdateSource(value: String) {
        updateSource = if (value == "github") "github" else "gitee"
        prefs.edit().putString(KEY_UPDATE_SOURCE, updateSource).apply()
    }

    fun updateApiBase(value: String) {
        apiBase = value
        prefs.edit().putString(KEY_API_BASE, value).apply()
    }

    fun updateGithubToken(value: String) {
        githubToken = value
        prefs.edit().putString(KEY_TOKEN, SecureStore.encrypt(value)).apply()
    }

    fun updateGithubClientId(value: String) {
        githubClientId = value.trim()
        prefs.edit().putString(KEY_GITHUB_CLIENT_ID, githubClientId).apply()
    }

    fun updateLoginMethod(value: String) {
        loginMethod = if (value == "oauth") "oauth" else "token"
        prefs.edit().putString(KEY_LOGIN_METHOD, loginMethod).apply()
    }

    /**
     * 读取敏感配置：密文自动解密；旧版本遗留的明文在首次读取时加密回写（迁移）。
     * 解密失败（例如密钥库被重置）返回空串，让用户重新填写，避免拿乱码去请求。
     */
    private fun readSecret(key: String): String {
        val raw = prefs.getString(key, "") ?: ""
        if (raw.isEmpty()) return ""
        if (SecureStore.isEncrypted(raw)) return SecureStore.decrypt(raw).orEmpty()
        val enc = SecureStore.encrypt(raw)
        if (enc != raw) prefs.edit().putString(key, enc).apply()
        return raw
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

    fun updateSkippedUpdateTag(value: String) {
        skippedUpdateTag = value.trim()
        prefs.edit().putString(KEY_SKIPPED_UPDATE, skippedUpdateTag).apply()
    }

    /** 固定某个下载镜像；传空字符串恢复自动选择。 */
    fun updatePinnedMirror(value: String) {
        pinnedMirror = value.trim()
        prefs.edit().putString(KEY_PINNED_MIRROR, pinnedMirror).apply()
    }

    fun updateAvatarAccel(value: Boolean) {
        avatarAccel = value
        prefs.edit().putBoolean(KEY_AVATAR_ACCEL, value).apply()
    }

    val normalizedApiBase: String
        get() = apiBase.trim().trimEnd('/').ifBlank { "https://api.github.com" }
}
