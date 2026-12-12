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
import org.json.JSONObject

/** Only the Mijia session is retained. No Xiaomi account password or account-wide pass token. */
internal class MiVault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "mijia.enc"))
    private val alias = "scheduleboard_mijia_v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    fun load(): Pair<MiSession, Long?>? {
        if (!file.baseFile.exists()) return null
        val data = file.readFully()
        require(data.size in 29..65536)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        val json = JSONObject(cipher.doFinal(data, 12, data.size - 12).toString(Charsets.UTF_8))
        return MiSession(json.getString("user"), json.getString("token"), json.getString("security"),
            json.getString("device")) to json.optLong("home", -1).takeIf { it >= 0 }
    }

    fun save(session: MiSession, home: Long?) {
        val json = JSONObject().put("user", session.user).put("token", session.token)
            .put("device", session.device).put("security", session.security).put("home", home)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun clear() {
        file.delete()
        check(!file.baseFile.exists())
    }
}
