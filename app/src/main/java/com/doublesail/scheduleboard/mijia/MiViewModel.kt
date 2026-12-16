package com.doublesail.scheduleboard.mijia

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

internal data class MiState(
    val connected: Boolean = false, val qr: Bitmap? = null, val busy: Boolean = false,
    val homes: List<Home> = emptyList(), val home: Home? = null,
    val devices: List<Device> = emptyList(), val scenes: List<Scene> = emptyList(),
    val message: String? = null, val updated: String = "", val stale: Boolean = false,
    val scenesUnavailable: Boolean = false, val networkWarning: String? = null,
    val layout: MiLayout = MiLayout(), val missingHomes: Int = 0,
    val pending: Set<String> = emptySet(), val failures: Map<String, String> = emptyMap(),
    val temporary: Boolean = false, val restoreFailed: Boolean = false
) {
    val visibleDevices get() = layout.sorted(devices).filterNot { it.cardKey in layout.hidden }
    val homeDevices get() = visibleDevices.filter { it.homeId == null || it.homeId == home?.id }
    val favorites get() = visibleDevices.filter { it.cardKey in layout.favorites }.distinctBy { it.id }
}

// Keep the acknowledged state separate from the value currently shown to the user.
internal fun MiState.preview(edits: Map<String, Map<Field, Any>>): MiState {
    if (edits.isEmpty()) return this
    return copy(pending = edits.keys, devices = devices.map { device ->
        val changes = edits[device.id] ?: return@map device
        device.copy(fields = device.fields.map { field ->
            val value = changes.entries.firstOrNull { it.key.siid == field.siid && it.key.piid == field.piid }?.value
            if (value == null) field else field.copy(value = value)
        })
    })
}

internal fun MiState.mergeRead(fresh: List<Device>): MiState {
    val byId = fresh.associateBy { it.id }
    return copy(failures = failures - byId.keys, devices = devices.map { device ->
        val next = byId[device.id] ?: return@map device
        if (device.cardKey == next.cardKey) next else device.copy(fields = device.fields.map { field ->
            field.copy(value = next.fields.find { it.siid == field.siid && it.piid == field.piid }?.value)
        })
    })
}

internal class MiViewModel(application: Application) : AndroidViewModel(application) {
    private val vault = MiVault(application)
    private val display = MiDisplay(application)
    private val cloud = MiCloud()
    private val mutable = MutableStateFlow(MiState())
    private val access = MutableStateFlow(MiAccess.AVAILABLE)
    private val edits = MutableStateFlow<Map<String, Map<Field, Any>>>(emptyMap())
    private var revision = 0L
    private var lastFull = 0L
    private var lastRead = 0L
    private fun now() = android.os.SystemClock.elapsedRealtime()
    val state = combine(mutable, access, edits) { data, network, pending ->
        data.withAccess(network).preview(pending)
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MiState())
    private var session: MiSession? = null
    private var api: MiDevices? = null
    private var task: Job? = null
    private var refreshing = false
    private var backgroundRead: Job? = null
    private var scanning = false
    private var restored = false
    private var preferred: Long? = null
    private var pendingHome = false

    private fun poll() {
        val client = api ?: return
        val data = mutable.value
        if (task?.isActive == true || backgroundRead?.isActive == true || edits.value.isNotEmpty() ||
            access.value != MiAccess.AVAILABLE) return
        if (data.stale || data.devices.isEmpty() || now() - lastFull >= 120_000L) {
            refresh()
            return
        }
        if (now() - lastRead < 3500L) return
        val devices = (data.homeDevices + data.favorites).filter { it.online }.distinctBy { it.id }
        if (devices.isEmpty()) return
        val start = revision
        backgroundRead = viewModelScope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) { client.read(devices) }
                // A newer command must always win over an older poll, even after its confirmation.
                if (revision == start && api === client) {
                    lastRead = now()
                    mutable.update { it.mergeRead(fresh).copy(updated = stamp()) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (api === client && start == revision) {
                    if (e is MiFailure && e.expired) expire(e)
                    else mutable.update { it.copy(stale = true, message = "状态刷新失败，将自动重试") }
                }
            }
        }
    }

    // The clock keeps an adjacent page composed. Only warm an already signed-in account
    // while the activity is in the foreground. Never launch a login from the clock.
    suspend fun standby() {
        delay(1500)
        if (!restored && !scanning) refresh()
        while (true) {
            delay(60_000)
            if (session != null && !mutable.value.stale) poll()
        }
    }

    suspend fun visible(): Unit = coroutineScope {
        val monitor = launch {
            miAccess(getApplication<Application>()).collectLatest { next ->
                val previous = access.value
                access.value = next
                if (next != MiAccess.AVAILABLE) {
                    mutable.update { it.copy(stale = it.connected) }
                    if (scanning) cancelScan()
                } else if (previous != MiAccess.AVAILABLE) {
                    // Wait for any pending operation, then read only. Never replay a write.
                    delay(500)
                    task?.join()
                    if (session != null && mutable.value.stale) refresh()
                }
            }
        }
        try {
            if (!restored) refresh() else poll()
            while (true) {
                delay(6_000L)
                poll()
            }
        } finally {
            monitor.cancel()
            if (scanning) cancelScan()
        }
    }

    private fun connect(account: MiSession, home: Long?) {
        session = account
        api = MiDevices(cloud.authorized(account))
        preferred = home
        pendingHome = false
        mutable.value = MiState(connected = true, busy = true)
    }

    fun login() {
        if (task?.isActive == true || access.value != MiAccess.AVAILABLE) return
        scanning = true
        launchWork {
            val account = withContext(Dispatchers.IO) {
                cloud.login { bytes ->
                    val qr = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: throw MiFailure("二维码无法显示，请重新获取")
                    mutable.update { if (isActive) it.copy(qr = qr) else it }
                }
            }
            scanning = false
            mutable.update { it.copy(qr = null) }
            restored = true
            connect(account, null)
            val saved = withContext(Dispatchers.IO) {
                trySaveMiSession { vault.save(account, null, newLogin = true) }
            }
            mutable.update { it.copy(temporary = !saved) }
            reload(justScanned = true)
        }
    }

    fun cancelScan() {
        if (!scanning) return
        scanning = false
        task?.cancel()
        task = null
        mutable.value = MiState()
    }

    fun logout() {
        if (edits.value.isNotEmpty()) return
        launchWork {
            withContext(Dispatchers.IO) { miStorage("清除登录会话") { vault.clear() } }
            display.clear()
            api = null
            session = null
            preferred = null
            mutable.value = MiState()
        }
    }

    fun refresh(home: Home? = null) = launchWork(silent = session != null && home == null && mutable.value.devices.isNotEmpty()) {
        if (!restored) {
            val saved = withContext(Dispatchers.IO) {
                miStorage("读取本机米家会话") { retryMiStorage { vault.load() } }
            }
            restored = true
            if (saved != null) connect(saved.first, saved.second)
        }
        if (edits.value.isEmpty() || home == null) reload(home?.id ?: preferred)
    }

    fun manage(layout: MiLayout) {
        val account = session ?: return
        val data = mutable.value
        display.save(account.user, data.devices, layout)
        mutable.update { it.copy(layout = layout) }
    }

    private suspend fun reload(selection: Long? = preferred, justScanned: Boolean = false) {
        val client = api ?: return
        if (access.value != MiAccess.AVAILABLE) {
            mutable.update { it.copy(stale = true) }
            return
        }
        val start = revision
        val homes = withContext(Dispatchers.IO) { miStep("获取家庭") { client.homes() } }
        val home = homes.find { it.id == selection } ?: homes.firstOrNull()
        if (home == null) {
            mutable.value = MiState(connected = true, temporary = mutable.value.temporary,
                message = "没有找到家庭，请确认米家地区为中国大陆")
            return
        }
        mutable.update { it.copy(homes = homes) }
        val devices = mutableListOf<Device>()
        var missingHomes = 0
        for (source in listOf(home) + homes.filterNot { it.id == home.id }) {
            try {
                devices += withContext(Dispatchers.IO) { miStep("获取设备") { client.devices(source) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is MiFailure && e.expired) throw e
                if (homes.size == 1) throw e
                missingHomes++
            }
        }
        if (missingHomes == homes.size) throw MiFailure("设备列表加载失败，请刷新重试")
        var scenesUnavailable = false
        val scenes = try { withContext(Dispatchers.IO) { client.scenes(home) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is MiFailure && e.expired) throw e
            scenesUnavailable = true
            emptyList()
        }
        var temporary = mutable.value.temporary
        if ((preferred != home.id || pendingHome || temporary) && !(justScanned && temporary)) {
            val saved = withContext(Dispatchers.IO) {
                trySaveMiSession { vault.save(requireNotNull(session), home.id, newLogin = temporary) }
            }
            pendingHome = !saved
            if (saved) temporary = false
        }
        preferred = home.id
        lastFull = now()
        lastRead = lastFull
        val raced = start != revision || edits.value.isNotEmpty()
        val merged = if (!raced) devices else {
            val previous = mutable.value.devices.associateBy { it.cardKey }
            devices.map { current ->
                previous[current.cardKey]?.takeIf { it.type == current.type && it.online == current.online } ?: current
            }
        }
        mutable.value = MiState(true, busy = mutable.value.busy, homes = homes, home = home, devices = merged,
            failures = if (raced) mutable.value.failures else emptyMap(),
            scenes = scenes, scenesUnavailable = scenesUnavailable, updated = stamp(),
            stale = access.value != MiAccess.AVAILABLE, temporary = temporary,
            layout = display.load(requireNotNull(session).user, devices), missingHomes = missingHomes,
            message = if (missingHomes > 0) "有 ${missingHomes} 个家庭的设备加载失败，请刷新重试" else null)
    }

    fun set(device: Device, field: Field, value: Any) {
        if (field !in device.fields || !field.accepts(value)) return
        change(device, mapOf(field to value))
    }

    fun off(device: Device) {
        val changes = device.offFields.associateWith { false }
        if (changes.isNotEmpty()) change(device, changes)
    }

    private fun change(device: Device, changes: Map<Field, Any>) = command(device, changes) { client ->
        val (fresh, matches) = client.setAndRead(device, changes)
        fresh to if (matches) null else "未同步，请刷新"
    }

    fun wash(device: Device, action: WashAction) = command(device, emptyMap()) { client ->
        client.wash(device, action)
        delay(600)
        client.read(listOf(device)).single() to null
    }

    private fun command(device: Device, changes: Map<Field, Any>,
        send: suspend (MiDevices) -> Pair<Device, String?>) {
        val client = api ?: return
        val data = mutable.value
        if (data.busy || data.stale || access.value != MiAccess.AVAILABLE || !device.canControl ||
            device.id in edits.value || device !in data.visibleDevices) return
        revision++
        edits.value += device.id to changes
        mutable.update { it.copy(failures = it.failures - device.id) }
        viewModelScope.launch {
            try {
                val (fresh, hint) = withContext(Dispatchers.IO) { send(client) }
                if (api === client) mutable.update {
                    it.mergeRead(listOf(fresh)).copy(updated = stamp(),
                        failures = if (hint == null) it.failures else it.failures + (device.id to hint))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (api === client) {
                    if (e is MiFailure && e.expired) {
                        task?.cancelAndJoin()
                        expire(e)
                    } else {
                        // Drop only this preview. The next poll reconciles a partial or uncertain write.
                        mutable.update { it.copy(failures = it.failures + (device.id to "未确认，请刷新")) }
                    }
                }
            } finally {
                revision++
                edits.value -= device.id
            }
        }
    }

    private suspend fun expire(e: MiFailure) {
        session = null
        api = null
        preferred = null
        withContext(Dispatchers.IO) { runCatching { vault.clear() } }
        mutable.value = MiState(message = e.hint)
    }

    fun runScene(scene: Scene) = launchWork(write = true) {
        val home = requireNotNull(mutable.value.home)
        check(access.value == MiAccess.AVAILABLE && !mutable.value.stale && scene in mutable.value.scenes)
        withContext(Dispatchers.IO) { requireNotNull(api).run(home, scene) }
        delay(700)
        reload()
        mutable.update { it.copy(message = "已向米家发送场景「${scene.name}」") }
    }

    fun dismiss() { mutable.update { it.copy(message = null) } }

    private fun launchWork(write: Boolean = false, silent: Boolean = false, block: suspend () -> Unit) {
        // Give explicit navigation, logout and scene actions priority over a background refresh.
        val previous = task?.takeIf { it.isActive }
        if (previous != null && (!refreshing || silent)) return
        previous?.cancel()
        refreshing = silent
        backgroundRead?.cancel()
        if (!silent) mutable.update { it.copy(busy = true, message = null) }
        task = viewModelScope.launch {
            try {
                previous?.join()
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is MiFailure && e.expired) {
                    expire(e)
                } else {
                    val hint = when {
                        e is MiFailure -> e.hint
                        write -> "操作结果未知，请刷新设备确认"
                        !restored -> "无法读取本机登录信息，请重新扫码"
                        scanning -> "米家登录未完成，请重新获取二维码"
                        else -> "米家数据处理失败，请刷新重试"
                    }
                    mutable.update { it.copy(message = hint, qr = null, stale = it.connected, restoreFailed = !restored) }
                }
            } finally {
                if (isActive) {
                    scanning = false
                    mutable.update { it.copy(busy = false, qr = null) }
                }
            }
        }
    }

    private fun stamp() = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
}
