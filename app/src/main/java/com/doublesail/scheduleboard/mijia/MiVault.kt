package com.doublesail.scheduleboard.mijia

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

// Retry only local crypto operations. Never repeat a login, device or scene request.
internal suspend fun <T> retryMiStorage(block: () -> T): T {
    for (interval in listOf(250L, 850L)) {
        try { return block() }
        catch (e: CancellationException) { throw e }
        catch (_: java.security.GeneralSecurityException) { delay(interval) }
        catch (_: java.security.ProviderException) { delay(interval) }
    }
    return block()
}

internal suspend fun trySaveMiSession(block: () -> Unit): Boolean = try {
    retryMiStorage(block)
    true
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

/** Only the Mijia session is retained. No Xiaomi account password or account-wide pass token. */
internal class MiVault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "mijia.enc"))
    // After a new scan, never restore an earlier account if encrypting the replacement failed.
    private val pending = File(context.noBackupFilesDir, "mijia.pending")
    private val alias = "scheduleboard_mijia_v1"

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw java.security.InvalidKeyException("Missing local key")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    fun load(): Pair<MiSession, Long?>? {
        if (pending.exists()) throw MiFailure("上次扫码未能加密保存，请重新扫码")
        if (!file.baseFile.exists()) return null
        val data = file.readFully()
        require(data.size in 29..65536)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        val json = JSONObject(cipher.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8))
        return MiSession(json.getString("user"), json.getString("token"), json.getString("security"),
            json.getString("device")) to json.optLong("home", -1).takeIf { it >= 0 }
    }

    fun save(session: MiSession, home: Long?, newLogin: Boolean = false) {
        if (newLogin && file.baseFile.exists() && !pending.exists()) check(pending.createNewFile())
        val json = JSONObject().put("user", session.user).put("token", session.token)
            .put("device", session.device).put("security", session.security).put("home", home)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        if (pending.exists()) check(pending.delete())
    }

    fun clear() {
        file.delete()
        check(!file.baseFile.exists())
        if (pending.exists()) check(pending.delete())
    }
}
