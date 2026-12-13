package com.doublesail.scheduleboard.mijia

import android.app.Application
import android.graphics.BitmapFactory
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Opt-in, anonymous smoke check. Stop as soon as the login image decodes, before polling. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class MiLiveSmokeTest {
    private class Received : Exception()

    @Test fun publicWasherAndClimateSpecsOnly() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("MIJIA_PUBLIC_SMOKE") == "1")
        val guest = MiCloud().authorized(MiSession("", "", "", ""))
        val washer = guest.spec("urn:miot-spec-v2:device:washer:0000A01F:mibx2-v7:2")
        check(washActions(washer).map { it.name }.containsAll(listOf("start-wash","pause")))
        check(fieldsOf(washer).any { it.name == "mode" && it.writable })
        val climate = guest.spec("urn:miot-spec-v2:device:air-condition-outlet:0000A045:zhiee-ym02:1:0000D01F")
        val fields = fieldsOf(climate)
        check(fields.single { it.name == "on" }.service == "air-conditioner")
        check(fields.any { it.name == "target-temperature" && it.writable })
        check(fields.any { it.name == "mode" && it.writable })
    }

    @Test fun anonymousQrAndPublicLightSpec() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("MIJIA_PUBLIC_SMOKE") == "1")
        val cloud = MiCloud()
        val guest = cloud.authorized(MiSession("", "", "", ""))
        val spec = guest.spec("urn:miot-spec-v2:device:light:0000A001:yeelink-lamp4:1")
        check(fieldsOf(spec).any { it.name == "brightness" && it.writable })
        try {
            cloud.login { bytes ->
                val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                check(bitmap.width >= 200 && bitmap.width == bitmap.height)
                throw Received()
            }
            error("Unexpected sign-in")
        } catch (_: Received) {
            println("Decoded anonymous login image and public light spec")
        }
    }
}
