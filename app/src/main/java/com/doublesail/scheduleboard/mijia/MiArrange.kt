package com.doublesail.scheduleboard.mijia

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ManageDevices(state: MiState, close: () -> Unit, save: (MiLayout) -> Unit) {
    var draft by remember { mutableStateOf(state.layout) }
    val items = remember { state.layout.sorted(state.devices) }
    AlertDialog(onDismissRequest = close,
        title = { Text("管理设备") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text("勾选要显示的设备，点星号加入跨家庭常用。只影响本机。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                items.groupBy { it.homeId }.values.forEach { group ->
                    if (group.first().homeName.isNotBlank()) {
                        Text(group.first().homeName, Modifier.padding(top = 10.dp),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                    }
                    group.forEach { device ->
                        val key = device.cardKey
                        val visible = key !in draft.hidden
                        val favorite = key in draft.favorites
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).toggleable(visible, role = Role.Checkbox) { checked ->
                                draft = if (checked) draft.copy(hidden = draft.hidden - key)
                                    else draft.copy(hidden = draft.hidden + key, favorites = draft.favorites - key)
                            }.heightIn(min = 48.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(visible, onCheckedChange = null)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(device.name, style = MaterialTheme.typography.titleSmall)
                                    Text(listOf(device.room, device.model, device.status).filter { it.isNotBlank() }.joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    val controls = device.fields.filter { it.writable && it.value != null }.map { it.label } +
                                        device.actions.map { it.label }
                                    if (device.canControl && (device.washer || device.airConditioner || device.outletOnly)) {
                                        Text(controls.distinct().joinToString("、").ifBlank { "暂无可用控制" },
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                            IconToggleButton(favorite, { checked ->
                                draft = if (checked) draft.copy(favorites = draft.favorites + key, hidden = draft.hidden - key)
                                    else draft.copy(favorites = draft.favorites - key)
                            }, Modifier.semantics { contentDescription = (if (favorite) "移出常用" else "加入常用") + device.name }) {
                                Text(if (favorite) "★" else "☆", style = MaterialTheme.typography.headlineMedium)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = { draft = draft.copy(hidden = emptySet()) }) { Text("全选") }
            Button(enabled = !state.busy, onClick = { save(draft) }) { Text("保存") }
        })
}

// Editing deliberately replaces live power and scene controls with inert tiles.
@Composable
internal fun ArrangeDevices(devices: List<Device>, close: () -> Unit, save: (List<String>) -> Unit) {
    val ordered = remember { devices.toMutableStateList() }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    var dragged by remember { mutableStateOf<String?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    val edge = with(LocalDensity.current) { 26.dp.toPx() }
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = close)
    fun itemAt(point: Offset) = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
            point.y >= it.offset.y && point.y < it.offset.y + it.size.height
    }
    fun move() {
        val id = dragged ?: return
        val pos = Offset(pointer.x, pointer.y.coerceIn(0f, (grid.layoutInfo.viewportSize.height - 1).coerceAtLeast(0).toFloat()))
        val target = itemAt(pos) ?: grid.layoutInfo.visibleItemsInfo.lastOrNull()?.takeIf {
            it.index == ordered.lastIndex && pos.y >= it.offset.y && pos.x > it.offset.x
        } ?: return
        val from = ordered.indexOfFirst { it.cardKey == id }
        if (from >= 0 && target.index in ordered.indices && from != target.index) {
            ordered.add(target.index, ordered.removeAt(from))
        }
    }
    LaunchedEffect(dragged) {
        if (dragged == null) return@LaunchedEffect
        while (true) {
            delay(16L)
            val height = grid.layoutInfo.viewportSize.height
            val speed = when {
                pointer.y < edge -> -edge / 5f
                pointer.y > height - edge -> edge / 5f
                else -> 0f
            }
            if (speed != 0f && grid.scrollBy(speed) != 0f) move()
        }
    }
    Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("拖动排序", style = MaterialTheme.typography.titleLarge)
                Text("拖至边缘滚动", Modifier.weight(1f).padding(start = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (grid.canScrollBackward || grid.canScrollForward) {
                    for (backward in listOf(true, false)) {
                        val label = if (backward) "向上翻页" else "向下翻页"
                        IconButton(
                            enabled = dragged == null && (if (backward) grid.canScrollBackward else grid.canScrollForward),
                            onClick = { scope.launch {
                                grid.animateScrollBy(grid.layoutInfo.viewportSize.height * if (backward) -.8f else .8f)
                            } },
                            modifier = Modifier.semantics { contentDescription = label }
                        ) { Text(if (backward) "↑" else "↓", style = MaterialTheme.typography.titleLarge) }
                    }
                }
                TextButton(onClick = close) { Text("取消") }
                Button(onClick = { save(ordered.map { it.cardKey }) }) { Text("保存") }
            }
            LazyVerticalGrid(columns = GridCells.Adaptive(176.dp), state = grid,
                modifier = Modifier.fillMaxSize().pointerInput(grid) {
                    detectDragGestures(
                        onDragStart = { point ->
                            itemAt(point)?.let {
                                dragged = it.key as String
                                pointer = point
                                grab = point - Offset(it.offset.x.toFloat(), it.offset.y.toFloat())
                            }
                        },
                        onDragCancel = { dragged = null }, onDragEnd = { dragged = null }
                    ) { change, _ ->
                        if (dragged != null) {
                            change.consume()
                            pointer = change.position
                            move()
                        }
                    }
                }, userScrollEnabled = false,
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 12.dp)) {
                itemsIndexed(ordered, key = { _, device -> device.cardKey }) { index, device ->
                    val moving = device.cardKey == dragged
                    val placement = if (moving) Modifier.zIndex(1f).graphicsLayer {
                        val pos = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == device.cardKey }?.offset
                        if (pos != null) {
                            translationX = pointer.x - grab.x - pos.x
                            translationY = pointer.y - grab.y - pos.y
                        }
                        scaleX = 1.03f
                        scaleY = 1.03f
                    } else Modifier.animateItem()
                    Card(placement.fillMaxWidth().height(92.dp), shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = if (moving) colors.primaryContainer else colors.secondaryContainer)) {
                        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                                Text("⠿", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            Text(device.location, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
