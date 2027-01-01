package com.xingbang.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 本机敏感配置（GitHub Token、翻译 API Key）的加密存储：
 * - 密钥由 Android Keystore 生成并保管（AES-256-GCM，软件实现时私钥也不明文落盘），不随备份导出；
 * - 落盘格式 `enc:v1:<base64(iv)>:<base64(ciphertext+tag)>`；
 * - 旧版本留下的明文（不带前缀）在读取时由调用方识别并迁移；
 * - Keystore 不可用或加解密异常时降级：加密失败原样存明文、解密失败返回 null，
 *   保证任何设备上登录态都可用，不会因为加密把用户锁在门外。
 */
internal object SecureStore {
    private const val PREFIX = "enc:v1:"
    private const val KEY_ALIAS = "xingbang_prefs_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128

    private fun secretKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: createKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun createKey(): SecretKey? {
        return try {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generator.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

    /** 加密为可落盘的字符串；空串或已加密的值原样返回；失败时降级返回明文。 */
    @Synchronized
    fun encrypt(plain: String): String {
        if (plain.isEmpty() || isEncrypted(plain)) return plain
        return try {
            val key = secretKey() ?: return plain
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(ct, Base64.NO_WRAP)
        } catch (_: Throwable) {
            plain
        }
    }

    /** 解密存储值：明文原样返回；密文解密失败返回 null（避免把乱码当 Token 去请求）。 */
    @Synchronized
    fun decrypt(stored: String): String? {
        if (stored.isEmpty()) return ""
        if (!isEncrypted(stored)) return stored
        return try {
            val body = stored.removePrefix(PREFIX)
            val sep = body.indexOf(':')
            if (sep <= 0) return null
            val iv = Base64.decode(body.substring(0, sep), Base64.NO_WRAP)
            val ct = Base64.decode(body.substring(sep + 1), Base64.NO_WRAP)
            val key = secretKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }
}
