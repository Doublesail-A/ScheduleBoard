package com.doublesail.scheduleboard.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class BoardIdle {
    var fingers by mutableIntStateOf(0)
    var pauses by mutableIntStateOf(0)
    var sequence by mutableIntStateOf(0)
}

internal val LocalBoardIdle = staticCompositionLocalOf<BoardIdle?> { null }

@Composable
internal fun PauseAutoReturn(paused: Boolean) {
    val idle = LocalBoardIdle.current ?: return
    if (paused) DisposableEffect(idle) {
        idle.pauses++
        onDispose { idle.pauses-- }
    }
}

// Observe without consuming. A press and release in one frame must also restart the timer.
internal fun Modifier.trackTouches(idle: BoardIdle?): Modifier = if (idle == null) this else pointerInput(idle) {
    var pressed = false
    try {
        awaitPointerEventScope {
            while (true) {
                val down = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                if (down != pressed) {
                    pressed = down
                    idle.fingers += if (down) 1 else -1
                    idle.sequence++
                }
            }
        }
    } finally {
        if (pressed) idle.fingers--
    }
}

@Composable
internal fun AutoReturn(pager: PagerState, idle: BoardIdle, seconds: Int) {
    // Scrolling invalidates the countdown. Keep the resulting animation outside its lifetime.
    val animation = rememberCoroutineScope()
    if (seconds <= 0 || pager.settledPage == DashboardPage || pager.isScrollInProgress ||
        idle.fingers > 0 || idle.pauses > 0) return
    val sequence = idle.sequence
    LaunchedEffect(pager, pager.settledPage, seconds, sequence) {
        delay(seconds * 1000L)
        if (!pager.isScrollInProgress && idle.fingers == 0 && idle.pauses == 0 && idle.sequence == sequence)
            animation.launch { pager.animateScrollToPage(DashboardPage) }
    }
}

@Composable
internal fun ReturnSetting(seconds: Int, save: (Int) -> Unit) {
    var text by remember(seconds) { mutableStateOf(seconds.toString()) }
    val value = text.toIntOrNull()?.takeIf { it in 0..86400 }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { input ->
            if (input.length <= 5 && input.all { it in '0'..'9' }) text = input
        }, modifier = Modifier.weight(1f), singleLine = true, isError = value == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            label = { Text("无操作后返回时钟（秒）") },
            supportingText = { Text(if (value == null) "请输入 0 到 86400" else "0 关闭自动返回，番茄钟继续计时") })
        FilledTonalButton(enabled = value != null && value != seconds,
            onClick = { value?.let(save) }) { Text("保存") }
    }
}
