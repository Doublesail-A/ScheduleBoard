package com.doublesail.scheduleboard.mijia

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

internal data class Home(val id: Long, val owner: Long, val name: String,
    val rooms: Map<String, String> = emptyMap(), val roomByDevice: Map<String, String> = emptyMap())
internal data class Scene(val id: String, val name: String)
internal data class WashAction(val siid: Int, val aiid: Int, val name: String, val label: String)
internal data class Device(val id: String, val name: String, val room: String, val model: String,
    val type: String, val online: Boolean, val fields: List<Field> = emptyList(),
    val specUnavailable: Boolean = false, val channels: Map<Int, String> = emptyMap(),
    val homeId: Long? = null, val homeName: String = "", val actions: List<WashAction> = emptyList()) {
    val cardKey get() = homeId?.let { "$it:$id" } ?: id
    val location get() = listOf(homeName, room).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    val powers = fields.filter { it.name == "on" && it.writable }
    val isMultiSwitch = powers.size > 1 && powers.all { it.service == powers.first().service } &&
        powers.first().service in setOf("", "switch", "outlet", "socket", "light")
    val washer = type.kind() in washerServices || fields.any { it.service in washerServices } || actions.isNotEmpty()
    // Some washers expose this permission outside the washer service. Never infer it from power.
    val remoteBlock: String? = if (!washer) null else when {
        fields.any { it.name == "remote-controllable" && it.value == false } -> "未开启远程控制"
        fields.any { it.name == "remote-controllable" && it.value != true } -> "远程权限未知"
        else -> null
    }
    val canControl get() = online && remoteBlock == null
    val airConditioner = fields.any { it.service == "air-conditioner" }
    val outletOnly = !airConditioner && powers.isNotEmpty() && powers.all {
        it.service in setOf("outlet", "socket", "air-condition-outlet", "air-conditioner-outlet")
    } && fields.none { it.name == "target-temperature" || it.name == "mode" }
    private val mainPower = powers.filter { it.service == if (airConditioner) "air-conditioner" else type.kind() }.singleOrNull()
    val quickPower = (if (airConditioner) mainPower else powers.singleOrNull() ?: mainPower)?.takeIf {
        !washer && online && it.value is Boolean &&
        (channels.keys.all { channel -> channel == it.siid } || (powers.size > 1 && it == mainPower)) }
    val lit get() = online && (quickPower?.value == true || quickPower == null && powers.any { it.value == true })
    val status get() = when {
        !online -> "离线"
        specUnavailable -> "规格加载失败"
        remoteBlock != null -> remoteBlock
        washer && fields.any { it.name == "status" && it.value != null } ->
            fields.first { it.name == "status" && it.value != null }.formatted()
        quickPower != null -> if (quickPower.value == true) {
            val mode = fields.firstOrNull { it.name == "mode" && it.value is Number && it.options.isNotEmpty() }
            val temp = fields.find { it.name == "target-temperature" && it.value != null && it.service == "air-conditioner" }
            listOfNotNull(mode?.formatted() ?: "已开启", temp?.formatted()).joinToString(" · ")
        } else "已关闭"
        powers.any { it.value !is Boolean } -> if (powers.any { it.value is Boolean }) "部分状态未知" else "状态未知"
        isMultiSwitch -> "${powers.count { it.value == true }} / ${powers.size} 路开启"
        powers.isNotEmpty() -> powers.joinToString("  ") { it.label + " " + it.formatted() }
        else -> fields.firstOrNull { it.name == "status" && it.value != null }?.formatted()
            ?: fields.firstOrNull { it.value != null }?.let { "${it.label} ${it.formatted()}" }
            ?: if (fields.isNotEmpty()) "暂无读数" else "在线"
    }
}
internal data class Field(val siid: Int, val piid: Int, val name: String, val label: String,
    val writable: Boolean, val range: List<Double> = emptyList(), val options: Map<Int, String> = emptyMap(),
    val value: Any? = null, val integral: Boolean = true, val service: String = "") {

    fun matches(expected: Any): Boolean = when {
        value is Number && expected is Number -> abs(value.toDouble() - expected.toDouble()) < .0001
        else -> value == expected
    }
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
            "left-time", "remaining-time" -> " 分钟"
            else -> ""
        }
        return v.toString().removeSuffix(".0") + unit
    }

    fun accepts(v: Any): Boolean {
        if (!writable || value == null) return false
        if (name == "on") return v is Boolean && value is Boolean
        if (value !is Number || v !is Number || !v.toDouble().isFinite() || (integral && v.toDouble() != v.toInt().toDouble())) return false
        if (options.isNotEmpty()) return options.containsKey(v.toInt())
        if (range.size != 3 || v.toDouble() !in range[0]..range[1]) return false
        val steps = (v.toDouble() - range[0]) / range[2]
        return abs(steps - kotlin.math.round(steps)) < .0001
    }

    fun key(did: String) = Triple(did, siid, piid)
    fun address(did: String) = JSONObject().put("did", did).put("siid", siid).put("piid", piid)
}

private val washerServices = setOf("washer", "washer-dryer", "washing-machine")
private val labels = mapOf("on" to "电源", "brightness" to "亮度", "color-temperature" to "色温",
    "left-time" to "剩余时间", "remaining-time" to "剩余时间", "door-state" to "机门",
    "remote-controllable" to "远程控制",
    "wash-mode" to "洗涤程序", "run-status" to "当前阶段", "spin-speed" to "脱水转速",
    "mode" to "模式", "fan-level" to "风速", "target-temperature" to "设定温度", "target-humidity" to "目标湿度",
    "temperature" to "温度", "relative-humidity" to "湿度", "pm2.5-density" to "PM2.5", "battery-level" to "电量",
    "filter-life-level" to "滤芯剩余", "electric-power" to "功率", "status" to "状态", "air-quality" to "空气质量")
private val controls = setOf("light", "switch", "outlet", "air-purifier", "air-conditioner", "fan",
    "humidifier", "dehumidifier", "air-conditioner-outlet", "fan-control", "air-fresh", "ceiling-fan",
    "socket", "night-light", "ambient-light", "reading-light", "air-condition-outlet") + washerServices
private val modes = mapOf("auto" to "自动", "sleep" to "睡眠", "silent" to "静音", "favorite" to "最爱",
    "low" to "低", "medium" to "中", "high" to "高", "cool" to "制冷", "heat" to "制热",
    "dry" to "除湿", "fan" to "送风", "manual" to "手动", "idle" to "待机", "off" to "关闭",
    "purifying" to "净化中", "working" to "工作中", "excellent" to "优", "good" to "良",
    "cooling" to "制冷", "heating" to "制热", "dehumidification" to "除湿", "fan only" to "送风",
    "standby" to "待机", "power off" to "已关机", "paused" to "已暂停", "pause" to "已暂停",
    "completed" to "已完成", "wash end" to "洗涤完成", "washing" to "洗涤中", "rinsing" to "漂洗中",
    "spinning" to "脱水中", "drying" to "烘干中", "mixed" to "混合洗", "quick wash" to "快速洗",
    "cotton" to "棉织物", "wool" to "羊毛", "closed" to "已关", "opened" to "已开")
private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
private fun String.kind() = split(':').getOrNull(3).orEmpty()
private fun JSONObject.str(key: String) = if (isNull(key)) "" else optString(key)

internal fun fieldsOf(spec: JSONObject): List<Field> {
    val fields = mutableListOf<Field>()
    val services = spec.getJSONArray("services").objects()
    val hasClimate = services.any { it.optString("type").kind() == "air-conditioner" }
    for (service in services) {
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
            if (name == "on" && hasClimate && kind in setOf("outlet", "socket", "air-condition-outlet", "air-conditioner-outlet")) continue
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
                "mode", "fan-level", "wash-mode", "spin-speed" ->
                    options.isNotEmpty() || (name == "fan-level" && range.isNotEmpty())
                "brightness", "color-temperature", "target-temperature", "target-humidity" ->
                    range.isNotEmpty() || options.isNotEmpty()
                else -> false
            }
            fields += Field(siid, piid, name, label, writable, range, options,
                integral = property.optString("format") != "float", service = kind)
        }
    }
    return fields.distinctBy { it.siid to it.piid }.sortedBy { it.siid }.labelChannels(emptyMap())
}

internal fun washActions(spec: JSONObject): List<WashAction> {
    val names = mapOf("start-wash" to "开始洗涤", "pause" to "暂停洗涤",
        "stop-washing" to "停止洗涤", "stop-wash" to "停止洗涤")
    val services = spec.optJSONArray("services").objects().filter { it.optString("type").kind() in washerServices }
    return buildList {
        for ((position, service) in services.withIndex()) {
            val siid = service.optInt("iid")
            for (action in service.optJSONArray("actions").objects()) {
                val name = action.optString("type").kind()
                val label = names[name] ?: continue
                val aiid = action.optInt("iid")
                if (siid < 1 || aiid < 1 || action.optJSONArray("in")?.length() != 0) continue
                add(WashAction(siid, aiid, name, if (services.size == 1) label else "${position + 1} 号筒 · $label"))
            }
        }
    }.distinctBy { it.siid to it.aiid }
}

private val serviceLabels = mapOf("night-light" to "夜灯", "ambient-light" to "氛围灯",
    "reading-light" to "阅读灯", "light" to "灯光", "fan-control" to "风扇",
    "outlet" to "插座", "air-conditioner" to "空调", "air-purifier" to "净化器")

private fun List<Field>.labelChannels(channels: Map<Int, String>): List<Field> {
    val names = groupBy { it.name }
    return map { field ->
        val peers = names.getValue(field.name)
        val channel = channels[field.siid]?.trim()?.takeIf { name ->
            name.isNotEmpty() && channels.values.count { it.trim() == name } == 1
        }
        val base = labels.getValue(field.name)
        val serviceName = serviceLabels[field.service]?.takeIf { peers.size > 1 &&
            peers.count { it.service == field.service } == 1 }
        val title = when {
            channel != null && field.name == "on" -> channel
            channel != null && peers.size > 1 -> "$channel · $base"
            serviceName != null -> "$serviceName$base"
            peers.size > 1 -> "$base ${peers.indexOf(field) + 1}"
            else -> base
        }
        field.copy(label = title)
    }
}

// MIoT's .sN suffix describes service N on a parent DID. A gateway's parent_id
// alone never identifies a split service: separate sensors can share a gateway.
private val splitId = Regex("""^(.+)\.s([1-9]\d*)$""")

internal fun physicalDevices(rows: List<Device>): List<Device> {
    val byId = linkedMapOf<String, Device>()
    for (row in rows) {
        val old = byId[row.id]
        byId[row.id] = if (old == null) row else old.copy(
            type = old.type.ifBlank { row.type }, model = old.model.ifBlank { row.model },
            room = old.room.ifBlank { row.room }, name = old.name.ifBlank { row.name })
    }
    val channels = mutableMapOf<String, MutableMap<Int, String>>()
    val children = mutableSetOf<String>()
    for (row in byId.values.toList()) {
        val match = splitId.matchEntire(row.id) ?: continue
        val parent = byId[match.groupValues[1]] ?: continue
        val siid = match.groupValues[2].toIntOrNull() ?: continue
        children.add(row.id)
        channels.getOrPut(parent.id) { mutableMapOf() }[siid] = row.name.takeUnless {
            it == parent.name || it == row.model
        }.orEmpty()
        byId[parent.id] = parent.copy(type = parent.type.ifBlank {
            if (parent.model.isBlank() || parent.model == row.model) row.type else ""
        },
            room = parent.room.ifBlank { row.room })
    }
    return byId.values.filterNot { it.id in children }.map { device ->
        device.copy(channels = channels[device.id].orEmpty())
    }
}

internal class MiDevices(private val api: MiTransport) {
    private data class Capabilities(val fields: List<Field>, val actions: List<WashAction>)
    private val specs = mutableMapOf<String, Capabilities>()
    private val limit = Semaphore(4)
    suspend fun homes(): List<Home> {
        val request = JSONObject().put("fg", true).put("fetch_share", true).put("fetch_share_dev", true)
            .put("fetch_cariot", true).put("limit", 300).put("app_ver", 7).put("plat_form", 0)
        val result = api.post("/v2/homeroom/gethome_merged", request) as JSONObject
        return (result.optJSONArray("homelist").objects() + result.optJSONArray("share_home_list").objects())
            .mapNotNull { item ->
                val id = item.str("id").toLongOrNull() ?: return@mapNotNull null
                val uid = item.str("uid").toLongOrNull() ?: return@mapNotNull null
                val rooms = item.optJSONArray("roomlist").objects()
                val membership = buildMap {
                    for (room in rooms) {
                        val members = room.optJSONArray("dids") ?: continue
                        for (i in 0 until members.length()) {
                            val did = members.optString(i)
                            if (did.isNotBlank()) put(did, room.str("name"))
                        }
                    }
                }
                Home(id, uid, item.str("name").ifBlank { "我的家" },
                    rooms.associate { it.str("id") to it.str("name") }, membership)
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
                    .ifBlank { home.roomByDevice[id].orEmpty() }
                val online = entry.str("isOnline").ifBlank { entry.str("is_online") }.ifBlank { entry.str("online") }
                devices += Device(id, entry.str("name").ifBlank { model.ifBlank { "米家设备" } }, room, model,
                    entry.str("spec_type").ifBlank { entry.str("specType") }, online !in listOf("0", "false"))
            }
            cursor = data.str("max_did")
        } while (data.optBoolean("has_more") && cursor.isNotBlank())
        val physical = physicalDevices(devices)
        val needed = physical.map { it.type }.distinct().filter { it.startsWith("urn:") && it !in specs }
        needed.map { urn -> async {
            limit.withPermit {
                try {
                    val spec = api.spec(urn)
                    urn to Capabilities(fieldsOf(spec), washActions(spec))
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        } }.awaitAll().filterNotNull().forEach { (urn, fields) -> specs[urn] = fields }
        read(physical.map {
            it.copy(fields = specs[it.type]?.fields.orEmpty().labelChannels(it.channels),
                actions = specs[it.type]?.actions.orEmpty(),
                specUnavailable = it.type in needed && it.type !in specs, homeId = home.id, homeName = home.name)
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
            val value = when {
                field.name == "on" || field.name == "remote-controllable" -> when (raw) {
                    is Boolean -> raw
                    is Number -> when (raw.toDouble()) { 1.0 -> true; 0.0 -> false; else -> null }
                    is String -> when (raw.trim().lowercase()) { "true", "1", "on" -> true; "false", "0", "off" -> false; else -> null }
                    else -> null
                }
                raw is Number -> raw
                field.writable -> (raw as? String)?.toDoubleOrNull()?.takeIf { it.isFinite() }
                else -> raw
            }
            field.copy(value = value)
        }) }
    }

    suspend fun set(device: Device, field: Field, value: Any) = setFields(device, mapOf(field to value))

    // A multi-channel shutdown is one request. Confirm every address, regardless of reply order.
    private suspend fun setFields(device: Device, changes: Map<Field, Any>) {
        require(device.canControl && changes.isNotEmpty() && changes.all { (field, value) ->
            field in device.fields && field.accepts(value)
        })
        val params = JSONArray()
        changes.forEach { (field, value) -> params.put(field.address(device.id).put("value", value)) }
        val replies = (api.post("/miotspec/prop/set", JSONObject().put("params", params)) as JSONArray).objects()
        if (replies.size != changes.size || changes.keys.any { field ->
                replies.singleOrNull { it.str("did") == device.id && it.optInt("siid") == field.siid &&
                    it.optInt("piid") == field.piid }?.optInt("code", -1) !in 0..1
            }) throw MiFailure("设备未确认操作，请刷新状态")
    }

    suspend fun setAndRead(device: Device, field: Field, value: Any,
        pause: suspend (Long) -> Unit = { delay(it) }) = setAndRead(device, mapOf(field to value), pause)

    suspend fun setAndRead(device: Device, changes: Map<Field, Any>,
        pause: suspend (Long) -> Unit = { delay(it) }): Pair<Device, Boolean> {
        setFields(device, changes)
        var latest = device
        for (wait in listOf(150L, 550L, 1300L)) {
            pause(wait)
            latest = read(listOf(device)).single()
            if (changes.all { (field, value) ->
                    latest.fields.any { it.siid == field.siid && it.piid == field.piid && it.matches(value) }
                }) return latest to true
        }
        return latest to false
    }

    suspend fun wash(device: Device, action: WashAction) {
        require(device.canControl && action in device.actions)
        val item = JSONObject().put("did", device.id).put("siid", action.siid)
            .put("aiid", action.aiid).put("in", JSONArray())
        val reply = api.post("/miotspec/action", JSONObject().put("params", item)) as? JSONObject
        if (reply == null || reply.optInt("code", -1) !in 0..1 ||
            (reply.has("did") && reply.str("did") != device.id) ||
            reply.optInt("siid", action.siid) != action.siid || reply.optInt("aiid", action.aiid) != action.aiid)
            throw MiFailure("设备未确认操作，请在米家检查状态和远程控制权限")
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
