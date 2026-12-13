package com.doublesail.scheduleboard.mijia

import android.app.Application
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class MiCloudTest {
    @Test fun errorsIdentifyTheStepWithoutExposingAccountData() {
        for ((error, reason) in listOf(
            java.net.UnknownHostException("private") to "DNS",
            javax.net.ssl.SSLHandshakeException("private") to "安全连接",
            java.net.SocketTimeoutException("private") to "请求超时",
            org.json.JSONException("private") to "返回格式"
        )) {
            val failure = assertThrows(MiFailure::class.java) { miStep("登录入口") { throw error } }
            assertTrue(failure.hint.contains("登录入口"))
            assertTrue(failure.hint.contains(reason))
            assertFalse(failure.hint.contains("private"))
            assertFalse(failure.expired)
        }
        val storage = assertThrows(MiFailure::class.java) {
            miStorage("保存登录会话") { throw java.io.IOException("private") }
        }
        assertTrue(storage.hint.contains("保存登录会话"))
        assertFalse(storage.hint.contains("private"))
        val expired = MiFailure("失效", expired = true)
        assertSame(expired, assertThrows(MiFailure::class.java) { miStep("获取家庭") { throw expired } })
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            miStep("等待扫码") { throw kotlinx.coroutines.CancellationException() }
        }
    }

    @Test fun loginTimeoutBeforeQrIsNotAnExpiredCode() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor {
            throw java.net.SocketTimeoutException("private")
        }.build()
        try {
            MiCloud(client).login { fail() }
            fail()
        } catch (e: MiFailure) {
            assertTrue(e.hint.contains("登录入口"))
            assertFalse(e.hint.contains("二维码"))
        }
    }

    @Test fun wireMatchesIndependentArc4AndShaVectors() {
        val protocol = MiProtocol("dGVzdCBzZWNyZXQ=", ByteArray(12) { it.toByte() })
        val form = protocol.form("/miotspec/prop/get", """{"params":[]}""")
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("1BSvOxdpL1Qg8dgqOQ==", fields["data"])
        assertEquals("3kyuKidreh5NgrUWdvg8C3Pr5C1renGmAyNvyA==", fields["rc4_hash__"])
        assertEquals("WabCo+YQF3Hl/zPV1I+2/C36wtc=", fields["signature"])
        val response = protocol.response("sL3XWmUIQicAwSghDgZBGhE4r4tNKgzReqkXpOBMq7fiaystrN/fHGl6cw==")
        assertEquals(1, response.getJSONArray("result").getInt(0))
    }

    @Test fun rejectsUntrustedScanAndCallbackOrigins() {
        for (address in listOf("http://account.xiaomi.com/", "https://account.xiaomi.com.evil.test/",
            "https://account.xiaomi.com:8080/", "https://user@account.xiaomi.com/")) {
            assertThrows(MiFailure::class.java) { MiCloud.trusted(address) }
        }
        assertThrows(MiFailure::class.java) { MiCloud.trusted("https://example.org/", true) }
        assertEquals("ak.lp.account.xiaomi.com", MiCloud.trusted("https://ak.lp.account.xiaomi.com/p").host)
    }

    @Test fun qrLoginSignsRequestsAndKeepsCookiesOffSpecHost() = runBlocking {
        val requests = mutableListOf<Request>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests.add(req)
            val body = when (req.url.encodedPath) {
                "/pass/serviceLogin" -> """&&&START&&&{"location":"https://account.xiaomi.com/fe/service/login?sid=mijia&_sign=a%2Bb"}"""
                "/longPolling/loginUrl" -> """{"qr":"https://account.xiaomi.com/q","lp":"https://ak.lp.account.xiaomi.com/p","code":0}"""
                "/q" -> "image"
                "/p" -> """{"ssecurity":"dGVzdCBzZWNyZXQ=","cUserId":"test","location":"https://sts.api.mijia.tech/callback"}"""
                "/callback" -> "ok"
                "/app/v2/homeroom/gethome_merged" -> """{"code":0,"result":{"homelist":[{"id":"42","uid":5,"name":"家"}]}}"""
                "/miot-spec-v2/instance" -> """{"services":[]}"""
                else -> error("Unexpected URL")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .apply { if (body == "ok") addHeader("Set-Cookie", "serviceToken=dummy; Path=/; Secure; HttpOnly") }
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val cloud = MiCloud(http)
        var shown = false
        val session = cloud.login { shown = it.decodeToString() == "image" }
        assertTrue(shown)
        assertEquals("a+b", requests[1].url.queryParameter("_sign"))
        val transport = cloud.authorized(session)
        assertEquals(42L, MiDevices(transport).homes().single().id)
        transport.spec("urn:test")
        assertNull(requests.last().header("Cookie"))
        val home = requests.single { it.url.host == "api.mijia.tech" }
        assertTrue(home.header("Cookie")!!.contains("serviceToken=dummy"))
        assertEquals("ENCRYPT-RC4", home.header("miot-encrypt-algorithm"))
        assertFalse(session.toString().contains("dummy"))
    }

    private val spec = """{"services":[
      {"iid":3,"type":"urn:miot-spec-v2:service:switch:1","properties":[
        {"iid":1,"type":"urn:miot-spec-v2:property:on:1","format":"bool","access":["read","write"]}]},
      {"iid":6,"type":"urn:miot-spec-v2:service:switch:1","properties":[
        {"iid":1,"type":"urn:miot-spec-v2:property:on:1","format":"bool","access":["read","write"]}]},
      {"iid":8,"type":"urn:miot-spec-v2:service:light:1","properties":[
        {"iid":3,"type":"urn:miot-spec-v2:property:brightness:1","format":"uint8","access":["read","write"],"value-range":[1,99,2]},
        {"iid":7,"type":"urn:miot-spec-v2:property:temperature:1","format":"float","access":["read"]}]},
      {"iid":12,"type":"urn:miot-spec-v2:service:indicator-light:1","properties":[
        {"iid":1,"type":"urn:miot-spec-v2:property:on:1","format":"bool","access":["read","write"]}]}]}"""

    @Test fun capabilityMappingHonorsStepsAndExcludesIndicatorPower() {
        val fields = fieldsOf(JSONObject(spec))
        assertEquals(listOf("电源 1", "电源 2", "亮度", "温度"), fields.map { it.label })
        val level = fields[2].copy(value = 3)
        assertTrue(level.accepts(99))
        for (invalid in listOf(0, 2, 100, 3.4)) assertFalse(level.accepts(invalid))
        assertFalse(fields[3].copy(value = 20).accepts(21))
        assertFalse(fields[0].accepts(true))
    }

    private class Fake(val data: String, val replies: MutableList<Any>) : MiTransport {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        var specs = 0
        override suspend fun spec(urn: String): JSONObject { specs++; return JSONObject(data) }
        override suspend fun post(path: String, payload: JSONObject): Any {
            calls.add(path to payload)
            return replies.removeAt(0)
        }
    }
    private val home = Home(5, 8, "家", mapOf("3" to "客厅"))

    @Test fun pagesAndMatchesUnorderedPropertiesThenWritesOnlyChosenGang() = runBlocking {
        val first = JSONObject("""{"device_info":[{"did":"A","room_id":3,"name":"开关","spec_type":"urn:test","isOnline":true}],"has_more":true,"max_did":"A"}""")
        val last = JSONObject("""{"device_info":[{"did":"B","name":"灯","spec_type":"urn:test","isOnline":false}]}""")
        val values = JSONArray("""[{"did":"A","siid":6,"piid":1,"value":true,"code":0},{"did":"A","siid":3,"piid":1,"value":false,"code":0}]""")
        val ack = JSONArray("""[{"did":"A","siid":6,"piid":1,"code":0}]""")
        val fake = Fake(spec, mutableListOf(first, last, values, ack))
        val api = MiDevices(fake)
        val devices = api.devices(home)
        assertEquals("A", fake.calls[1].second.getString("start_did"))
        assertEquals(1, fake.specs)
        assertEquals("客厅", devices[0].room)
        assertEquals("离线", devices[1].status)
        assertEquals(listOf(false, true), devices[0].powers.map { it.value })
        api.set(devices[0], devices[0].powers.last(), false)
        val sent = fake.calls.last().second.getJSONArray("params").getJSONObject(0)
        assertEquals(6, sent.getInt("siid"))
        assertFalse(sent.getBoolean("value"))
        assertEquals("/miotspec/prop/set", fake.calls.last().first)
    }

    @Test fun missingGangCannotTurnTheOtherGangIntoAMasterSwitch() = runBlocking {
        val partial = JSONArray("""[{"did":"A","siid":6,"piid":1,"value":1,"code":0},{"did":"A","siid":3,"piid":1,"value":0.2,"code":0}]""")
        val api = MiDevices(Fake(spec, mutableListOf(partial)))
        val device = api.read(listOf(Device("A", "开关", "", "", "", true, fieldsOf(JSONObject(spec))))).single()
        assertNull(device.quickPower)
        assertEquals("部分状态未知", device.status)
        assertFalse(device.powers.first().accepts(true))
        assertTrue(device.powers.last().accepts(false))
    }

    @Test fun rejectedWriteIsNotReportedAsSuccessOrRetried() = runBlocking {
        val field = fieldsOf(JSONObject(spec)).first().copy(value = true)
        val device = Device("A", "灯", "", "", "", true, listOf(field))
        val fake = Fake(spec, mutableListOf(JSONArray("""[{"did":"A","siid":3,"piid":1,"code":-704042011}]""")))
        try { MiDevices(fake).set(device, field, false); fail() } catch (_: MiFailure) { }
        assertEquals(1, fake.calls.size)
    }

    @Test fun sceneRequestUsesSelectedHomeAndOwner() = runBlocking {
        val fake = Fake(spec, mutableListOf(JSONObject("""{"manual_scene_info_list":[{"scene_id":"11","name":"阅读"}]}"""), true))
        val api = MiDevices(fake)
        val scene = api.scenes(home).single()
        assertEquals(1, fake.calls.size)
        api.run(home, scene)
        val body = fake.calls.last().second
        assertEquals("11", body.getString("scene_id"))
        assertEquals("5", body.getString("home_id"))
        assertEquals(8L, body.getLong("owner_uid"))
    }
}
