package com.doublesail.scheduleboard.mijia

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class MiAccess(val warning: String?) {
    AVAILABLE(null),
    OFFLINE("暂无可用网络，请检查 Wi-Fi 和系统的「限制联网模式」"),
    BLOCKED("系统已拦截日程牌联网，请检查「限制联网模式」及应用联网权限")
}

// Listen to this app's default network only while the panel is visible.
// A connected Wi-Fi link can still be blocked for our UID.
internal fun miAccess(context: Context): Flow<MiAccess> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    if (manager == null) {
        trySend(MiAccess.AVAILABLE)
        close()
        return@callbackFlow
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null

        override fun onAvailable(network: Network) {
            current = network
            // From Android 10 the initial blocked status follows onAvailable.
            if (Build.VERSION.SDK_INT < 29) trySend(MiAccess.AVAILABLE)
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            if (network == current) trySend(if (blocked) MiAccess.BLOCKED else MiAccess.AVAILABLE)
        }

        override fun onLost(network: Network) {
            if (current == network) {
                current = null
                trySend(MiAccess.OFFLINE)
            }
        }
    }
    try {
        trySend(if (manager.activeNetwork == null) MiAccess.OFFLINE else MiAccess.AVAILABLE)
        manager.registerDefaultNetworkCallback(callback)
    } catch (_: RuntimeException) {
        // Some ROMs restrict callbacks. Fall back to actual requests and periodic reads.
        trySend(MiAccess.AVAILABLE)
        close()
        return@callbackFlow
    }
    awaitClose { runCatching { manager.unregisterNetworkCallback(callback) } }
}.distinctUntilChanged()

internal fun MiState.withAccess(access: MiAccess): MiState = copy(
    networkWarning = access.warning,
    stale = stale || (connected && access.warning != null)
)
