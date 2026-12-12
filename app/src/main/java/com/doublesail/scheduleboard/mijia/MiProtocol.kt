package com.doublesail.scheduleboard.mijia

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import okhttp3.FormBody
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/** Wire format for the mainland Mijia service. HTTPS is always required as well. */
internal class MiProtocol(private val security: String, private val nonce: ByteArray = nonce()) {
    private val key = MessageDigest.getInstance("SHA-256").digest(decode(security) + nonce)
    private fun signature(path: String, fields: Map<String, String>): String {
        val parts = listOf("POST", path) + fields.map { it.key + "=" + it.value } + encode(key)
        return encode(MessageDigest.getInstance("SHA-1").digest(parts.joinToString("&").toByteArray()))
    }

    fun form(path: String, json: String): FormBody {
        val fields = linkedMapOf("data" to json)
        fields["rc4_hash__"] = signature(path, fields)
        val encrypted = fields.mapValues { encode(transform(it.value.toByteArray())) }
        return FormBody.Builder().apply {
            encrypted.forEach { (k, v) -> add(k, v) }
            add("signature", signature(path, encrypted))
            add("ssecurity", security)
            add("_nonce", encode(nonce))
        }.build()
    }

    fun response(text: String): JSONObject {
        if (text.trimStart().startsWith("{")) return JSONObject(text)
        val bytes = transform(decode(text.trim()))
        val content = if (bytes.size > 2 && bytes[0] == 31.toByte() && bytes[1] == 139.toByte()) {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readLimited() }
        } else bytes
        return JSONObject(content.toString(Charsets.UTF_8))
    }

    // Each field uses an independent RC4 stream with the first 1024 bytes discarded.
    private fun transform(bytes: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in s.indices) {
            j = (j + s[i] + key[i % key.size]) and 255
            val saved = s[i]; s[i] = s[j]; s[j] = saved
        }
        j = 0
        val result = ByteArray(bytes.size)
        for (index in -1024 until bytes.size) {
            val i = (index + 1) and 255
            j = (j + s[i]) and 255
            val saved = s[i]; s[i] = s[j]; s[j] = saved
            if (index >= 0) result[index] = (bytes[index].toInt() xor s[(s[i] + s[j]) and 255]).toByte()
        }
        return result
    }

    companion object {
        private val random = SecureRandom()
        private fun nonce() = ByteBuffer.allocate(12).putLong(random.nextLong())
            .putInt((System.currentTimeMillis() / 60_000L).toInt()).array()
        private fun decode(text: String) = text.decodeBase64()?.toByteArray() ?: throw IOException()
        private fun encode(data: ByteArray) = data.toByteString().base64()
    }
}

internal fun java.io.InputStream.readLimited(): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return output.toByteArray()
        if (output.size() + n > 6_000_000) throw IOException()
        output.write(buffer, 0, n)
    }
}
