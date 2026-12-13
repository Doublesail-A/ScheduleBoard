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
    val scenesUnavailable: Boolean = false, val networkWarning: String? = null
)

internal class MiViewModel(application: Application) : AndroidViewModel(application) {
    private val vault = MiVault(application)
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
            if (!restored) {
                launchWork {
                    val saved = withContext(Dispatchers.IO) { miStorage("读取本机米家会话") { vault.load() } }
                    restored = true
                    if (saved != null) {
                        connect(saved.first, saved.second)
                        reload()
                    }
                }
            } else if (session != null) refresh()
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
            withContext(Dispatchers.IO) { miStorage("保存登录会话") { vault.save(account, null) } }
            restored = true
            connect(account, null)
            reload()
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
            api = null
            session = null
            preferred = null
            mutable.value = MiState()
        }
    }

    fun refresh(home: Home? = null) = launchWork {
        reload(home?.id ?: preferred)
    }

    private suspend fun reload(selection: Long? = preferred) {
        val client = api ?: return
        if (access.value != MiAccess.AVAILABLE) {
            mutable.update { it.copy(stale = true) }
            return
        }
        val homes = withContext(Dispatchers.IO) { miStep("获取家庭") { client.homes() } }
        val home = homes.find { it.id == selection } ?: homes.firstOrNull()
        if (home == null) {
            mutable.value = MiState(connected = true, message = "没有找到家庭，请确认米家地区为中国大陆")
            return
        }
        mutable.update { it.copy(homes = homes) }
        val devices = withContext(Dispatchers.IO) { miStep("获取设备") { client.devices(home) } }
        var scenesUnavailable = false
        val scenes = try { withContext(Dispatchers.IO) { client.scenes(home) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is MiFailure && e.expired) throw e
            scenesUnavailable = true
            emptyList()
        }
        if (preferred != home.id) withContext(Dispatchers.IO) {
            miStorage("保存家庭选择") { vault.save(requireNotNull(session), home.id) }
        }
        preferred = home.id
        mutable.value = MiState(true, busy = true, homes = homes, home = home, devices = devices,
            scenes = scenes, scenesUnavailable = scenesUnavailable, updated = stamp(),
            stale = access.value != MiAccess.AVAILABLE)
    }

    fun set(device: Device, field: Field, value: Any) = launchWork(write = true) {
        val client = requireNotNull(api)
        check(access.value == MiAccess.AVAILABLE && !mutable.value.stale && device in mutable.value.devices)
        withContext(Dispatchers.IO) { client.set(device, field, value) }
        delay(450)
        val fresh = withContext(Dispatchers.IO) { client.read(listOf(device)).single() }
        val actual = fresh.fields.find { it.key(fresh.id) == field.key(device.id) }?.value
        val matches = if (value is Number && actual is Number) value.toDouble() == actual.toDouble() else value == actual
        mutable.update { old -> old.copy(devices = old.devices.map { if (it.id == device.id) fresh else it },
            updated = stamp(), message = if (matches) null else "已发送，设备尚未同步，请刷新确认") }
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
                    mutable.update { it.copy(message = hint, qr = null, stale = it.connected) }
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
