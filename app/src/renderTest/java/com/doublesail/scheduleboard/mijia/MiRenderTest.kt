package com.doublesail.scheduleboard.mijia

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.doublesail.scheduleboard.data.BoardSettings
import com.doublesail.scheduleboard.data.ThemeMode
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

    private fun render(data: MiState, mode: ThemeMode, name: String) {
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        compose.setContent {
            ScheduleBoardTheme(BoardSettings(dynamicColor = false, themeMode = mode)) {
                MiPanel(data, onBack = {}, login = { requested = true },
                    write = { d, field, v -> writes.add(d.id + "-" + field.siid to v) },
                    run = { executed = true })
            }
        }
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

    @Test fun darkPanelRequiresSceneConfirmation() {
        render(state, ThemeMode.DARK, "dark")
        compose.onNodeWithText("场景").performClick()
        compose.onNodeWithText("阅读模式").performClick()
        assertFalse(executed)
        compose.onNodeWithText("执行").performClick()
        assertTrue(executed)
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
