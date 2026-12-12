package com.doublesail.scheduleboard.mijia

import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class MiSession(val user: String, val token: String, val security: String, val device: String)
internal class MiFailure(val hint: String, val expired: Boolean = false) : IOException(hint)
internal interface MiTransport {
    suspend fun post(path: String, payload: JSONObject): Any
    suspend fun spec(urn: String): JSONObject
}

internal class MiCloud(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS)
        .callTimeout(24, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
) {
    private val poller = client.newBuilder().readTimeout(130, TimeUnit.SECONDS)
        .callTimeout(135, TimeUnit.SECONDS).build()

    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .header("User-Agent", "Android-12-ScheduleBoard-0.5.0-SmartHome")
        .header("Accept-Language", "zh-CN")

    private class Reply(val bytes: ByteArray, val headers: Headers) {
        fun json() = JSONObject(bytes.toString(Charsets.UTF_8).trim().removePrefix("&&&START&&&"))
    }

    private suspend fun fetch(builder: Request.Builder, poll: Boolean = false, redirect: Boolean = false): Reply =
        suspendCancellableCoroutine { continuation ->
            val call = (if (poll) poller else client).newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use {
                            if (!it.isSuccessful && !(redirect && it.isRedirect)) {
                                if (it.code == 401 && it.request.url.host == API) throw expired()
                                throw MiFailure("米家服务暂不可用（HTTP ${it.code}）")
                            }
                            Reply(it.body?.byteStream()?.readLimited() ?: byteArrayOf(), it.headers)
                        }
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                        return
                    }
                    continuation.resume(reply)
                }
            })
        }

    suspend fun login(showQr: (ByteArray) -> Unit): MiSession {
        val device = UUID.randomUUID().toString().replace("-", "").take(16)
        val start = fetch(request("https://account.xiaomi.com/pass/serviceLogin?_json=true&sid=mijia&_locale=zh_CN".toHttpUrl())
            .header("Cookie", "deviceId=$device; uLocale=zh_CN")).json()
        val location = trusted(start.getString("location"))
        val qrUrl = "https://account.xiaomi.com/longPolling/loginUrl".toHttpUrl().newBuilder()
            .encodedQuery(location.encodedQuery).setQueryParameter("theme", "").setQueryParameter("bizDeviceType", "")
            .setQueryParameter("_hasLogo", "false").setQueryParameter("_qrsize", "400")
            .setQueryParameter("_dc", System.currentTimeMillis().toString()).build()
        val login = fetch(request(qrUrl)).json()
        if (login.optInt("code", -1) != 0) throw MiFailure("无法生成二维码，请稍后重试")
        val poll = trusted(login.getString("lp"))
        val image = fetch(request(trusted(login.getString("qr")))).bytes
        showQr(image)
        val signed = fetch(request(poll), poll = true).json()
        if (signed.optInt("code", 0) != 0 || signed.isNull("location") ||
            signed.isNull("cUserId") || signed.isNull("ssecurity"))
            throw MiFailure("扫码已取消或二维码过期，请重新获取")
        val user = signed.getString("cUserId")
        val security = signed.getString("ssecurity")
        var callback = trusted(signed.getString("location"), callback = true)
        repeat(4) {
            val answer = fetch(request(callback), redirect = true)
            val token = Cookie.parseAll(callback, answer.headers).firstOrNull { it.name == "serviceToken" }?.value
            if (!token.isNullOrBlank() && user.isNotBlank() && security.isNotBlank())
                return MiSession(user, token, security, device)
            val next = answer.headers["Location"]?.let { callback.resolve(it) } ?: throw expired()
            callback = trusted(next.toString(), callback = true)
        }
        throw expired()
    }

    fun authorized(session: MiSession): MiTransport = object : MiTransport {
        override suspend fun post(path: String, payload: JSONObject): Any {
            val protocol = MiProtocol(session.security)
            val cookies = "cUserId=${session.user}; serviceToken=${session.token}; yetAnotherServiceToken=${session.token}; " +
                "PassportDeviceId=${session.device}; locale=zh_CN; countryCode=CN; timezone_id=Asia/Shanghai; " +
                "timezone=GMT+08:00; is_daylight=0; dst_offset=0; channel=MI_APP_STORE"
            val result = fetch(request("https://$API/app$path".toHttpUrl())
                .header("Cookie", cookies).header("Accept-Encoding", "identity")
                .header("miot-encrypt-algorithm", "ENCRYPT-RC4").header("miot-accept-encoding", "GZIP")
                .header("x-xiaomi-protocal-flag-cli", "PROTOCAL-HTTP2")
                .post(protocol.form(path, payload.toString())))
            val data = protocol.response(result.bytes.toString(Charsets.UTF_8))
            val code = data.optInt("code", 0)
            if (code == 3 || code == 401) throw expired()
            if (code != 0 || !data.has("result")) throw MiFailure("米家请求失败（$code），请刷新重试")
            return data.get("result")
        }

        override suspend fun spec(urn: String): JSONObject {
            val url = "https://miot-spec.org/miot-spec-v2/instance".toHttpUrl().newBuilder()
                .addQueryParameter("type", urn).build()
            return fetch(request(url)).json()
        }
    }

    companion object {
        private const val API = "api.mijia.tech"
        private fun expired() = MiFailure("米家登录已失效，请重新扫码", expired = true)
        internal fun trusted(raw: String, callback: Boolean = false): HttpUrl {
            val url = raw.toHttpUrl()
            val host = url.host
            val allowed = if (callback) host in setOf("sts.api.mijia.tech", API, "sts.api.io.mi.com", "api.io.mi.com")
                else host == "account.xiaomi.com" || host.endsWith(".account.xiaomi.com")
            if (!allowed || !url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty())
                throw MiFailure("小米登录地址异常，请重新扫码")
            return url
        }
    }
}
