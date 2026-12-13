package com.doublesail.scheduleboard.mijia

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.json.JSONException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class MiSession(val user: String, val token: String, val security: String, val device: String)
internal class MiFailure(val hint: String, val expired: Boolean = false) : IOException(hint)

// Never surface raw exceptions: account URLs, cookies and JSON can contain credentials.
internal inline fun <T> miStep(stage: String, block: () -> T): T = try {
    block()
} catch (e: Exception) {
    val reason = when (e) {
        is CancellationException, is MiFailure -> throw e
        is UnknownHostException -> "无法解析域名，请检查网络或 DNS"
        is SSLException -> "安全连接失败，请检查系统时间和网络"
        is NoRouteToHostException, is ConnectException -> "网络不可达，请检查联网权限和网络"
        is InterruptedIOException -> if (stage == "等待扫码") "二维码已超时，请重新获取" else "请求超时，请重试"
        is JSONException, is ClassCastException, is IllegalArgumentException -> "服务返回格式异常，请稍后重试"
        is IOException -> "连接中断，请刷新重试"
        else -> "处理数据失败，请重试"
    }
    throw MiFailure("${stage}失败，$reason")
}

internal inline fun <T> miStorage(action: String, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: MiFailure) {
    throw e
} catch (_: java.security.GeneralSecurityException) {
    throw MiFailure("系统密钥库暂时无法读取米家会话，可重试读取或扫码登录")
} catch (_: java.security.ProviderException) {
    throw MiFailure("系统密钥库暂时无法读取米家会话，可重试读取或扫码登录")
} catch (_: Exception) {
    throw MiFailure("${action}失败，请解锁手机并检查本机存储后重试")
}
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
    // OkHttp may try the next DNS address for reads. Never replay controls or scenes.
    private val reader = client.newBuilder().retryOnConnectionFailure(true).build()
    private val poller = reader.newBuilder().readTimeout(130, TimeUnit.SECONDS)
        .callTimeout(135, TimeUnit.SECONDS).build()

    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .header("User-Agent", "Android-12-ScheduleBoard-0.5.2-SmartHome")
        .header("Accept-Language", "zh-CN")

    private class Reply(val bytes: ByteArray, val headers: Headers) {
        fun json() = JSONObject(bytes.toString(Charsets.UTF_8).trim().removePrefix("&&&START&&&"))
    }

    private suspend fun fetch(builder: Request.Builder, poll: Boolean = false, redirect: Boolean = false,
        replaySafe: Boolean = true): Reply =
        suspendCancellableCoroutine { continuation ->
            val call = (if (poll) poller else if (replaySafe) reader else client).newCall(builder.build())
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
        val location = miStep("登录入口") {
            val start = fetch(request("https://account.xiaomi.com/pass/serviceLogin?_json=true&sid=mijia&_locale=zh_CN".toHttpUrl())
                .header("Cookie", "deviceId=$device; uLocale=zh_CN")).json()
            trusted(start.getString("location"))
        }
        val qrUrl = "https://account.xiaomi.com/longPolling/loginUrl".toHttpUrl().newBuilder()
            .encodedQuery(location.encodedQuery).setQueryParameter("theme", "").setQueryParameter("bizDeviceType", "")
            .setQueryParameter("_hasLogo", "false").setQueryParameter("_qrsize", "400")
            .setQueryParameter("_dc", System.currentTimeMillis().toString()).build()
        val (poll, imageUrl) = miStep("获取二维码") {
            val login = fetch(request(qrUrl)).json()
            if (login.optInt("code", -1) != 0) throw MiFailure("无法生成二维码，请稍后重试")
            trusted(login.getString("lp")) to trusted(login.getString("qr"))
        }
        val image = miStep("下载二维码") { fetch(request(imageUrl)).bytes }
        showQr(image)
        val signed = miStep("等待扫码") { fetch(request(poll), poll = true).json() }
        if (signed.optInt("code", 0) != 0 || signed.isNull("location") ||
            signed.isNull("cUserId") || signed.isNull("ssecurity"))
            throw MiFailure("扫码已取消或二维码过期，请重新获取")
        val user = signed.getString("cUserId")
        val security = signed.getString("ssecurity")
        var callback = miStep("登录确认") { trusted(signed.getString("location"), callback = true) }
        repeat(4) {
            val answer = miStep("登录确认") { fetch(request(callback), redirect = true) }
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
                .post(protocol.form(path, payload.toString())), replaySafe = path in readPaths)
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
        private val readPaths = setOf("/v2/homeroom/gethome_merged", "/home/home_device_list",
            "/miotspec/prop/get", "/appgateway/miot/appsceneservice/AppSceneService/GetSimpleSceneList")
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
