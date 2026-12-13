package com.doublesail.scheduleboard.mijia

import android.content.Context
import androidx.core.content.edit
import okio.ByteString.Companion.encodeUtf8

internal data class MiLayout(
    val hidden: Set<String> = emptySet(),
    val favorites: Set<String> = emptySet(),
    val order: List<String> = emptyList()
) {
    fun sorted(devices: List<Device>): List<Device> {
        val rank = order.withIndex().associate { it.value to it.index }
        return devices.sortedBy { rank[it.cardKey] ?: Int.MAX_VALUE }
    }

    fun arrange(keys: List<String>, subset: List<String>): MiLayout {
        val queue = ArrayDeque(subset.distinct().filter { it in keys })
        val moved = queue.toSet()
        return copy(order = keys.map { if (it in moved) queue.removeFirst() else it })
    }
}

/** Preferences are scoped to an account. Neither names nor raw device IDs go to disk. */
internal class MiDisplay(context: Context) {
    private val prefs = context.getSharedPreferences("mi_display", Context.MODE_PRIVATE)
    private fun scope(user: String) = user.encodeUtf8().sha256().hex()
    private fun index(scope: String, key: String) = "$scope:$key".encodeUtf8().sha256().hex()

    fun load(user: String, devices: List<Device>): MiLayout {
        val key = scope(user)
        val lookup = devices.associate { index(key, it.cardKey) to it.cardKey }
        fun selected(type: String) = prefs.getStringSet("$key.$type", null).orEmpty()
            .mapNotNullTo(mutableSetOf()) { lookup[it] }
        return MiLayout(selected("hide"), selected("star"),
            prefs.getString("$key.order", null).orEmpty().split(',').mapNotNull { lookup[it] })
    }

    fun save(user: String, devices: List<Device>, layout: MiLayout) {
        val key = scope(user)
        val hashes = devices.associate { it.cardKey to index(key, it.cardKey) }
        val known = hashes.values.toSet()
        fun merge(type: String, ids: Set<String>) =
            (prefs.getStringSet("$key.$type", null).orEmpty() - known) + ids.mapNotNull { hashes[it] }
        val oldOrder = prefs.getString("$key.order", null).orEmpty().split(',').filter { it.isNotBlank() }
        val order = (layout.order.mapNotNull { hashes[it] } + oldOrder.filterNot { it in known }).distinct()
        prefs.edit {
            putStringSet("$key.hide", merge("hide", layout.hidden))
            putStringSet("$key.star", merge("star", layout.favorites))
            putString("$key.order", order.joinToString(","))
        }
    }

    fun clear() = prefs.edit { clear() }
}
