package dev.jishu.agent.core

import java.io.File

/**
 * GitHub 凭据存储。
 *
 * token 写到 App 私有目录下的独立文件并设成 600（仅属主可读写），
 * 刻意不进 SharedPreferences、不进日志、不进会话历史、不进导出文件，
 * 把「泄露面」压到最小。整个 GitHub 远程能力默认关闭，用户显式开启并填 token 才会启用。
 */
class GitHubStore(filesDir: File) {

    private val tokenFile: File = File(filesDir, "github.token")

    /** 读取 token；未配置返回空串。任何异常都按「没有」处理，绝不把内容抛出去。 */
    fun token(): String {
        if (!tokenFile.exists()) return ""
        return try {
            tokenFile.readText().trim()
        } catch (e: Exception) {
            ""
        }
    }

    fun hasToken(): Boolean = token().isNotBlank()

    /**
     * 保存 token 并设 600 权限；传入空串等于清除。
     * 用 Runtime chmod 而不是 File.setReadable，确保在 Android 上稳定拿到 600。
     */
    fun setToken(value: String) {
        try {
            val v = value.trim()
            if (v.isEmpty()) {
                tokenFile.delete()
                return
            }
            tokenFile.writeText(v)
            Runtime.getRuntime().exec(arrayOf("chmod", "600", tokenFile.absolutePath)).waitFor()
        } catch (e: Exception) {
            // 写失败就保持原状，不向外抛内容
        }
    }
}
