package com.doublesail.scheduleboard.mijia

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

internal data class Home(val id: Long, val owner: Long, val name: String, val rooms: Map<String, String> = emptyMap())
internal data class Scene(val id: String, val name: String)
internal data class Device(val id: String, val name: String, val room: String, val model: String,
    val type: String, val online: Boolean, val fields: List<Field> = emptyList(),
    val specUnavailable: Boolean = false) {
    val powers = fields.filter { it.name == "on" && it.writable }
    val quickPower = powers.singleOrNull()?.takeIf { online && it.value is Boolean }
    val status get() = when {
        !online -> "离线"
        specUnavailable -> "规格加载失败"
        powers.any { it.value !is Boolean } -> if (powers.any { it.value is Boolean }) "部分状态未知" else "状态未知"
        powers.size > 1 -> "${powers.count { it.value == true }} / ${powers.size} 路开启"
        powers.isNotEmpty() -> if (powers.first().value == true) "已开启" else "已关闭"
        else -> fields.firstOrNull { it.value != null }?.formatted() ?: "在线"
    }
}
internal data class Field(val siid: Int, val piid: Int, val name: String, val label: String,
    val writable: Boolean, val range: List<Double> = emptyList(), val options: Map<Int, String> = emptyMap(),
    val value: Any? = null, val integral: Boolean = true) {
    fun formatted(v: Any? = value): String {
        if (v == null) return "暂不可用"
        if (v is Boolean) return if (v) "开" else "关"
        if (v is Number) options[v.toInt()]?.let { return it }
        val unit = when (name) {
            "temperature", "target-temperature" -> "°C"
            "relative-humidity", "brightness", "filter-life-level", "battery-level", "target-humidity" -> "%"
            "pm2.5-density" -> " μg/m³"
            "color-temperature" -> " K"
            "electric-power" -> " W"
            else -> ""
        }
        return v.toString().removeSuffix(".0") + unit
    }

    fun accepts(v: Any): Boolean {
        if (!writable || value == null) return false
        if (name == "on") return v is Boolean && value is Boolean
        if (v !is Number || !v.toDouble().isFinite() || (integral && v.toDouble() != v.toInt().toDouble())) return false
        if (options.isNotEmpty()) return options.containsKey(v.toInt())
        if (range.size != 3 || v.toDouble() !in range[0]..range[1]) return false
        val steps = (v.toDouble() - range[0]) / range[2]
        return abs(steps - kotlin.math.round(steps)) < .0001
    }

    fun key(did: String) = Triple(did, siid, piid)
    fun address(did: String) = JSONObject().put("did", did).put("siid", siid).put("piid", piid)
}

private val labels = mapOf("on" to "电源", "brightness" to "亮度", "color-temperature" to "色温",
    "mode" to "模式", "fan-level" to "风速", "target-temperature" to "设定温度", "target-humidity" to "目标湿度",
    "temperature" to "温度", "relative-humidity" to "湿度", "pm2.5-density" to "PM2.5", "battery-level" to "电量",
    "filter-life-level" to "滤芯剩余", "electric-power" to "功率", "status" to "状态", "air-quality" to "空气质量")
private val controls = setOf("light", "switch", "outlet", "air-purifier", "air-conditioner", "fan",
    "humidifier", "dehumidifier", "air-conditioner-outlet", "fan-control", "air-fresh", "ceiling-fan",
    "socket", "night-light", "ambient-light", "reading-light")
private val modes = mapOf("auto" to "自动", "sleep" to "睡眠", "silent" to "静音", "favorite" to "最爱",
    "low" to "低", "medium" to "中", "high" to "高", "cool" to "制冷", "heat" to "制热",
    "dry" to "除湿", "fan" to "送风", "manual" to "手动", "idle" to "待机", "off" to "关闭",
    "purifying" to "净化中", "working" to "工作中", "excellent" to "优", "good" to "良")
private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
private fun String.kind() = split(':').getOrNull(3).orEmpty()
private fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)

internal fun fieldsOf(spec: JSONObject): List<Field> {
    val fields = mutableListOf<Field>()
    for (service in spec.getJSONArray("services").objects()) {
        val kind = service.optString("type").kind()
        if (kind == "device-information") continue
        val siid = service.optInt("iid")
        for (property in service.optJSONArray("properties").objects()) {
            val name = property.optString("type").kind()
            val label = labels[name] ?: continue
            val piid = property.optInt("iid")
            val access = property.optJSONArray("access") ?: continue
            val rights = (0 until access.length()).map { access.optString(it) }
            if ("read" !in rights || siid < 1 || piid < 1) continue
            if (name == "on" && kind !in controls) continue
            val options = property.optJSONArray("value-list").objects().filter { it.has("value") }
                .associate { entry ->
                    val description = entry.optString("description").ifBlank { entry.optString("value") }
                    entry.getInt("value") to (modes[description.lowercase()] ?: description)
                }
            val range = property.optJSONArray("value-range")?.let { a ->
                List(3) { a.optDouble(it) }.takeIf { r -> r.all { it.isFinite() } && r[1] > r[0] && r[2] > 0 }
            }.orEmpty()
            val writable = "write" in rights && kind in controls && when (name) {
                "on" -> property.optString("format") == "bool"
                "mode", "fan-level" -> options.isNotEmpty() || (name == "fan-level" && range.isNotEmpty())
                "brightness", "color-temperature", "target-temperature", "target-humidity" -> range.isNotEmpty()
                else -> false
            }
            fields += Field(siid, piid, name, label, writable, range, options, integral = property.optString("format") != "float")
        }
    }
    return fields.distinctBy { it.siid to it.piid }.map { f ->
        if (fields.count { it.name == f.name } > 1) f.copy(label = f.label + " " +
            (fields.filter { it.name == f.name }.indexOf(f) + 1)) else f
    }
}

internal class MiDevices(private val api: MiTransport) {
    private val specs = mutableMapOf<String, List<Field>>()
    private val limit = Semaphore(4)
    suspend fun homes(): List<Home> {
        val request = JSONObject().put("fg", true).put("fetch_share", true).put("fetch_share_dev", true)
            .put("fetch_cariot", true).put("limit", 300).put("app_ver", 7).put("plat_form", 0)
        val result = api.post("/v2/homeroom/gethome_merged", request) as JSONObject
        return (result.optJSONArray("homelist").objects() + result.optJSONArray("share_home_list").objects())
            .mapNotNull { item ->
                val id = item.str("id").toLongOrNull() ?: return@mapNotNull null
                val uid = item.str("uid").toLongOrNull() ?: return@mapNotNull null
                Home(id, uid, item.str("name").ifBlank { "我的家" },
                    item.optJSONArray("roomlist").objects().associate { it.str("id") to it.str("name") })
            }.distinctBy { it.id }
    }

    suspend fun devices(home: Home): List<Device> = coroutineScope {
        val devices = mutableListOf<Device>()
        val pages = mutableSetOf<String>()
        var cursor = ""
        do {
            if (!pages.add(cursor) || pages.size > 50) throw MiFailure("设备列表分页异常，请稍后重试")
            val request = JSONObject().put("home_owner", home.owner).put("home_id", home.id)
                .put("limit", 200).put("start_did", cursor).put("get_split_device", true)
                .put("support_smart_home", true).put("get_cariot_device", true).put("get_third_device", true)
            val data = api.post("/home/home_device_list", request) as JSONObject
            for (entry in data.optJSONArray("device_info").objects()) {
                val id = entry.str("did").takeIf { it.isNotBlank() } ?: continue
                val model = entry.str("model")
                val roomId = entry.str("room_id").ifBlank { entry.str("roomid") }
                val room = entry.str("room_name").ifBlank { home.rooms[roomId].orEmpty() }
                val online = entry.str("isOnline").ifBlank { entry.str("is_online") }.ifBlank { entry.str("online") }
                devices += Device(id, entry.str("name").ifBlank { model.ifBlank { "米家设备" } }, room, model,
                    entry.str("spec_type").ifBlank { entry.str("specType") }, online !in listOf("0", "false"))
            }
            cursor = data.str("max_did")
        } while (data.optBoolean("has_more") && cursor.isNotBlank())
        val needed = devices.map { it.type }.distinct().filter { it.startsWith("urn:") && it !in specs }
        needed.map { urn -> async {
            limit.withPermit {
                try { urn to fieldsOf(api.spec(urn)) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        } }.awaitAll().filterNotNull().forEach { (urn, fields) -> specs[urn] = fields }
        read(devices.distinctBy { it.id }.map {
            it.copy(fields = specs[it.type].orEmpty(), specUnavailable = it.type in needed && it.type !in specs)
        })
    }

    suspend fun read(devices: List<Device>): List<Device> {
        val requests = devices.filter { it.online }.flatMap { d -> d.fields.map { it.address(d.id) } }
        val values = mutableMapOf<Triple<String, Int, Int>, Any>()
        for (batch in requests.chunked(15)) {
            val response = miStep("读取设备状态") {
                api.post("/miotspec/prop/get", JSONObject().put("params", JSONArray(batch)).put("datasource", 1)) as JSONArray
            }
            for (item in response.objects()) {
                if (item.optInt("code", -1) != 0 || item.isNull("value")) continue
                values[Triple(item.str("did"), item.optInt("siid"), item.optInt("piid"))] = item.get("value")
            }
        }
        return devices.map { d -> d.copy(fields = d.fields.map { field ->
            val raw = values[field.key(d.id)]
            field.copy(value = when {
                field.name != "on" -> raw
                raw is Boolean -> raw
                raw is Number && raw.toDouble() in listOf(0.0, 1.0) -> raw.toDouble() == 1.0
                else -> null
            })
        }) }
    }

    suspend fun set(device: Device, field: Field, value: Any) {
        require(device.online && field in device.fields && field.accepts(value))
        val item = field.address(device.id).put("value", value)
        val response = api.post("/miotspec/prop/set", JSONObject().put("params", JSONArray().put(item))) as JSONArray
        val reply = response.objects().singleOrNull()
        if (reply == null || reply.str("did") != device.id || reply.optInt("siid") != field.siid ||
            reply.optInt("piid") != field.piid || reply.optInt("code", -1) !in 0..1)
            throw MiFailure("设备未确认操作，请刷新状态")
    }

    private fun Home.sceneParams() = JSONObject().put("home_id", id.toString()).put("owner_uid", owner)
    private val scenesPath = "/appgateway/miot/appsceneservice/AppSceneService/"
    suspend fun scenes(home: Home): List<Scene> {
        val result = api.post(scenesPath + "GetSimpleSceneList", home.sceneParams().put("app_version", 12).put("get_type", 2))
        return (result as JSONObject).optJSONArray("manual_scene_info_list").objects()
            .filter { it.str("scene_id").isNotBlank() && it.str("name").isNotBlank() }
            .map { Scene(it.str("scene_id"), it.str("name")) }.distinctBy { it.id }
    }

    suspend fun run(home: Home, scene: Scene) {
        val result = api.post(scenesPath + "NewRunScene", home.sceneParams().put("scene_id", scene.id)
            .put("scene_type", 2).put("phone_id", "null"))
        if (result == false || result == JSONObject.NULL) throw MiFailure("场景未执行，请在米家中检查")
    }
}
