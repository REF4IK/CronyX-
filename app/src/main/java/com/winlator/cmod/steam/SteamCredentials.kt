package com.winlator.cmod.steam

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Refresh tokens stay in private storage encrypted with an Android Keystore key. */
object SteamCredentials {
    private const val ALIAS = "ludashi-steam"
    private var memoryLogin: String? = null
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized fun save(context: Context, account: String, token: String, id: Long, persistentSession: Boolean = true) {
        require(token.isNotBlank() && SteamAuthTokens.resolveSteamId(id, token) == id) { "Invalid Steam account details" }
        val login = JSONObject().put("account", account).put("token", token).put("id", id)
            .put("persistent", persistentSession).toString()
        val file = File(context.noBackupFilesDir, "steam-login")
        val temp = File(context.noBackupFilesDir, "steam-login.tmp")
        if (!persistentSession) {
            check(!file.exists() || file.delete()) { "Could not remove the remembered Steam login" }
            check(!temp.exists() || temp.delete()) { "Could not remove the remembered Steam login" }
            memoryLogin = login
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        temp.writeBytes(cipher.iv + cipher.doFinal(login.toByteArray(Charsets.UTF_8)))
        check(temp.renameTo(file)) { "Could not save Steam login" }
        memoryLogin = login
    }
    @Synchronized fun load(context: Context): JSONObject? = runCatching {
        val text = memoryLogin ?: run {
            val bytes = File(context.noBackupFilesDir, "steam-login").readBytes()
            require(bytes.size > 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            }
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        }
        val login = JSONObject(text)
        val token = login.optString("token")
        require(token.isNotBlank())
        val id = SteamAuthTokens.resolveSteamId(login.optLong("id"), token) ?: return@runCatching null
        login.put("id", id)
    }.getOrNull()
    /** Temporary tokens survive reconnects and game handoff, but never a stopped app session. */
    @Synchronized fun endSession() { memoryLogin = null }
    @Synchronized fun clear(context: Context) {
        memoryLogin = null
        SteamSocial.reset()
        File(context.noBackupFilesDir, "steam-login").delete()
        File(context.noBackupFilesDir, "steam-login.tmp").delete()
    }
}

/** Claims come only from Steam's TLS auth response; decoding is not signature verification. */
internal object SteamAuthTokens {
    private fun payload(token: String): JSONObject? = runCatching {
        require(token.length in 1..32_768)
        val parts = token.split('.')
        require(parts.size == 3 && parts.all { it.isNotEmpty() })
        JSONObject(String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8))
    }.getOrNull()

    private fun validSteamId(id: Long) = id > 0 && (id ushr 56) in 1L..4L &&
        ((id ushr 52) and 15L) == 1L && ((id ushr 32) and 0xfffffL) in 1L..4L && (id and 0xffffffffL) != 0L

    private fun subject(token: String): Long? {
        val value = payload(token)?.optString("sub").orEmpty()
        if (value.isEmpty() || value.any { it !in '0'..'9' }) return null
        return value.toLongOrNull()?.takeIf(::validSteamId)
    }

    fun resolveSteamId(nativeId: Long, refreshToken: String, accessToken: String = ""): Long? =
        listOfNotNull(nativeId.takeIf(::validSteamId), subject(refreshToken), subject(accessToken))
            .distinct().singleOrNull()

    fun needsRenewal(token: String, nowMillis: Long): Boolean {
        val exp = (payload(token)?.opt("exp") as? Number)?.toLong() ?: return true
        return exp <= nowMillis / 1000 + 7L * 24 * 60 * 60
    }
}
