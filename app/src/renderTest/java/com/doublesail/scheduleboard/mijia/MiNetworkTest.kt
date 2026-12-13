package com.doublesail.scheduleboard.mijia

import android.app.Application
import android.net.ConnectivityManager
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class MiNetworkTest {
    @Test fun blockAndNetworkHandoffRequireFreshDataBeforeControlsReturn() = runBlocking {
        withTimeout(5_000L) {
            val app = RuntimeEnvironment.getApplication()
            val shadow = shadowOf(app.getSystemService(ConnectivityManager::class.java))
            val before = shadow.networkCallbacks.toSet()
            val events = Channel<MiAccess>(Channel.UNLIMITED)
            val watcher = launch { miAccess(app).collect { events.send(it) } }
            events.receive() // initial snapshot
            val callback = (shadow.networkCallbacks - before).single()
            val first = ShadowNetwork.newInstance(19)
            val second = ShadowNetwork.newInstance(20)
            callback.onAvailable(first)
            callback.onBlockedStatusChanged(first, true)
            assertEquals(MiAccess.BLOCKED, events.receive())
            val stale = MiState(connected = true).withAccess(MiAccess.BLOCKED)
            assertTrue(stale.stale)
            callback.onBlockedStatusChanged(first, false)
            assertEquals(MiAccess.AVAILABLE, events.receive())
            assertTrue(stale.withAccess(MiAccess.AVAILABLE).stale)
            callback.onLost(first)
            assertEquals(MiAccess.OFFLINE, events.receive())
            callback.onAvailable(second)
            callback.onBlockedStatusChanged(first, true)
            callback.onBlockedStatusChanged(second, false)
            assertEquals(MiAccess.AVAILABLE, events.receive())
            watcher.cancelAndJoin()
            assertEquals(before, shadow.networkCallbacks)
        }
    }
}
