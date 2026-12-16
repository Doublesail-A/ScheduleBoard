package com.doublesail.scheduleboard.mijia

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import kotlin.math.roundToInt

internal val Device.offFields: List<Field> get() {
    if (!canControl) return emptyList()
    val targets = when {
        isMultiSwitch -> powers
        washer -> powers.filter { it.service in setOf("washer", "washer-dryer", "washing-machine", "") }
        else -> listOfNotNull(quickPower)
    }
    return targets.filter { it.value == true }
}

internal fun Device.adjustment(): Field? {
    if (!canControl) return null
    val priorities = when {
        airConditioner -> listOf("target-temperature", "mode", "fan-level")
        washer -> listOf("wash-mode", "mode", "target-temperature")
        type.contains(":air-purifier:") || type.contains(":fan:") -> listOf("mode", "fan-level", "brightness")
        else -> listOf("brightness", "target-temperature", "mode", "fan-level")
    }
    for (name in priorities) {
        fields.firstOrNull { it.name == name && it.writable && it.value is Number &&
            (it.options.size > 1 || it.range.size == 3) &&
            (!airConditioner || name == "fan-level" || it.service == "air-conditioner") }?.let { return it }
    }
    return null
}

internal data class Adjustment(val value: Number, val fraction: Float, val steps: Int)

internal fun Field.atPosition(position: Float): Adjustment {
    val fraction = position.coerceIn(0f, 1f)
    if (options.isNotEmpty()) {
        val values = if (name == "target-temperature" || name == "brightness") options.keys.sorted()
            else options.keys.toList()
        val index = (fraction * values.size).toInt().coerceAtMost(values.lastIndex)
        return Adjustment(values[index], (index + 1f) / values.size, values.size)
    }
    val (min, max, step) = range
    val ticks = ((max - min) / step).roundToInt().coerceAtLeast(1)
    val tick = (fraction * ticks).roundToInt()
    val raw = (min + step * tick).coerceIn(min, max)
    val value = if (integral) raw.roundToInt() else raw
    return Adjustment(value, tick.toFloat() / ticks, 0)
}

// Decide the axis once, before either the pager or a child power button claims the drag.
// A vertical, cancelled, multi-touch or long-press gesture never commits a slider value.
internal fun Modifier.adjustOnDrag(id: String, field: Field?, preview: (Adjustment?) -> Unit,
    commit: (Number) -> Unit): Modifier = if (field == null) this else pointerInput(id, field) {
    val pass = PointerEventPass.Initial
    try {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = pass)
            var dragging = false
            try {
                while (true) {
                    val change = awaitPointerEvent(pass).changes.singleOrNull() ?: break
                    if (change.id != first.id || change.isConsumed) break
                    if (!dragging) {
                        if (!change.pressed || change.uptimeMillis - first.uptimeMillis >= viewConfiguration.longPressTimeoutMillis) break
                        val delta = change.position - first.position
                        if (delta.getDistance() < viewConfiguration.touchSlop) continue
                        if (abs(delta.x) <= abs(delta.y) * 1.2f) break
                        dragging = true
                    }
                    change.consume()
                    val target = field.atPosition(change.position.x / size.width.coerceAtLeast(1))
                    if (!change.pressed) {
                        if (field.accepts(target.value) && !field.matches(target.value)) commit(target.value)
                        break
                    }
                    preview(target)
                }
            } finally {
                if (dragging) preview(null)
            }
        }
    } finally {
        preview(null)
    }
}
