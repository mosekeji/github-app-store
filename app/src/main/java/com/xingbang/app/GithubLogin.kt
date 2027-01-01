package com.xingbang.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * GitHub 账号登录：OAuth 2.0 Device Authorization Grant（设备码流程）。
 *
 * 这是 GitHub 官方给「没有 client secret、无法安全保存密钥」的原生 / 桌面 / CLI 应用推荐的方式：
 * 1. App 用 Client ID 向 github.com/login/device/code 申请一对设备码；
 * 2. 用户到 github.com/login/device 输入 8 位 user_code 并授权；
 * 3. App 按 interval 轮询 github.com/login/oauth/access_token 拿到 access_token。
 *
 * 安全边界（与现有 Token 逻辑一致）：
 * - 这两个端点只直连 github.com 官方域名，不经过任何加速镜像、自定义 API 地址或反代；
 * - 请求不携带本机已保存的 Token，只有 client_id / device_code / grant_type；
 * - 拿到的 access_token 与手动填写的 PAT 一样，经 SettingsStore → SecureStore 加密落盘，
 *   之后所有接口调用继续走 GithubApi 的路由与 Token host 白名单。
 */
object GithubLogin {
    const val VERIFICATION_URI = "https://github.com/login/device"
    const val OAUTH_APP_SETTINGS = "https://github.com/settings/developers"

    /** 与「我的」页现有能力对齐：仓库读写、账号资料、删除仓库。 */
    const val SCOPES = "repo read:user delete_repo"

    private const val DEVICE_CODE_URL = "https://github.com/login/device/code"
    private const val TOKEN_URL = "https://github.com/login/oauth/access_token"
    private const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"

    class LoginException(message: String) : IOException(message)

    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val expiresInSeconds: Int,
        val intervalSeconds: Int
    )

    // 授权端点与 api.github.com 无关，单独建客户端：不复用应用内 DNS 优选与连接池。
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    /** 当前生效的 Client ID：优先用户在本机「我的 → 账号设置」填写，其次构建期注入的常量。 */
    fun clientId(): String =
        SettingsStore.githubClientId.trim().ifBlank { BuildConfig.GITHUB_CLIENT_ID.trim() }

    fun hasClientId(): Boolean = clientId().isNotBlank()

    private fun post(url: String, params: Map<String, String>): JSONObject {
        val form = FormBody.Builder().apply {
            params.forEach { (k, v) -> add(k, v) }
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Xingbang/${BuildConfig.VERSION_NAME}")
            .post(form)
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(body) }.getOrElse {
                throw LoginException("GitHub 授权服务返回异常内容（HTTP ${response.code}）")
            }
            if (response.code !in 200..299 && !json.has("error")) {
                throw LoginException("GitHub 授权服务不可用（HTTP ${response.code}），请检查网络后重试")
            }
            return json
        }
    }

    /** 第一步：申请设备码。失败时抛带具体原因的 LoginException，便于界面直接展示。 */
    fun requestDeviceCode(clientId: String): DeviceCode {
        if (clientId.isBlank()) throw LoginException("尚未配置 OAuth App 的 Client ID")
        val json = try {
            post(DEVICE_CODE_URL, mapOf("client_id" to clientId, "scope" to SCOPES))
        } catch (e: IOException) {
            if (e is LoginException) throw e
            throw LoginException("无法连接 github.com 授权服务：${e.message ?: "网络失败"}")
        }
        val err = json.optString("error")
        if (err.isNotBlank()) {
            val desc = json.optString("error_description").ifBlank { err }
            throw LoginException("申请授权码失败：$desc")
        }
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        if (deviceCode.isBlank() || userCode.isBlank()) {
            throw LoginException("GitHub 未返回有效的授权码，请稍后重试")
        }
        return DeviceCode(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = json.optString("verification_uri").ifBlank { VERIFICATION_URI },
            expiresInSeconds = json.optInt("expires_in", 900).coerceIn(60, 1800),
            intervalSeconds = json.optInt("interval", 5).coerceIn(3, 30)
        )
    }

    /**
     * 第二步：轮询换取 access_token。协程取消即中止轮询（用户点「取消」或离开页面）。
     * 网络抖动不立即失败，连续失败 3 次才报错；过期 / 拒绝授权给出明确提示。
     */
    suspend fun awaitAccessToken(
        code: DeviceCode,
        clientId: String,
        onStatus: suspend (String) -> Unit
    ): String {
        val deadline = System.currentTimeMillis() + code.expiresInSeconds * 1000L
        var interval = code.intervalSeconds
        var networkFails = 0
        while (System.currentTimeMillis() < deadline && coroutineContext.isActive) {
            delay(interval * 1000L)
            if (!coroutineContext.isActive) break
            onStatus("正在等待 GitHub 授权…")
            val json = try {
                post(
                    TOKEN_URL,
                    mapOf(
                        "client_id" to clientId,
                        "device_code" to code.deviceCode,
                        "grant_type" to GRANT_TYPE
                    )
                )
            } catch (e: IOException) {
                networkFails++
                onStatus("网络不稳，正在重试（$networkFails/3）…")
                if (networkFails >= 3) {
                    throw LoginException("授权服务连接失败：${e.message ?: "网络失败"}")
                }
                continue
            }
            networkFails = 0
            val token = json.optString("access_token")
            if (token.isNotBlank()) return token
            when (json.optString("error")) {
                "authorization_pending" -> {
                    // 继续等待用户在网页端完成授权
                }
                "slow_down" -> interval = (interval + 5).coerceAtMost(30)
                "expired_token" -> throw LoginException("授权码已过期，请重新发起登录")
                "access_denied" -> throw LoginException("你已在 GitHub 页面取消授权")
                "incorrect_client_credentials", "incorrect_device_code" ->
                    throw LoginException("Client ID 或授权码无效，请检查 OAuth App 是否已启用 Device Flow 并核对 Client ID")
                "unsupported_grant_type" ->
                    throw LoginException("该 OAuth App 未启用 Device Flow，请在 GitHub 的 OAuth App 设置中开启后重试")
                else -> {
                    val desc = json.optString("error_description").ifBlank { json.optString("error") }
                    throw LoginException(if (desc.isBlank()) "授权失败，请重试" else "授权失败：$desc")
                }
            }
        }
        if (!coroutineContext.isActive) throw kotlinx.coroutines.CancellationException("已取消")
        throw LoginException("等待授权超时，请重新发起登录")
    }
}
