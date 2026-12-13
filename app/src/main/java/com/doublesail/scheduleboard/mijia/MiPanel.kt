package com.doublesail.scheduleboard.mijia

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.round

@Composable
internal fun MiPage(active: Boolean, onBack: () -> Unit) {
    val application = LocalContext.current.applicationContext as android.app.Application
    val model = viewModel { MiViewModel(application) }
    val owner = LocalLifecycleOwner.current
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(active, owner) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.visible() }
    }
    MiPanel(state, onBack, model::login, model::cancelScan, model::logout, model::refresh,
        model::set, model::runScene, model::dismiss, active)
}

@Composable
internal fun MiPanel(state: MiState, onBack: () -> Unit, login: () -> Unit = {}, cancel: () -> Unit = {},
    logout: () -> Unit = {}, refresh: (Home?) -> Unit = {}, write: (Device, Field, Any) -> Unit = { _, _, _ -> },
    run: (Scene) -> Unit = {}, dismiss: () -> Unit = {}, active: Boolean = true) {
    var menu by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var selected by remember(state.home) { mutableStateOf<String?>(null) }
    var selectedScene by remember(state.home) { mutableStateOf<Scene?>(null) }
    var room by remember(state.home) { mutableStateOf("") }
    var showScenes by remember(state.home) { mutableStateOf(false) }
    val rooms = state.devices.map { it.room }.filter { it.isNotBlank() }.distinct()
    val devices = state.devices.filter { room !in rooms || it.room == room }
    val enabled = !state.busy && !state.stale && state.networkWarning == null
    val message = state.networkWarning ?: state.message
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(active) {
        if (!active) { menu = false; confirmExit = false; selected = null; selectedScene = null }
    }

    Surface(Modifier.fillMaxSize(), color = lerp(colors.surface, colors.secondaryContainer, .28f),
        contentColor = colors.onSurface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("米家", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if (state.connected) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        TextButton(onClick = { menu = true }) {
                            Text((state.home?.name ?: "家庭") + " ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            state.homes.forEach { home ->
                                DropdownMenuItem(text = { Text(home.name) }, enabled = !state.busy && state.networkWarning == null,
                                    onClick = { menu = false; refresh(home) })
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("退出米家", color = colors.error) },
                                enabled = !state.busy, onClick = { menu = false; confirmExit = true })
                        }
                    }
                    if (state.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text(if (state.stale) "上次状态" else state.updated, style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant)
                    TextButton(onClick = { refresh(null) }, enabled = !state.busy && state.networkWarning == null) { Text("刷新") }
                } else Spacer(Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("返回日程") }
            }
            if (!state.connected) {
                ConnectPanel(state, login, cancel)
            } else {
                message?.let { hint ->
                    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(
                        if (state.stale) colors.errorContainer else colors.secondaryContainer)
                        .clickable(enabled = state.networkWarning == null, onClick = dismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(hint, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.stale) colors.onErrorContainer else colors.onSecondaryContainer)
                        if (state.networkWarning == null) Text("×")
                    }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(!showScenes && room !in rooms, { room = ""; showScenes = false }, label = { Text("全屋") })
                    rooms.forEach { r ->
                        FilterChip(!showScenes && room == r, { room = r; showScenes = false }, label = { Text(r) })
                    }
                    FilterChip(showScenes, { showScenes = true }, label = { Text("场景") })
                    if (!showScenes) {
                        val metrics = devices.filter { it.online }.flatMap { it.fields }.filter { it.value != null }
                        listOf("temperature", "relative-humidity", "pm2.5-density").forEach { name ->
                            metrics.firstOrNull { it.name == name }?.let {
                                Text("${it.label} ${it.formatted()}", style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
                val empty = if (showScenes) state.scenes.isEmpty() else devices.isEmpty()
                if (empty) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (state.busy) CircularProgressIndicator()
                        else Text(when {
                            state.networkWarning != null -> "联网恢复后将自动刷新"
                            showScenes && state.scenesUnavailable -> "场景加载失败，请刷新重试"
                            showScenes -> "在米家 App 创建手动场景后，点击刷新"
                            else -> "没有可显示的设备，请检查家庭或刷新"
                        }, color = colors.onSurfaceVariant)
                    }
                } else key(state.home?.id, room, showScenes) {
                    LazyVerticalGrid(columns = GridCells.Adaptive(176.dp), modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp)) {
                        if (showScenes) items(state.scenes, key = { it.id }) { scene ->
                            Card(onClick = { selectedScene = scene }, enabled = enabled,
                                colors = CardDefaults.cardColors(containerColor = colors.tertiaryContainer),
                                shape = RoundedCornerShape(20.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                    Glyph("scene", colors.onTertiaryContainer)
                                    Spacer(Modifier.height(12.dp))
                                    Text(scene.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else items(devices, key = { it.id }) { device ->
                            DeviceTile(device, enabled, { selected = device.id }, write)
                        }
                    }
                }
            }
        }
    }
    if (!active) return
    state.devices.find { it.id == selected }?.let { device ->
        DeviceDetails(device, enabled && device.online, message, { selected = null }, write)
    }
    selectedScene?.let { scene ->
        AlertDialog(onDismissRequest = { selectedScene = null }, title = { Text("执行「${scene.name}」？") },
            text = { Text("将运行「${state.home?.name}」中设置的全部场景动作。") },
            confirmButton = { TextButton(enabled = enabled && scene in state.scenes,
                onClick = { selectedScene = null; run(scene) }) { Text("执行") } },
            dismissButton = { TextButton(onClick = { selectedScene = null }) { Text("取消") } })
    }
    if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false }, title = { Text("退出米家？") },
        text = { Text("清除这台日程牌上的米家登录信息。再次使用时需要扫码。") },
        confirmButton = { TextButton(enabled = !state.busy, onClick = { confirmExit = false; logout() }) { Text("退出") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("取消") } })
}

@Composable
private fun ConnectPanel(state: MiState, login: () -> Unit, cancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        Box(Modifier.weight(.9f).fillMaxHeight().padding(vertical = 8.dp)
            .clip(RoundedCornerShape(28.dp)).background(if (state.qr == null) colors.primaryContainer else Color.White),
            contentAlignment = Alignment.Center) {
            if (state.qr != null) Image(state.qr.asImageBitmap(), "米家登录二维码",
                Modifier.fillMaxSize().padding(12.dp), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
            else if (state.busy) CircularProgressIndicator()
            else Glyph("home", colors.onPrimaryContainer, Modifier.size(108.dp))
        }
        Column(Modifier.weight(1.15f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (state.qr == null) "连接你的米家" else "用米家 App 扫码",
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(if (state.qr == null) "连接后可查看房间和设备，控制灯光、插座与净化器，运行手动场景。"
                else "在另一台手机打开米家，点击「＋」里的扫一扫，扫描左侧二维码并确认登录。",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Text("中国大陆地区 · 非官方接入\n会话加密保存在本机。此屏幕的使用者可操作设备。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            (state.networkWarning ?: state.message)?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            if (!state.busy) Button(onClick = login, enabled = state.networkWarning == null) {
                Text(if (state.message == null) "获取登录二维码" else "重新获取二维码")
            }
            else if (state.qr != null) OutlinedButton(onClick = cancel) { Text("取消扫码") }
        }
    }
}

@Composable
private fun DeviceTile(device: Device, enabled: Boolean, open: () -> Unit, write: (Device, Field, Any) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val power = device.quickPower
    val on = device.online && device.powers.any { it.value == true }
    val icon = if (on) colors.onPrimaryContainer else colors.onSurfaceVariant
    Card(onClick = open, shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = if (on) colors.primaryContainer else colors.surface)) {
        Column(Modifier.fillMaxWidth().height(112.dp).padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 10.dp)) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(device.type.split(':').getOrNull(3) ?: device.model, icon)
                Spacer(Modifier.weight(1f))
                if (power != null) {
                    val action = if (on) "关闭" else "开启"
                    IconButton(onClick = { write(device, power, !on) }, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = action + device.name }) {
                        Box(Modifier.size(36.dp).background(if (on) colors.primary else lerp(colors.surface, icon, .1f), CircleShape),
                            contentAlignment = Alignment.Center) {
                            Glyph("power", if (on) colors.onPrimary else colors.onSurfaceVariant, Modifier.size(20.dp))
                        }
                    }
                } else if (device.powers.size > 1) Text("分路", style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(end = 8.dp), color = icon)
            }
            Spacer(Modifier.weight(1f))
            Text(device.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(device.room, device.status).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = icon, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DeviceDetails(device: Device, enabled: Boolean, message: String?, close: () -> Unit,
    write: (Device, Field, Any) -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(listOf(device.room, device.model).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!device.online) Text("设备离线")
                else if (device.specUnavailable) Text("设备规格暂时无法加载，请稍后刷新。")
                else if (device.fields.isEmpty()) Text("此设备暂未提供兼容的控制项。可在米家 App 中创建手动场景。")
                else device.fields.forEach { field ->
                    key(field.siid, field.piid) {
                        val v = field.value
                        when {
                            !field.writable || v == null -> Row(Modifier.fillMaxWidth()) {
                                Text(field.label, Modifier.weight(1f)); Text(field.formatted())
                            }
                            v is Boolean -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(field.label, Modifier.weight(1f))
                                Switch(v, { write(device, field, it) }, enabled = enabled,
                                    modifier = Modifier.semantics { contentDescription = field.label })
                            }
                            v is Number && field.options.isNotEmpty() -> {
                                Text(field.label)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    field.options.forEach { (id, name) ->
                                        FilterChip(v.toInt() == id, { write(device, field, id) }, { Text(name) }, enabled = enabled)
                                    }
                                }
                            }
                            v is Number && field.range.size == 3 -> {
                                val (min, max, step) = field.range
                                var draft by remember(v, enabled) { mutableDoubleStateOf(v.toDouble()) }
                                Text(field.label + "   " + field.formatted(draft))
                                Slider(draft.toFloat(), onValueChange = { pos ->
                                    draft = (min + round((pos - min) / step) * step).coerceIn(min, max)
                                }, valueRange = min.toFloat()..max.toFloat(), enabled = enabled,
                                    onValueChangeFinished = {
                                        val target = if (field.integral) draft.toInt() else draft
                                        if (field.accepts(target) && draft != v.toDouble()) write(device, field, target)
                                    })
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}

@Composable
private fun Glyph(kind: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(28.dp)) {
        val u = size.minDimension / 24f
        val stroke = Stroke(1.8f * u, cap = StrokeCap.Round)
        fun line(x: Float, y: Float, a: Float, b: Float) =
            drawLine(color, Offset(x * u, y * u), Offset(a * u, b * u), 1.8f * u, StrokeCap.Round)
        fun box(x: Float, y: Float, w: Float, h: Float) =
            drawRoundRect(color, Offset(x*u, y*u), Size(w*u, h*u), CornerRadius(2*u), style = stroke)
        when {
            kind == "home" -> {
                line(2f, 11f, 12f, 3f); line(12f, 3f, 22f, 11f)
                line(5f, 9f, 5f, 20f); line(19f, 9f, 19f, 20f); line(5f, 20f, 19f, 20f)
                drawCircle(color, 2.4f * u, Offset(12*u, 13*u), style = stroke)
            }
            kind == "power" -> {
                drawArc(color, -55f, 290f, false, Offset(3*u, 3*u), Size(18*u, 18*u), style = stroke)
                line(12f, 2f, 12f, 11f)
            }
            "light" in kind || "lamp" in kind -> {
                drawArc(color, 130f, 280f, false, Offset(5*u, 2*u), Size(14*u, 14*u), style = stroke)
                line(7.5f, 14.5f, 9f, 18f); line(16.5f, 14.5f, 15f, 18f)
                line(9f, 18f, 15f, 18f); line(10f, 21f, 14f, 21f)
            }
            "outlet" in kind || "plug" in kind -> {
                box(3f, 3f, 18f, 18f); line(8f, 8f, 8f, 11f); line(16f, 8f, 16f, 11f); line(12f, 14f, 12f, 17f)
            }
            "switch" in kind -> { box(3f, 3f, 18f, 18f); line(12f, 3f, 12f, 21f); line(6f, 16f, 9f, 16f); line(15f, 16f, 18f, 16f) }
            "washer" in kind -> { box(4f, 2f, 16f, 20f); drawCircle(color, 5*u, Offset(12*u, 13*u), style = stroke); line(7f, 5f, 9f, 5f) }
            "purifier" in kind -> { box(5f, 2f, 14f, 20f); drawCircle(color, 2*u, Offset(12*u, 7*u), style = stroke)
                for (i in 0..2) line(8f, 13f + 2*i, 16f, 13f + 2*i) }
            "fan" in kind -> { repeat(3) { rotate(it * 120f) { drawOval(color, Offset(9*u, 2*u), Size(6*u, 9*u)) } } }
            kind == "scene" -> { line(6f, 4f, 19f, 12f); line(19f, 12f, 6f, 20f); line(6f, 20f, 6f, 4f) }
            else -> { box(5f, 2f, 14f, 20f); line(10f, 18f, 14f, 18f) }
        }
    }
}
