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
    @Test fun cryptoRetryDoesNotRepeatCloudWorkOrSwallowCancellation() = runBlocking {
        var calls = 0
        assertTrue(trySaveMiSession { if (++calls == 1) throw java.security.InvalidKeyException() })
        assertEquals(2, calls)
        calls = 0
        assertFalse(trySaveMiSession { calls++; throw java.security.InvalidKeyException() })
        assertEquals(3, calls)
        assertFalse(trySaveMiSession { throw java.io.IOException() })
        try { trySaveMiSession { throw kotlinx.coroutines.CancellationException() }; fail() }
        catch (_: kotlinx.coroutines.CancellationException) { }
    }

    @Test fun interruptedAccountChangeCannotResumePreviousAccount() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val vault = MiVault(app)
        val file = java.io.File(app.noBackupFilesDir, "mijia.enc")
        val pending = java.io.File(app.noBackupFilesDir, "mijia.pending")
        file.writeBytes(ByteArray(40))
        pending.createNewFile()
        val failure = assertThrows(MiFailure::class.java) { vault.load() }
        assertTrue(failure.hint.contains("重新扫码"))
        assertTrue(file.exists())
        vault.clear()
        assertNull(vault.load())
    }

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

    @Test fun deviceWithoutRoomIdGetsMembershipFromHomeRoomList() = runBlocking {
        val homes = JSONObject("""{"homelist":[{"id":"42","uid":5,"name":"家",
            "roomlist":[{"id":7,"name":"厨房","dids":["AB",321]}]}]}""")
        val rows = JSONObject("""{"device_info":[{"did":"AB"},{"did":321}]}""")
        val api = MiDevices(Fake(spec, mutableListOf(homes, rows)))
        assertEquals(listOf("厨房","厨房"), api.devices(api.homes().single()).map { it.room })
    }

    @Test fun washerActionsAreSpecBoundNoArgumentAndNeverSentDuringReads() = runBlocking {
        val washer = """{"services":[{"iid":4,"type":"urn:test:service:washer","properties":[
            {"iid":1,"type":"urn:test:property:status","format":"uint8","access":["read"],"value-list":[{"value":1,"description":"standby"}]},
            {"iid":7,"type":"urn:test:property:mode","format":"uint8","access":["read","write"],"value-list":[{"value":1,"description":"cotton"}]}],
            "actions":[{"iid":6,"type":"urn:test:action:start-wash","in":[]},
                       {"iid":7,"type":"urn:test:action:pause","in":[]},
                       {"iid":8,"type":"urn:test:action:stop-washing","in":[1]},
                       {"iid":9,"type":"urn:test:action:factory-reset","in":[]}]}]}"""
        val fake = Fake(washer, mutableListOf(
            JSONObject("""{"device_info":[{"did":"W","spec_type":"urn:test:device:washer","isOnline":true}]}"""),
            JSONArray("""[{"did":"W","siid":4,"piid":1,"value":1,"code":0}]"""),
            JSONObject("""{"did":"W","siid":4,"aiid":7,"code":0}""")))
        val client = MiDevices(fake)
        val device = client.devices(home).single()
        assertEquals(listOf("开始洗涤","暂停洗涤"),device.actions.map { it.label })
        assertTrue(device.fields.last().writable)
        assertEquals("待机",device.status)
        assertNull(device.quickPower)
        assertEquals(2,fake.calls.size)
        val action = device.actions.last()
        try { client.wash(device.copy(online = false),action); fail() } catch (_: IllegalArgumentException) { }
        try { client.wash(device,action.copy(aiid=99)); fail() } catch (_: IllegalArgumentException) { }
        client.wash(device,action)
        assertEquals(3,fake.calls.size)
        assertEquals("/miotspec/action",fake.calls.last().first)
        val sent = fake.calls.last().second.getJSONObject("params")
        assertEquals(7,sent.getInt("aiid"))
        assertEquals(4,sent.getInt("siid"))
        assertEquals(0,sent.getJSONArray("in").length())
    }

    @Test fun washerHonorsReadableRemotePermissionAcrossServicesAndFailsClosed() = runBlocking {
        val spec = """{"services":[{"iid":2,"type":"urn:test:service:washer","properties":[
            {"iid":1,"type":"urn:test:property:on","format":"bool","access":["read","write"]}],
            "actions":[{"iid":3,"type":"urn:test:action:start-wash","in":[]}]},
            {"iid":32,"type":"urn:test:service:recommended-standard","properties":[
            {"iid":1,"type":"urn:test:property:remote-controllable","format":"bool","access":["read","notify"]}]}]}"""
        val fake = Fake(spec, mutableListOf(
            JSONObject("""{"device_info":[{"did":"W","spec_type":"urn:test:device:washer","isOnline":true}]}"""),
            JSONArray("""[{"did":"W","siid":2,"piid":1,"value":true,"code":0},
                {"did":"W","siid":32,"piid":1,"value":"false","code":0}]"""),
            JSONArray("""[{"did":"W","siid":32,"piid":1,"code":-1}]"""),
            JSONArray("""[{"did":"W","siid":32,"piid":1,"value":1,"code":0}]""")))
        val client = MiDevices(fake)
        val blocked = client.devices(home).single()
        assertEquals("未开启远程控制", blocked.status)
        assertFalse(blocked.fields.last().writable)
        val unknown = client.read(listOf(blocked)).single()
        assertEquals("远程权限未知", unknown.status)
        for (device in listOf(blocked, unknown)) {
            assertFalse(device.canControl)
            try { client.wash(device, device.actions.single()); fail() } catch (_: IllegalArgumentException) { }
            try { client.set(device, device.fields.first(), false); fail() } catch (_: IllegalArgumentException) { }
        }
        assertTrue(client.read(listOf(blocked)).single().canControl)
        assertTrue(fake.calls.all { it.first in setOf("/home/home_device_list", "/miotspec/prop/get") })
    }

    @Test fun acPartnerAddressesClimateServiceNotItsOutlet() = runBlocking {
        val spec = JSONObject("""{"services":[
            {"iid":2,"type":"urn:test:service:air-condition-outlet","properties":[
             {"iid":1,"type":"urn:test:property:on","format":"bool","access":["read","write"]}]},
            {"iid":3,"type":"urn:test:service:air-conditioner","properties":[
             {"iid":5,"type":"urn:test:property:on","format":"bool","access":["read","write"]},
             {"iid":3,"type":"urn:test:property:target-temperature","format":"float","access":["read","write"],"value-range":[16,30,0.5]}]}]}""")
        val fields = fieldsOf(spec)
        assertEquals(2,fields.size)
        val target = fields.last().copy(value=22)
        assertTrue(target.accepts(22.5))
        assertFalse(target.accepts(32.5))
        val ac = Device("C","空调","","","urn:test:device:air-condition-outlet",true,
            listOf(fields.first().copy(value=true),target))
        assertEquals(3,ac.quickPower?.siid)
        assertEquals(5,ac.quickPower?.piid)
        assertEquals("已开启 · 22°C",ac.status)
        val fake = Fake(spec.toString(), mutableListOf(
            JSONArray("""[{"did":"C","siid":3,"piid":3,"code":0}]""")))
        val client = MiDevices(fake)
        try { client.set(ac, target, 22.25); fail() } catch (_: IllegalArgumentException) { }
        client.set(ac, target, 22.5)
        val request = fake.calls.single()
        assertEquals("/miotspec/prop/set", request.first)
        val param = request.second.getJSONArray("params").getJSONObject(0)
        assertEquals("C", param.getString("did"))
        assertEquals(3, param.getInt("siid"))
        assertEquals(3, param.getInt("piid"))
        assertEquals(22.5, param.getDouble("value"), 0.0)
    }

    @Test fun splitRowsAcrossPagesBecomeTwoNamedGangsAddressedThroughTheParent() = runBlocking {
        val first = JSONObject("""{"device_info":[
            {"did":"A.s6","name":"走廊灯","spec_type":"urn:test","room_id":3},
            {"did":"A.s3","name":"主灯","spec_type":"urn:test"}
        ],"has_more":true,"max_did":"A.s3"}""")
        val last = JSONObject("""{"device_info":[
            {"did":"A","name":"双键","spec_type":"urn:test","isOnline":true},
            {"did":"A.s3","name":"主灯","spec_type":"urn:test"}
        ]}""")
        val values = JSONArray("""[{"did":"A","siid":3,"piid":1,"value":1,"code":0},
            {"did":"A","siid":6,"piid":1,"value":false,"code":0}]""")
        val ack = JSONArray("""[{"did":"A","siid":6,"piid":1,"code":0}]""")
        val fake = Fake(spec, mutableListOf(first, last, values, ack))
        val api = MiDevices(fake)
        val device = api.devices(home).single()
        assertEquals("A", device.id)
        assertEquals("客厅", device.room)
        assertEquals(listOf("主灯", "走廊灯"), device.powers.map { it.label })
        assertNull(device.quickPower)
        val params = fake.calls.last().second.getJSONArray("params")
        assertEquals(4, params.length())
        for (i in 0 until params.length()) assertEquals("A", params.getJSONObject(i).getString("did"))
        api.set(device, device.powers[1], true)
        val sent = fake.calls.last().second.getJSONArray("params").getJSONObject(0)
        assertEquals("A", sent.getString("did"))
        assertEquals(6, sent.getInt("siid"))
        assertTrue(sent.getBoolean("value"))
    }

    @Test fun sameNamesAndUnmatchedIdsDoNotLoseRealDevices() {
        val base = Device("A", "射灯", "书房", "test", "", true)
        val rows = listOf(base, base.copy(id = "B"), base.copy(id = "C.s2"), base.copy(id = "A.s3"),
            base.copy(id = "A.s5"), base.copy(id = "A.sensor"), base.copy(type = "urn:test"))
        val physical = physicalDevices(rows)
        assertEquals(listOf("A","B","C.s2","A.sensor"), physical.map { it.id })
        assertEquals("urn:test", physical.first().type)
        assertEquals(setOf(3, 5), physical.first().channels.keys)
        val partial = physical.first().copy(fields = listOf(Field(3,1,"on","电源",true,value=true)))
        assertNull(partial.quickPower)
    }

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

    @Test fun staleCloudEchoAndStringEncodedPowerDoNotRepeatTheCommand() = runBlocking {
        val field = fieldsOf(JSONObject(spec)).first().copy(value = false)
        val device = Device("A", "灯", "", "", "", true, listOf(field))
        val ack = JSONArray("""[{"did":"A","siid":3,"piid":1,"code":1}]""")
        val old = JSONArray("""[{"did":"A","siid":3,"piid":1,"code":0,"value":"0"}]""")
        val now = JSONArray("""[{"did":"A","siid":3,"piid":1,"code":0,"value":"true"}]""")
        val fake = Fake(spec, mutableListOf(ack, old, now))
        val (updated, matches) = MiDevices(fake).setAndRead(device, field, true) {}
        assertTrue(matches)
        assertEquals(true, updated.quickPower?.value)
        assertEquals(listOf("set", "get", "get"), fake.calls.map { it.first.substringAfterLast('/') })
    }

    @Test fun separateLightAndMainPowerAreNotTreatedAsGangs() {
        val light = Field(3, 1, "on", "夜灯", true, value = true, service = "night-light")
        val main = light.copy(siid = 2, value = false, service = "air-purifier")
        val purifier = Device("A","净化器","","","urn:test:device:air-purifier",true,listOf(light,main))
        assertFalse(purifier.isMultiSwitch)
        assertEquals(main,purifier.quickPower)
        assertFalse(purifier.lit)
        assertEquals("已关闭",purifier.status)
    }

    @Test fun allOffIsOneBatchWithOnlyActiveChannelsAndChecksAllReplies() = runBlocking {
        val powers = fieldsOf(JSONObject(spec)).take(2).map { it.copy(value = true) }
        val device = Device("A", "开关", "", "", "urn:test:device:switch", true, powers)
        val ack = JSONArray("""[{"did":"A","siid":6,"piid":1,"code":0},{"did":"A","siid":3,"piid":1,"code":0}]""")
        val result = JSONArray("""[{"did":"A","siid":3,"piid":1,"code":0,"value":false},{"did":"A","siid":6,"piid":1,"code":0,"value":false}]""")
        val fake = Fake(spec, mutableListOf(ack, result))
        val changes = device.offFields.associateWith { false }
        val (updated, matches) = MiDevices(fake).setAndRead(device, changes) {}
        assertTrue(matches)
        assertFalse(updated.lit)
        assertEquals(listOf("/miotspec/prop/set", "/miotspec/prop/get"), fake.calls.map { it.first })
        val batch = fake.calls.first().second.getJSONArray("params")
        assertEquals(2, batch.length())
        assertTrue((0..1).all { !batch.getJSONObject(it).getBoolean("value") })
        assertTrue(updated.offFields.isEmpty())
        val incomplete = Fake(spec, mutableListOf(JSONArray().put(ack.get(0))))
        try { MiDevices(incomplete).setAndRead(device, changes) {}; fail() } catch (_: MiFailure) { }
        assertEquals(1, incomplete.calls.size)
    }

    @Test fun temperatureAndModesUseSupportedStepsAndService() {
        val mode = Field(3, 1, "mode", "模式", true, options = linkedMapOf(3 to "自动", 7 to "制冷", 1 to "制热"),
            value = 3, service = "air-conditioner")
        val temp = Field(3, 2, "target-temperature", "温度", true, listOf(16.0,30.0,.5), value = 22.0,
            integral = false, service = "air-conditioner")
        val light = Field(4, 1, "brightness", "灯光", true, listOf(1.0,100.0,1.0), value = 30)
        val ac = Device("A","空调","","","",true,listOf(light, mode, temp))
        assertEquals(temp, ac.adjustment())
        assertEquals(22.5, temp.atPosition(.46f).value)
        assertEquals(30.0, temp.atPosition(2f).value)
        assertEquals(3, mode.atPosition(0f).value)
        assertEquals(7, mode.atPosition(.5f).value)
        assertEquals(1, mode.atPosition(1f).value)
        assertEquals(3, mode.atPosition(1f).steps)
        assertNull(ac.copy(online = false).adjustment())
        assertNull(ac.copy(fields = listOf(mode.copy(writable = false))).adjustment())
        assertNull(ac.copy(fields = listOf(temp.copy(value = null))).adjustment())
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
