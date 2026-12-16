package com.doublesail.scheduleboard.mijia

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.doublesail.scheduleboard.data.BoardSettings
import com.doublesail.scheduleboard.data.ThemeMode
import com.doublesail.scheduleboard.ui.BoardPager
import com.doublesail.scheduleboard.ui.theme.ScheduleBoardTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class, qualifiers = "w640dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val power = Field(2, 1, "on", "电源", true, value = true)
    private val devices = listOf(
        Device("1", "阅读灯", "书房", "", "urn:test:device:light", true, listOf(power, Field(2, 2, "brightness", "亮度", true, listOf(1.0, 100.0, 1.0), value = 67))),
        Device("2", "空气净化器", "卧室", "", "urn:test:device:air-purifier", true, listOf(power,
            Field(4, 1, "temperature", "温度", false, value = 22.5), Field(4, 2, "relative-humidity", "湿度", false, value = 63))),
        Device("3", "智能插座", "书房", "", "urn:test:device:outlet", true, listOf(power.copy(value = false))),
        Device("4", "双键开关", "卧室", "", "urn:test:device:switch", true, listOf(power.copy(label = "电源 1"), power.copy(siid = 3, label = "电源 2", value = false))),
        Device("5", "循环风扇", "卧室", "", "urn:test:device:fan", true, listOf(power.copy(value = false))),
        Device("6", "洗衣机", "阳台", "", "urn:test:device:washer", false))
    private val state = MiState(connected = true, home = Home(1, 7, "我的家"), devices = devices,
        scenes = listOf(Scene("s", "阅读模式")), updated = "16:35")
    private val writes = mutableListOf<Pair<String, Any>>()
    private var executed = false
    private var requested = false
    private var saved: MiLayout? = null
    private var washRequests = 0

    private fun render(data: MiState, mode: ThemeMode, name: String) {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            ScheduleBoardTheme(BoardSettings(dynamicColor = false, themeMode = mode)) {
                MiPanel(data, onBack = {}, login = { requested = true },
                    write = { d, field, v -> writes.add(d.id + "-" + field.siid to v) },
                    run = { executed = true }, manage = { saved = it }, wash = { _, _ -> washRequests++ })
            }
        }
        capture(name)
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val image = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val root = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        compose.runOnUiThread {
            root.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1280, 720)
        }
        compose.waitForIdle()
        compose.runOnUiThread { root.draw(Canvas(image)) }
        File(requireNotNull(System.getProperty("board.render.output")), "mijia-$name-1280x720.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun longHoldTurnsOffOnlyActiveGangsAndNeverOpensDetail() {
        val switch = devices[3].copy(fields = devices[3].fields.map { it.copy(value = true) })
        render(state.copy(devices = listOf(switch)), ThemeMode.LIGHT, "hold")
        compose.onNodeWithText("双键开关").performTouchInput { longClick() }
        assertEquals(listOf("4-2" to false, "4-3" to false), writes)
        compose.onNodeWithText("完成").assertDoesNotExist()
    }

    @Test fun dragPreviewsThenCommitsOnceAndCancellationDoesNothing() {
        render(state, ThemeMode.LIGHT, "before-drag")
        val tile = compose.onNodeWithText("阅读灯")
        tile.performTouchInput { down(Offset(45f, centerY)); moveTo(Offset(205f, centerY)) }
        compose.waitForIdle()
        compose.onNodeWithText("亮度", substring = true).assertIsDisplayed()
        capture("brightness")
        assertTrue(writes.isEmpty())
        tile.performTouchInput { cancel() }
        compose.waitForIdle()
        assertTrue(writes.isEmpty())
        tile.performTouchInput { swipe(Offset(45f, centerY), Offset(315f, centerY), 230) }
        compose.waitForIdle()
        assertEquals(1, writes.size)
        assertTrue((writes.single().second as Number).toInt() in 72..89)
        compose.onNodeWithText("亮度", substring = true).assertDoesNotExist()
        compose.onNodeWithText("完成").assertDoesNotExist()
    }

    @Test fun pendingCardDoesNotDisableOtherDevices() {
        val first = devices.first()
        val changing = state.preview(mapOf(first.id to mapOf(first.powers.single() to false)))
        assertFalse(changing.devices.first().lit)
        assertTrue(state.devices.first().lit)
        assertSame(devices[1], changing.devices[1])
        render(changing, ThemeMode.LIGHT, "pending")
        compose.onNodeWithContentDescription("开启阅读灯").assertIsNotEnabled()
        compose.onNodeWithContentDescription("关闭空气净化器").assertIsEnabled().performClick()
        assertEquals(listOf("2-2" to false), writes)
    }

    private fun withPager(rows: List<Device>, seconds: Int = 30, temporary: Boolean = false): PagerState {
        lateinit var pager: PagerState
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            ScheduleBoardTheme(BoardSettings(dynamicColor = false)) {
                pager = rememberPagerState(initialPage = 0) { 3 }
                BoardPager(pager, dashboard = {}, timer = {}, returnSeconds = seconds) {
                    MiPanel(state.copy(devices = rows, temporary = temporary), onBack = {}, active = pager.settledPage == 0,
                        write = { d, _, v -> writes.add(d.id to v) })
                }
            }
        }
        compose.waitForIdle()
        return pager
    }

    @Test fun shortGridPassesVerticalDragOnLightToPager() {
        val pager = withPager(devices.take(2))
        compose.onRoot().performTouchInput { swipe(Offset(136f, 265f), Offset(134f, 705f), 220) }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertTrue(writes.isEmpty())
    }

    @Test fun twoRowsWithSessionNoticeFitAndPassDragToClock() {
        val pager = withPager(devices, temporary = true)
        compose.onNodeWithText("洗衣机").assertIsDisplayed()
        capture("two-rows")
        compose.onRoot().performTouchInput { swipe(Offset(136f, 286f), Offset(134f, 697f), 280) }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertTrue(writes.isEmpty())
    }

    @Test fun tallGridScrollsBeforePager() {
        val pager = withPager((1..16).map { devices.first().copy(id = it.toString(), name = "台灯 $it") })
        compose.onRoot().performTouchInput { swipe(Offset(140f, 598f), Offset(142f, 240f), 380) }
        compose.runOnIdle { assertEquals(0, pager.settledPage) }
        compose.onNodeWithText("台灯 1").assertIsNotDisplayed()
        assertTrue(writes.isEmpty())
    }

    @Test fun idleTimerResetsOnTouchAndIgnoresLongHold() {
        val pager = withPager(devices, 3)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(2300)
        compose.onRoot().performTouchInput { down(Offset(450f, 78f)) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(4200)
        assertEquals(0, pager.settledPage)
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2300)
        compose.waitForIdle()
        assertEquals(0, pager.settledPage)
        compose.mainClock.advanceTimeBy(2450)
        compose.waitForIdle()
        assertEquals(1, pager.settledPage)
        compose.mainClock.autoAdvance = true
        assertTrue(writes.isEmpty())
    }

    @Test fun idleTimerCanBeDisabled() {
        val pager = withPager(devices, 0)
        compose.mainClock.advanceTimeBy(32000)
        assertEquals(0, pager.settledPage)
    }

    @Test fun tallGridAtTopLetsClockFollowTheFinger() {
        val pager = withPager((1..14).map { devices.first().copy(id = it.toString(), name = "灯 $it") })
        compose.onRoot().performTouchInput { swipe(Offset(155f, 263f), Offset(151f, 700f), 215) }
        compose.runOnIdle { assertEquals(1, pager.settledPage) }
        assertTrue(writes.isEmpty())
    }

    @Test fun returnSettingAcceptsSecondsOrZeroAndRejectsLongerThanADay() {
        var savedSeconds = -1
        compose.setContent {
            com.doublesail.scheduleboard.ui.ReturnSetting(30) { savedSeconds = it }
        }
        val input = compose.onNode(hasSetTextAction())
        input.performTextReplacement("99999")
        compose.onNodeWithText("保存").assertIsNotEnabled()
        input.performTextReplacement("45")
        compose.onNodeWithText("保存").performClick()
        assertEquals(45, savedSeconds)
        input.performTextReplacement("0")
        compose.onNodeWithText("保存").performClick()
        assertEquals(0, savedSeconds)
    }

    @Test fun defaultTimeoutReturnsFromPomodoroAfterThirtySeconds() {
        lateinit var pager: PagerState
        compose.setContent {
            pager = rememberPagerState(initialPage = 2) { 3 }
            BoardPager(pager, dashboard = {}, timer = {}) {}
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(29500)
        assertEquals(2, pager.settledPage)
        compose.mainClock.advanceTimeBy(2200)
        assertEquals(1, pager.settledPage)
        compose.mainClock.autoAdvance = true
    }

    @Test fun modeGestureUsesDiscreteBandsAndOnlyCommitsOnRelease() {
        val fan = devices[4].copy(fields = listOf(power, Field(2, 2, "mode", "模式", true,
            options = linkedMapOf(1 to "自动", 5 to "睡眠", 7 to "自然风"), value = 1)))
        render(state.copy(devices = listOf(fan)), ThemeMode.DARK, "mode-before")
        val tile = compose.onNodeWithText("循环风扇")
        tile.performTouchInput { down(Offset(23f, centerY)); moveTo(Offset(209f, centerY)) }
        compose.onNodeWithText("睡眠", substring = true).assertIsDisplayed()
        capture("mode")
        assertTrue(writes.isEmpty())
        tile.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("5-2" to 5), writes)
        compose.onNodeWithText("睡眠", substring = true).assertDoesNotExist()
    }

    @Test fun lightPanelTogglesOneDeviceAndFiltersRooms() {
        render(state, ThemeMode.LIGHT, "light")
        compose.onNodeWithContentDescription("关闭阅读灯").performClick()
        assertEquals(listOf("1-2" to false), writes)
        compose.onNodeWithText("卧室").performClick()
        compose.onNodeWithText("智能插座").assertDoesNotExist()
        compose.onNodeWithText("双键开关").performClick()
        compose.onNodeWithContentDescription("电源 2").performClick()
        assertEquals("4-3" to true, writes.last())
    }

    @Test fun gangShortcutsControlOnlyTheirOwnChannel() {
        render(state, ThemeMode.LIGHT, "channels")
        compose.onNodeWithContentDescription("开启双键开关 · 电源 2").assertIsDisplayed().performClick()
        assertEquals(listOf("4-3" to true), writes)
        compose.onNodeWithContentDescription("关闭双键开关 · 电源 1").assertIsDisplayed().performClick()
        assertEquals("4-2" to false, writes.last())
    }

    @Test fun unknownGangIsDisabledAndTheReadableGangKeepsItsAddress() {
        val original = devices[3]
        val partial = original.copy(fields = listOf(original.fields[0].copy(value = null), original.fields[1]))
        render(state.copy(devices = listOf(partial)), ThemeMode.LIGHT, "partial")
        compose.onNodeWithContentDescription("状态未知双键开关 · 电源 1").assertIsNotEnabled()
        compose.onNodeWithContentDescription("开启双键开关 · 电源 2").performClick()
        assertEquals(listOf("4-3" to true), writes)
    }

    @Test fun darkPanelRequiresSceneConfirmation() {
        render(state, ThemeMode.DARK, "dark")
        compose.onNodeWithText("场景").performClick()
        compose.onNodeWithText("阅读模式").performClick()
        assertFalse(executed)
        compose.onNodeWithText("执行").performClick()
        assertTrue(executed)
    }

    @Test fun hidingAllCardsIsReversibleAndNeverWritesToTheCloud() {
        render(state.copy(layout = MiLayout(hidden = devices.map { it.id }.toSet())), ThemeMode.LIGHT, "hidden")
        compose.onNodeWithText("阅读灯").assertDoesNotExist()
        compose.onNodeWithText("设备已全部隐藏", substring = true).assertIsDisplayed()
        compose.onNodeWithText("管理设备").performClick()
        compose.onNodeWithText("全选").performClick()
        compose.onNodeWithText("阅读灯").performScrollTo().performClick()
        compose.onNodeWithText("保存").performClick()
        assertEquals(setOf("1"), saved?.hidden)
        assertTrue(writes.isEmpty())
        assertFalse(executed)
    }

    @Test fun hidingOneDeviceHidesItsMetricsAndIsScopedToAccountAndHome() {
        val display = MiDisplay(compose.activity)
        display.save("guest", devices, MiLayout(hidden = setOf("2")))
        display.save("guest", devices.take(1), MiLayout())
        val layout = MiDisplay(compose.activity).load("guest", devices)
        assertEquals(setOf("2"), layout.hidden)
        assertTrue(display.load("other", devices).hidden.isEmpty())
        assertTrue(display.load("guest", devices.map { it.copy(homeId = 2) }).hidden.isEmpty())
        render(state.copy(layout = layout), ThemeMode.DARK, "filtered")
        compose.onNodeWithText("空气净化器").assertDoesNotExist()
        compose.onNodeWithText("22.5", substring = true).assertDoesNotExist()
        display.clear()
        assertTrue(display.load("guest", devices).hidden.isEmpty())
    }

    @Test fun favoriteCardsCombineHouseholdsAndKeepOneCopyOfASharedDevice() {
        val rows = listOf(devices[0].copy(homeId=1,homeName="东区"), devices[3].copy(homeId=2,homeName="西区"),
            devices[0].copy(homeId=2,homeName="西区"), devices[2].copy(homeId=1,homeName="东区"))
        val display = MiDisplay(compose.activity)
        display.save("guest", rows, MiLayout(favorites=setOf("1:1","2:4","2:1"), order=listOf("2:4","1:1")))
        val data = state.copy(devices=rows, layout=display.load("guest",rows))
        assertEquals(listOf("2:4","1:1"),data.favorites.map { it.cardKey })
        render(data,ThemeMode.LIGHT,"favorites")
        compose.onNodeWithText("西区 · 卧室",substring=true).assertIsDisplayed()
        compose.onNodeWithText("东区 · 书房",substring=true).assertIsDisplayed()
        compose.onNodeWithText("智能插座").assertDoesNotExist()
        compose.onNodeWithText("全屋").performClick()
        compose.onNodeWithText("双键开关").assertDoesNotExist()
        compose.onNodeWithText("智能插座").assertIsDisplayed()
        display.clear()
    }

    @Test fun washerBlocksActionsAndPowerWhenMachineDeniesRemoteControl() {
        val washer = devices.last().copy(online = true, actions = listOf(WashAction(2,1,"start-wash","开始洗涤")),
            fields = listOf(power, Field(32,1,"remote-controllable","远程控制",false,value = false)))
        render(state.copy(devices = listOf(washer)),ThemeMode.LIGHT,"washer-blocked")
        compose.onNodeWithText("未开启远程控制", substring = true).assertIsDisplayed()
        compose.onNodeWithText("洗衣机").performClick()
        compose.onNodeWithText("开始洗涤").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("电源").performScrollTo().assertIsNotEnabled()
        assertEquals(0, washRequests)
        assertTrue(writes.isEmpty())
    }

    @Test fun washerRequiresExplicitConfirmationEvenWhenOnline() {
        val washer = devices.last().copy(online = true, actions = listOf(WashAction(2,1,"start-wash","开始洗涤")))
        render(state.copy(devices = listOf(washer)),ThemeMode.LIGHT,"washer")
        compose.onNodeWithText("洗衣机").performClick()
        compose.onNodeWithText("开始洗涤").performScrollTo().performClick()
        assertEquals(0,washRequests)
        compose.onNodeWithText("取消").performClick()
        assertEquals(0,washRequests)
        compose.onNodeWithText("开始洗涤").performScrollTo().performClick()
        compose.onNodeWithText("确认执行").performClick()
        assertEquals(1,washRequests)
    }

    @Test fun editingStarsCombinesBothHomesWithoutAnyControlCalls() {
        val rows = listOf(devices[0].copy(homeId=1,homeName="东区"), devices[3].copy(homeId=2,homeName="西区"))
        render(state.copy(devices=rows),ThemeMode.LIGHT,"edit-stars")
        compose.onNodeWithText("管理设备").performClick()
        compose.onNodeWithContentDescription("加入常用阅读灯").performScrollTo().performClick()
        compose.onNodeWithContentDescription("加入常用双键开关").performScrollTo().performClick()
        compose.onNodeWithText("保存").performClick()
        assertEquals(setOf("1:1","2:4"),saved?.favorites)
        assertTrue(writes.isEmpty())
    }

    @Test fun dragReordersCardsAndNeverPressesPower() {
        render(state,ThemeMode.LIGHT,"sorting")
        compose.onNodeWithText("排序").performClick()
        compose.onNodeWithContentDescription("关闭阅读灯").assertDoesNotExist()
        val first = compose.onNodeWithText("阅读灯").fetchSemanticsNode().boundsInRoot.center
        val second = compose.onNodeWithText("空气净化器").fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { swipe(first,second,600) }
        capture("arranged")
        compose.onNodeWithText("保存").performClick()
        assertEquals(listOf("2","1","3","4","5","6"),saved?.order)
        assertTrue(writes.isEmpty())
    }

    @Test fun verticalDragStaysInsideBoardAndCanReachLastPage() {
        val items = (1..15).map { devices.first().copy(id = it.toString(), name = "灯 $it") }
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            ScheduleBoardTheme(BoardSettings(dynamicColor = false, themeMode = ThemeMode.LIGHT)) {
                val pager = rememberPagerState(initialPage = 0) { 3 }
                BoardPager(pager, dashboard = {}, timer = {}) {
                    MiPanel(state.copy(devices = items), onBack = {}, manage = { saved = it },
                        write = { _, _, _ -> error("Unexpected command") }, active = pager.settledPage == 0)
                }
            }
        }
        compose.onNodeWithText("排序").performClick()
        capture("arrange")
        val first = compose.onNodeWithText("灯 1").fetchSemanticsNode().boundsInRoot.center
        val nextRow = compose.onNodeWithText("灯 4").fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { swipe(first, nextRow, 500) }
        compose.onNodeWithText("保存").assertIsDisplayed()
        compose.onNodeWithContentDescription("向下翻页").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("向下翻页").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("灯 15").assertIsDisplayed()
        compose.onNodeWithText("保存").performClick()
        assertEquals(listOf("2", "3", "4", "1"), saved?.order?.take(4))
    }

    @Test fun plainOutletShowsSupplyOnlyEvenWhenNamedLikeAnAirConditioner() {
        val outlet = devices[2].copy(name = "空调", fields = listOf(power.copy(service = "outlet")))
        render(state.copy(devices = listOf(outlet)), ThemeMode.LIGHT, "outlet")
        compose.onNodeWithText("空调").performClick()
        compose.onNodeWithText("电源开关控制插座供电", substring = true).assertIsDisplayed()
        compose.onNodeWithText("设定温度", substring = true).assertDoesNotExist()
        assertTrue(writes.isEmpty())
    }

    @Test fun temporarySessionKeepsDevicesVisibleAndExplainsRescan() {
        render(state.copy(temporary = true), ThemeMode.LIGHT, "temporary")
        compose.onNodeWithText("临时登录", substring = true).assertIsDisplayed()
        compose.onNodeWithText("阅读灯").assertIsDisplayed()
        compose.onNodeWithText("刷新").assertIsEnabled()
        assertTrue(writes.isEmpty())
    }

    @Test fun failedRestoreOffersLocalRetryWithoutStartingScan() {
        render(MiState(restoreFailed = true, message = "系统密钥库暂时无法读取米家会话，可重试读取或扫码登录"), ThemeMode.LIGHT, "retry")
        compose.onNodeWithText("重试读取").performScrollTo().performClick()
        assertFalse(requested)
    }

    @Test fun disconnectedScreenNeedsExplicitScanRequest() {
        render(MiState(), ThemeMode.LIGHT, "login")
        assertFalse(requested)
        compose.onNodeWithText("获取登录二维码").assertIsDisplayed().performClick()
        assertTrue(requested)
    }

    @Test fun policyBlockExplainsRestrictionAndDisablesCommands() {
        render(state.withAccess(MiAccess.BLOCKED), ThemeMode.LIGHT, "blocked")
        compose.onNodeWithText("系统已拦截日程牌联网", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("关闭阅读灯").assertIsNotEnabled()
        compose.onNodeWithText("刷新").assertIsNotEnabled()
        assertTrue(writes.isEmpty())
    }

    @Test fun offlineScreenDoesNotRequestAScan() {
        render(MiState().withAccess(MiAccess.OFFLINE), ThemeMode.LIGHT, "offline")
        compose.onNodeWithText("暂无可用网络", substring = true).assertIsDisplayed()
        compose.onNodeWithText("获取登录二维码").assertIsNotEnabled()
        assertFalse(requested)
    }

    @Test fun staleDevicesCannotBeToggled() {
        render(state.copy(stale = true), ThemeMode.LIGHT, "stale")
        compose.onNodeWithContentDescription("关闭阅读灯").assertIsNotEnabled()
        compose.onNodeWithContentDescription("开启洗衣机").assertDoesNotExist()
        assertTrue(writes.isEmpty())
    }
}
