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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.doublesail.scheduleboard.ui.LocalBoardIdle
import com.doublesail.scheduleboard.ui.PauseAutoReturn
import com.doublesail.scheduleboard.ui.trackTouches
import androidx.compose.ui.draw.drawBehind
import kotlin.math.round

@Composable
internal fun MiPage(active: Boolean, onBack: () -> Unit) {
    val application = LocalContext.current.applicationContext as android.app.Application
    val model = viewModel { MiViewModel(application) }
    val owner = LocalLifecycleOwner.current
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(active, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (active) model.visible() else model.standby()
        }
    }
    MiPanel(state, onBack, model::login, model::cancelScan, model::logout, model::refresh,
        model::set, model::runScene, model::dismiss, active, model::manage, model::wash, model::off)
}

@Composable
internal fun MiPanel(state: MiState, onBack: () -> Unit, login: () -> Unit = {}, cancel: () -> Unit = {},
    logout: () -> Unit = {}, refresh: (Home?) -> Unit = {}, write: (Device, Field, Any) -> Unit = { _, _, _ -> },
    run: (Scene) -> Unit = {}, dismiss: () -> Unit = {}, active: Boolean = true,
    manage: (MiLayout) -> Unit = {}, wash: (Device, WashAction) -> Unit = { _, _ -> },
    off: (Device) -> Unit = { device -> device.offFields.forEach { write(device, it, false) } }) {
    var menu by remember { mutableStateOf(false) }
    var managing by remember(state.home?.id) { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var selected by remember(state.home) { mutableStateOf<String?>(null) }
    var selectedScene by remember(state.home) { mutableStateOf<Scene?>(null) }
    var room by remember(state.home) { mutableStateOf("") }
    var showScenes by remember(state.home) { mutableStateOf(false) }
    var sorting by remember(state.connected) { mutableStateOf(false) }
    var favoriteTab by remember(state.connected) { mutableStateOf<Boolean?>(null) }
    val changing = state.pending.isNotEmpty()
    PauseAutoReturn(active && (sorting || managing || menu || confirmExit || selectedScene != null ||
        (!state.connected && state.busy)))
    val favorites = remember(state.devices, state.layout) { state.favorites }
    val starred = !showScenes && (favoriteTab ?: favorites.isNotEmpty())
    val visible = if (starred) favorites else remember(state.devices, state.layout, state.home?.id) { state.homeDevices }
    val rooms = visible.map { it.room }.filter { it.isNotBlank() }.distinct()
    val devices = visible.filter { starred || room !in rooms || it.room == room }
    val enabled = !state.busy && !state.stale && state.networkWarning == null
    val message = state.networkWarning ?: state.message
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(active) {
        if (!active) { menu = false; managing = false; sorting = false; confirmExit = false; selected = null; selectedScene = null }
    }

    if (sorting && devices.isNotEmpty() && active) {
        ArrangeDevices(devices, close = { sorting = false }) { ordered ->
            manage(state.layout.arrange(state.layout.sorted(state.devices).map { it.cardKey }, ordered))
            sorting = false
        }
        return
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
                            Text((if (starred) "跨家庭" else state.home?.name ?: "家庭") + " ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            state.homes.forEach { home ->
                                DropdownMenuItem(text = { Text(home.name) }, enabled = !changing && !state.busy && state.networkWarning == null,
                                    onClick = { menu = false; favoriteTab = false; showScenes = false; room = ""; refresh(home) })
                            }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("退出米家", color = colors.error) },
                                enabled = !changing && !state.busy, onClick = { menu = false; confirmExit = true })
                        }
                    }
                    if (state.devices.isNotEmpty()) {
                        if (devices.size > 1 && !showScenes) TextButton(onClick = { sorting = true }) { Text("排序") }
                        TextButton(onClick = { managing = true }) { Text("管理设备") }
                    }
                    Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
                        if (state.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text(if (state.stale) "上次状态" else state.updated, style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant)
                    }
                    TextButton(onClick = { refresh(null) }, enabled = !state.busy && state.networkWarning == null) { Text("刷新") }
                } else Spacer(Modifier.weight(1f))
                TextButton(onClick = onBack) { Text("返回日程") }
            }
            if (!state.connected) {
                ConnectPanel(state, login, cancel) { refresh(null) }
            } else {
                if (state.temporary) Text("临时登录 · 系统未能加密保存，重启应用后可能需重新扫码。",
                    style = MaterialTheme.typography.bodySmall, color = colors.error)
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
                    FilterChip(starred, { favoriteTab = true; showScenes = false }, label = { Text("常用") })
                    FilterChip(!starred && !showScenes && room !in rooms, { favoriteTab = false; room = ""; showScenes = false }, label = { Text("全屋") })
                    if (!starred) rooms.forEach { r ->
                        FilterChip(!showScenes && room == r, { favoriteTab = false; room = r; showScenes = false }, label = { Text(r) })
                    }
                    FilterChip(showScenes, { showScenes = true }, label = { Text("场景") })
                    if (!showScenes && !starred) {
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
                            starred -> "点击「管理设备」，把不同家庭和房间的设备加入常用"
                            state.devices.any { it.homeId == null || it.homeId == state.home?.id } -> "设备已全部隐藏，点击「管理设备」恢复"
                            else -> "没有可显示的设备，请检查家庭或刷新"
                        }, color = colors.onSurfaceVariant)
                    }
                } else key(state.home?.id, room, showScenes, starred) {
                    val grid = rememberLazyGridState()
                    val scrollable by remember(grid) { derivedStateOf { grid.canScrollBackward || grid.canScrollForward } }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        // Fit two rows even with a session warning or an inset navigation bar.
                        val tileHeight = ((maxHeight - 23.dp) / 2).coerceIn(96.dp, 112.dp)
                        LazyVerticalGrid(columns = GridCells.Adaptive(176.dp), modifier = Modifier.fillMaxSize(),
                            state = grid, userScrollEnabled = scrollable, overscrollEffect = null,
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
                            } else items(devices, key = { it.cardKey }) { device ->
                                DeviceTile(device, enabled, { selected = device.cardKey }, write, starred, off,
                                    device.id in state.pending, state.failures[device.id], tileHeight)
                            }
                        }
                    }
                }
            }
        }
    }
    if (!active) return
    if (managing && state.home != null) ManageDevices(state, { managing = false }) {
        manage(it)
        if (it.favorites != state.layout.favorites) {
            favoriteTab = it.favorites.isNotEmpty()
            showScenes = false
        }
        managing = false
    }
    visible.find { it.cardKey == selected }?.let { device ->
        DeviceDetails(device, enabled && device.canControl && device.id !in state.pending, state.failures[device.id] ?: message, { selected = null }, write, wash)
    }
    selectedScene?.let { scene ->
        AlertDialog(onDismissRequest = { selectedScene = null }, title = { Text("执行「${scene.name}」？") },
            text = { Text("将运行「${state.home?.name}」中设置的全部场景动作。") },
            confirmButton = { TextButton(enabled = enabled && !changing && scene in state.scenes,
                onClick = { selectedScene = null; run(scene) }) { Text("执行") } },
            dismissButton = { TextButton(onClick = { selectedScene = null }) { Text("取消") } })
    }
    if (confirmExit) AlertDialog(onDismissRequest = { confirmExit = false }, title = { Text("退出米家？") },
        text = { Text("清除这台日程牌上的米家登录信息。再次使用时需要扫码。") },
        confirmButton = { TextButton(enabled = !changing && !state.busy, onClick = { confirmExit = false; logout() }) { Text("退出") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("取消") } })
}

@Composable
private fun ConnectPanel(state: MiState, login: () -> Unit, cancel: () -> Unit, retry: () -> Unit) {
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
            if (!state.busy) Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = login, enabled = state.networkWarning == null) {
                    Text(if (state.message == null || state.restoreFailed) "获取登录二维码" else "重新获取二维码")
                }
                if (state.restoreFailed) TextButton(onClick = retry) { Text("重试读取") }
            }
            else if (state.qr != null) OutlinedButton(onClick = cancel) { Text("取消扫码") }
        }
    }
}

@Composable
private fun DeviceTile(device: Device, available: Boolean, open: () -> Unit, write: (Device, Field, Any) -> Unit,
    showHome: Boolean, off: (Device) -> Unit, pending: Boolean, failure: String?, tileHeight: Dp) {
    val enabled = available && !pending
    val field = remember(device, enabled) { if (enabled) device.adjustment() else null }
    var preview by remember(device.cardKey) { mutableStateOf<Adjustment?>(null) }
    val current by rememberUpdatedState(device)
    val send by rememberUpdatedState(write)
    val longPress: (() -> Unit)? = if (enabled && device.offFields.isNotEmpty()) {
        { off(current) }
    } else null
    val colors = MaterialTheme.colorScheme
    val power = device.quickPower
    val on = device.lit
    val icon = if (on) colors.onPrimaryContainer else colors.onSurfaceVariant
    Card(modifier = Modifier.adjustOnDrag(device.cardKey, field, { preview = it }) { target ->
        if (field != null) send(current, field, target)
    }, shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = if (on) colors.primaryContainer else colors.surface)) {
        Column(Modifier.fillMaxWidth().height(tileHeight)
            .combinedClickable(onClick = open, onLongClick = longPress,
                onLongClickLabel = if (longPress == null) null else if (device.isMultiSwitch) "关闭全部分路" else "关机")
            .drawBehind {
                val drag = preview ?: return@drawBehind
                drawRect(Color.Black.copy(alpha = .19f), size = Size(size.width * drag.fraction, size.height))
                if (drag.steps > 1) for (i in 1 until drag.steps) {
                    val x = size.width * i / drag.steps
                    drawLine(icon.copy(alpha = .22f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
            }.padding(start = 14.dp, end = 8.dp, top = 2.dp, bottom = (tileHeight - 94.dp).coerceIn(2.dp, 10.dp))) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    if (pending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Glyph(device.type.split(':').getOrNull(3) ?: device.model, icon)
                }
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
                } else if (!device.washer && device.isMultiSwitch && device.powers.size == 2 && device.online) {
                    device.powers.forEachIndexed { index, field ->
                        val value = field.value as? Boolean
                        val action = when (value) { true -> "关闭"; false -> "开启"; null -> "状态未知" }
                        FilledIconToggleButton(
                            checked = value == true,
                            enabled = enabled && value != null,
                            onCheckedChange = { write(device, field, it) },
                            modifier = Modifier.semantics { contentDescription = "$action${device.name} · ${field.label}" },
                            colors = IconButtonDefaults.filledIconToggleButtonColors(
                                containerColor = lerp(colors.surface, colors.onSurfaceVariant, .11f),
                                contentColor = colors.onSurface, checkedContainerColor = colors.primary,
                                checkedContentColor = colors.onPrimary)
                        ) {
                            Text(if (value == null) "–" else (index + 1).toString(), fontWeight = FontWeight.Bold)
                        }
                    }
                } else if (device.powers.size > 1 && device.online) Text("分路", style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(end = 8.dp), color = icon)
            }
            Spacer(Modifier.weight(1f))
            Text(device.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val adjustment = preview
            val subtitle = when {
                adjustment != null && field != null -> field.label + "  " + field.formatted(adjustment.value)
                failure != null -> failure
                else -> listOf(if (showHome) device.location else device.room, device.status)
                    .filter { it.isNotBlank() }.joinToString(" · ")
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = if (failure != null && adjustment == null) colors.error else icon,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DeviceDetails(device: Device, enabled: Boolean, message: String?, close: () -> Unit,
    write: (Device, Field, Any) -> Unit, wash: (Device, WashAction) -> Unit) {
    val idle = LocalBoardIdle.current
    var pending by remember(device.cardKey) { mutableStateOf<WashAction?>(null) }
    PauseAutoReturn(pending != null)
    pending?.let { action ->
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("确认${action.label}？") },
            text = { Text(listOf(device.location, device.name).filter { it.isNotBlank() }.joinToString(" · ") +
                "\n请确认所选设备、洗涤程序和机门状态，部分机型还需要在机身开启远程控制。") },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
            confirmButton = {
                Button(enabled = enabled && action in device.actions, onClick = {
                    pending = null
                    wash(device, action)
                }) { Text("确认执行") }
            })
        return
    }
    AlertDialog(modifier = Modifier.trackTouches(idle), onDismissRequest = close, title = { Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(listOf(device.location, device.model).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall)
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!device.online) Text("设备离线")
                else if (device.specUnavailable) Text("设备规格暂时无法加载，请稍后刷新。")
                else if (device.fields.isEmpty() && device.actions.isEmpty()) Text("此设备暂未提供兼容的控制项。可在米家 App 中创建手动场景。")
                else if (device.outletOnly) Text("电源开关控制插座供电，无法调节所接电器的温度或模式。",
                    style = MaterialTheme.typography.bodySmall)
                else if (device.fields.none { it.writable } && device.actions.isEmpty())
                    Text("当前仅支持查看状态。", style = MaterialTheme.typography.bodySmall)
                if (device.online && device.washer) {
                    Text(when {
                        device.remoteBlock != null -> "${device.remoteBlock}，请在机身确认后刷新。"
                        device.actions.isEmpty() -> "此机型未提供兼容的远程洗涤动作。"
                        device.fields.any { it.name == "remote-controllable" } -> "远程控制已开启，按当前程序操作。"
                        else -> "按当前程序操作。部分机型需先在机身授权远程控制。"
                    }, style = MaterialTheme.typography.bodySmall)
                    if (device.actions.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        device.actions.forEach { action ->
                            FilledTonalButton(onClick = { pending = action }, enabled = enabled) { Text(action.label) }
                        }
                    }
                }
                if (device.online) device.fields.forEach { field ->
                    key(field.siid, field.piid) {
                        val v = field.value
                        when {
                            !field.writable || v == null -> Row(Modifier.fillMaxWidth()) {
                                Text(field.label, Modifier.weight(1f))
                                Text(field.formatted())
                            }
                            field.name == "on" && v is Boolean -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(field.label, Modifier.weight(1f))
                                Switch(v, { write(device, field, it) }, enabled = enabled,
                                    modifier = Modifier.semantics { contentDescription = field.label })
                            }
                            v is Number && field.options.isNotEmpty() -> {
                                Text(field.label)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    field.options.forEach { (id, name) ->
                                        FilterChip(v.toInt() == id, { if (!field.matches(id)) write(device, field, id) },
                                            { Text(name) }, enabled = enabled)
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
            "air-condition" in kind || "acpartner" in kind -> {
                box(2f, 4f, 20f, 11f)
                line(5f, 12f, 19f, 12f)
                for (i in 0..2) line(7f + i*5f, 18f, 6f + i*5f, 20f)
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
