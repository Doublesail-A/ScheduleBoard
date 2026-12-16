package com.doublesail.scheduleboard.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity

internal const val HomeControlsPage = 0
internal const val DashboardPage = 1
internal const val PomodoroPage = 2

/** The board sits between the timer above it and home controls below it. */
@Composable
fun BoardPager(state: PagerState, dashboard: @Composable () -> Unit, timer: @Composable () -> Unit,
    returnSeconds: Int = 30, controls: @Composable () -> Unit) {
    val idle = remember { BoardIdle() }
    AutoReturn(state, idle, returnSeconds)
    CompositionLocalProvider(LocalBoardIdle provides idle) {
        VerticalPager(state, modifier = Modifier.fillMaxSize().trackTouches(idle), reverseLayout = true,
            beyondViewportPageCount = 1) { page ->
            when (page) {
                HomeControlsPage -> controls()
                DashboardPage -> dashboard()
                PomodoroPage -> timer()
            }
        }
    }
}

/** The task list owns vertical gestures even at its first/last row. */
@Composable
fun Modifier.independentTaskScroll(): Modifier = nestedScroll(remember {
    object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(0f, available.y)
        override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(0f, available.y)
    }
})
