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
    val temporary: Boolean = false, val restoreFailed: Boolean = false
) {
    val visibleDevices get() = layout.sorted(devices).filterNot { it.cardKey in layout.hidden }
    val homeDevices get() = visibleDevices.filter { it.homeId == null || it.homeId == home?.id }
    val favorites get() = visibleDevices.filter { it.cardKey in layout.favorites }.distinctBy { it.id }
}

internal class MiViewModel(application: Application) : AndroidViewModel(application) {
    private val vault = MiVault(application)
    private val display = MiDisplay(application)
    private val cloud = MiCloud()
    private val mutable = MutableStateFlow(MiState())
    private val access = MutableStateFlow(MiAccess.AVAILABLE)
    val state = combine(mutable, access) { data, network -> data.withAccess(network) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MiState())
    private var session: MiSession? = null
    private var api: MiDevices? = null
    private var task: Job? = null
    private var scanning = false
    private var restored = false
    private var preferred: Long? = null
    private var pendingHome = false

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
            if (!restored || session != null) refresh()
            while (true) {
                delay(45_000L)
                if (session != null) refresh()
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
        if (task?.isActive == true) return
        launchWork {
            withContext(Dispatchers.IO) { miStorage("清除登录会话") { vault.clear() } }
            display.clear()
            api = null
            session = null
            preferred = null
            mutable.value = MiState()
        }
    }

    fun refresh(home: Home? = null) = launchWork {
        if (!restored) {
            val saved = withContext(Dispatchers.IO) {
                miStorage("读取本机米家会话") { retryMiStorage { vault.load() } }
            }
            restored = true
            if (saved != null) connect(saved.first, saved.second)
        }
        reload(home?.id ?: preferred)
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
        mutable.value = MiState(true, busy = true, homes = homes, home = home, devices = devices,
            scenes = scenes, scenesUnavailable = scenesUnavailable, updated = stamp(),
            stale = access.value != MiAccess.AVAILABLE, temporary = temporary,
            layout = display.load(requireNotNull(session).user, devices), missingHomes = missingHomes,
            message = if (missingHomes > 0) "有 ${missingHomes} 个家庭的设备加载失败，请刷新重试" else null)
    }

    fun set(device: Device, field: Field, value: Any) = launchWork(write = true) {
        val client = requireNotNull(api)
        check(access.value == MiAccess.AVAILABLE && !mutable.value.stale && device in mutable.value.visibleDevices)
        val (fresh, matches) = withContext(Dispatchers.IO) { client.setAndRead(device, field, value) }
        mutable.update { old -> old.copy(devices = old.devices.map { other ->
            when {
                other.cardKey == device.cardKey -> fresh
                other.id != device.id -> other
                else -> other.copy(fields = other.fields.map { f ->
                    f.copy(value = fresh.fields.find { it.siid == f.siid && it.piid == f.piid }?.value)
                })
            }
        },
            updated = stamp(), message = if (matches) null else "已发送，设备尚未同步，请刷新确认") }
    }

    fun wash(device: Device, action: WashAction) = launchWork(write = true) {
        val client = requireNotNull(api)
        check(access.value == MiAccess.AVAILABLE && !mutable.value.stale && device in mutable.value.visibleDevices)
        withContext(Dispatchers.IO) { client.wash(device, action) }
        delay(1000)
        val fresh = withContext(Dispatchers.IO) { client.read(listOf(device)).single() }
        mutable.update { old -> old.copy(devices = old.devices.map { if (it.cardKey == fresh.cardKey) fresh else it },
            updated = stamp(), message = "已发送「${action.label}」，请核对设备状态") }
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

    private fun launchWork(write: Boolean = false, block: suspend () -> Unit) {
        if (task?.isActive == true) return
        mutable.update { it.copy(busy = true, message = null) }
        task = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is MiFailure && e.expired) {
                    session = null
                    api = null
                    preferred = null
                    withContext(Dispatchers.IO) { runCatching { vault.clear() } }
                    mutable.value = MiState(message = e.hint)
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
