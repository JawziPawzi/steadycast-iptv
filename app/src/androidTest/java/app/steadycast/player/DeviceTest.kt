package app.steadycast.player

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.steadycast.player.core.Endpoint
import app.steadycast.player.core.Source
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Shared by the tests that drive the real app. They need ci/fake_server.py running on the host. */
abstract class DeviceTest {
    protected val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    protected val keys = InstrumentationRegistry.getInstrumentation()!!
    protected val tv = app.packageManager.hasSystemFeature("android.software.leanback")

    private val host = "http://10.0.2.2"
    /** The first server is off, the second has broken streams, the third works. */
    protected val source = Source(
        id = "s", name = "Home TV", username = "demo", password = "demo",
        endpoints = listOf(
            Endpoint("a", "Primary", "$host:9000"),
            Endpoint("b", "Backup 1", "$host:9001"),
            Endpoint("c", "Backup 2", "$host:9002"),
        ),
    )

    protected fun press(code: Int) { settle(); keys.sendKeyDownUpSync(code); Thread.sleep(700) }

    /** Holds a button down. A quick press is a repeat count of 0. */
    protected fun hold(code: Int, repeats: Int = 3) {
        settle()
        val t = SystemClock.uptimeMillis()
        keys.sendKeySync(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        for (n in 1..repeats) { Thread.sleep(200); keys.sendKeySync(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, n)) }
        keys.sendKeySync(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        Thread.sleep(1_000)
    }

    /**
     * Waits for a second of steady frames. The emulator can stall for seconds at a time, and a key
     * sent in the middle of that arrives before the screen has decided what has focus.
     */
    protected fun settle() {
        val end = System.currentTimeMillis() + 20_000
        var steadySince = System.currentTimeMillis()
        while (System.currentTimeMillis() < end && System.currentTimeMillis() - steadySince < 1_000) {
            val asked = System.currentTimeMillis()
            val drawn = CountDownLatch(1)
            keys.runOnMainSync { Choreographer.getInstance().postFrameCallback { drawn.countDown() } }
            drawn.await(5, TimeUnit.SECONDS)
            if (System.currentTimeMillis() - asked > 150) steadySince = System.currentTimeMillis()
        }
    }

    protected var seen: AppModel? = null

    protected fun waitFor(what: String, seconds: Int = 60, check: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000L
        while (System.currentTimeMillis() < end) {
            var ok = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { ok = check() }
            if (ok) return
            Thread.sleep(250)
        }
        shot("failed-waiting-for-${what.replace(' ', '-')}")
        val m = seen
        throw AssertionError("Timed out waiting for $what. channel=${m?.player?.channel?.name} playing=${m?.player?.playing} error=${m?.player?.error} popup=${m?.popup} screen=${m?.screen}")
    }

    protected fun shot(name: String) {
        val dir = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
