package dev.jishu.agent.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 敏感值（API Key 等）落盘加密。
 *
 * 背景：旧版把 sk-xxx 明文写进 SharedPreferences（jishu.xml），
 * root 备份、第三方备份工具、adb backup 都能原样读到。
 *
 * 方案：用 Android Keystore 里的 AES-256/GCM 密钥加解密，密文再存回 SP。
 * 密钥本身由系统 TEE/StrongBox 保管，App 拿不到原始字节，导出 SP 文件也解不开。
 *
 * 兼容：
 * - 已有明文值（`sk-xxx`）不加密也能读（见 [open] 的前缀判断），下次写入时自动变成密文；
 * - Keystore 不可用（极少数机型/自动化测试环境）时退回明文，保证功能不因加密而挂掉。
 *
 * 密文格式：`enc:v1:` + Base64(IV[12] + 密文+tag)。
 */
object SecretStore {

    private const val PREFIX = "enc:v1:"
    private const val KEY_ALIAS = "jishu_secret_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    /**
     * 密文 → 明文缓存。
     * 设置页、请求头构造、余额查询会反复读同一个 apiKey，而 Keystore 解密是跨进程调用，
     * 每读一次都解一次会明显拖慢列表滚动，所以解出来的值缓存在内存里。
     */
    private val cache = ConcurrentHashMap<String, String>()

    private val keyStore: KeyStore? by lazy {
        runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) } }.getOrNull()
    }

    private fun secretKey(): SecretKey? = runCatching {
        val ks = keyStore ?: return null
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: generateKey(ks)
    }.getOrNull()

    private fun generateKey(ks: KeyStore): SecretKey? {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // 每次加密由系统生成随机 IV，避免复用到撞车
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    /** 是否已是密文。 */
    fun isSealed(v: String): Boolean = v.startsWith(PREFIX)

    /**
     * 加密。空串原样返回（不需要为一个空字段造密文）；
     * 已经是密文的直接返回，避免「加密两次」；加密失败退回明文，功能优先。
     */
    fun seal(plain: String): String {
        if (plain.isBlank() || isSealed(plain)) return plain
        return runCatching {
            val key = secretKey() ?: return plain
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val body = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val out = PREFIX + Base64.encodeToString(body, Base64.NO_WRAP)
            cache[out] = plain
            out
        }.getOrDefault(plain)
    }

    /**
     * 解密。
     * - 不是密文（旧版明文数据）→ 原样返回，实现无感迁移；
     * - 是密文但解不开（密钥被系统清掉、换了设备恢复备份）→ 返回空串，
     *   让上层表现为「未配置密钥」，引导用户重填，而不是抛异常中断整条链路。
     */
    fun open(stored: String): String {
        if (stored.isBlank() || !isSealed(stored)) return stored
        cache[stored]?.let { return it }
        return runCatching {
            val body = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            require(body.size > IV_LEN)
            val key = secretKey() ?: return ""
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_BITS, body, 0, IV_LEN),
            )
            val plain = String(cipher.doFinal(body, IV_LEN, body.size - IV_LEN), Charsets.UTF_8)
            cache[stored] = plain
            plain
        }.getOrDefault("")
    }
}
