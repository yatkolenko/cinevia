package tv.cinevia

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.Window
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.cinevia.core.Title

/** Replay the same D-pad route with local images, independent of the current online charts. */
@RunWith(AndroidJUnit4::class)
class HomeNavigationTest {
    @Test
    fun scrollFilmRows() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("homeBenchmark") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(inst)
        val root = inst.targetContext.cacheDir
        val directory = root.resolve("home-images").also { it.mkdirs() }
        val frames = ConcurrentLinkedQueue<LongArray>()
        val observer =
            Window.OnFrameMetricsAvailableListener { _, stats, _ ->
                frames.add(
                    longArrayOf(
                        stats.getMetric(FrameMetrics.TOTAL_DURATION),
                        stats.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                        stats.getMetric(FrameMetrics.DRAW_DURATION),
                    )
                )
            }
        val sampler = HandlerThread("home-frame-timing").apply { start() }
        try {
            val artwork =
                List(8) { i ->
                    inst.context.assets.open("fixtures/sky$i.webp").use { it.readBytes() }
                }
            fun row(n: Int) =
                List(22) { i ->
                    val art = directory.resolve("row$n-$i.webp")
                    art.writeBytes(artwork[(n + i) % artwork.size])
                    Title(
                        "row$n-$i",
                        if (i % 2 == 0) "Орбита $n · $i"
                        else "Долгое путешествие к звёздам $n · $i",
                        "2025",
                        series = false,
                        background = art.toURI().toString(),
                        description = "Наблюдения за звёздным небом.",
                        kp = 8.5,
                        released = "2025-01-01",
                    )
                }
            val rows = List(5) { row(it) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun model(action: (Cinema) -> Unit) {
                    scenario.onActivity { action(ViewModelProvider(it)[Cinema::class.java]) }
                }
                val deadline = SystemClock.elapsedRealtime() + 75000
                var loaded = false
                while (!loaded && SystemClock.elapsedRealtime() < deadline) {
                    model { loaded = it.ready && !it.loading }
                    if (!loaded) Thread.sleep(100)
                }
                assertTrue("Home request still running", loaded)
                model { it.go(Page.SAVED) }
                inst.waitForIdleSync()
                model { vm ->
                    vm.history = emptyList()
                    vm.saved = emptyList()
                    vm.warning = ""
                    vm.feeds = HomeFeed.entries.take(rows.size).zip(rows).toMap()
                    vm.go(Page.HOME)
                }
                Thread.sleep(1500)
                val down = KeyEvent.KEYCODE_DPAD_DOWN
                val up = KeyEvent.KEYCODE_DPAD_UP
                val right = KeyEvent.KEYCODE_DPAD_RIGHT
                val left = KeyEvent.KEYCODE_DPAD_LEFT
                val route =
                    listOf(right, right, right, left, left, left) +
                        List(4) { down } +
                        listOf(right, left) +
                        List(4) { up }
                scenario.onActivity {
                    it.window.addOnFrameMetricsAvailableListener(observer, Handler(sampler.looper))
                }
                repeat(2) { pass ->
                    val visited = mutableListOf<String>()
                    frames.clear()
                    for (key in route) {
                        inst.sendKeyDownUpSync(key)
                        Thread.sleep(210)
                        model { visited.add(it.focus) }
                    }
                    Thread.sleep(500)
                    val result = frames.toList()
                    fun percentile(index: Int, percent: Int): Long {
                        val sorted = result.map { it[index] }.sorted()
                        return sorted[(sorted.size - 1) * percent / 100] / 1000000
                    }
                    assertTrue("No frames", result.isNotEmpty())
                    Log.i(
                        "CineviaHome",
                        "pass=$pass frames=${result.size} median=${percentile(0,50)} p90=${percentile(0,90)} layout90=${percentile(1,90)} draw90=${percentile(2,90)} over50=${result.count{it[0]>50000000}} route=$visited",
                    )
                    for (section in listOf("month", "day", "year", "best", "recent")) {
                        assertTrue(
                            "Missing $section in $visited",
                            visited.any { it.startsWith(section + "_") },
                        )
                    }
                }
                repeat(3) {
                    inst.sendKeyDownUpSync(down)
                    Thread.sleep(250)
                }
                repeat(5) {
                    inst.sendKeyDownUpSync(right)
                    Thread.sleep(250)
                }
                Thread.sleep(400)
                repeat(5) { pass ->
                    model { vm ->
                        vm.title = rows[3][5]
                        vm.page = Page.DETAIL
                    }
                    Thread.sleep(550)
                    frames.clear()
                    model { it.back() }
                    Thread.sleep(600)
                    val limit = SystemClock.elapsedRealtime() + 2000
                    while (frames.isEmpty() && SystemClock.elapsedRealtime() < limit) Thread.sleep(
                        25
                    )
                    val result = frames.toList()
                    assertTrue(result.isNotEmpty())
                    model {
                        assertEquals("best_row3-5", it.focus)
                        Log.i(
                            "CineviaHome",
                            "back=$pass focus=${it.focus} first=${result.first()[0]/1000000} max=${result.maxOf{it[0]}/1000000} frames=${result.size}",
                        )
                    }
                }
                scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(observer) }
                device.takeScreenshot(root.resolve("home-scroll.png"))
                fun press(key: Int, expected: String) {
                    inst.sendKeyDownUpSync(key)
                    val deadline = SystemClock.elapsedRealtime() + 4500
                    var current = ""
                    do {
                        Thread.sleep(80)
                        model { current = it.focus }
                    } while (current != expected && SystemClock.elapsedRealtime() < deadline)
                    assertEquals(expected, current)
                    Thread.sleep(200)
                }
                // Actually move the restored focus. A stale ID in the view model isn't enough.
                for (i in 6..9) press(right, "best_row3-$i")
                press(right, "more_best")
                press(KeyEvent.KEYCODE_DPAD_CENTER, "chart0")
                model {
                    assertEquals(Page.CHART, it.page)
                    assertEquals(HomeFeed.BEST, it.chartFeed)
                }
                press(down, "chart1")
                model {
                    it.title = rows[3][1]
                    it.page = Page.DETAIL
                }
                device.waitForIdle()
                device.pressBack()
                device.waitForIdle()
                press(down, "chart2")
                press(KeyEvent.KEYCODE_BACK, "more_best")
                model { assertEquals(Page.HOME, it.page) }
                press(down, "best_row3-9")
            }
        } finally {
            sampler.quitSafely()
            directory.deleteRecursively()
        }
    }
}
