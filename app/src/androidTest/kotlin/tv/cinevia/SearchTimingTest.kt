package tv.cinevia

import android.os.SystemClock
import android.view.Choreographer
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SearchTimingTest {
    @Test
    fun typeAcrossResults() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("timing") == "true")
        val device = UiDevice.getInstance(instrumentation)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            assertTrue(device.wait(Until.hasObject(By.desc("Поиск")), 30000))
            activity.onActivity { ViewModelProvider(it)[Cinema::class.java].go(Page.SEARCH) }
            Thread.sleep(2500)
            val gaps = CopyOnWriteArrayList<Long>()
            val events = mutableListOf<Long>()
            val callback =
                object : Choreographer.FrameCallback {
                    var last = 0L

                    override fun doFrame(time: Long) {
                        if (last > 0) gaps.add((time - last) / 1000000)
                        last = time
                        Choreographer.getInstance().postFrameCallback(this)
                    }
                }
            activity.onActivity { Choreographer.getInstance().postFrameCallback(callback) }
            for (term in listOf("Гарри Поттер", "Хоббит", "Властелин колец")) {
                for (n in 1..term.length) {
                    val start = SystemClock.uptimeMillis()
                    activity.onActivity {
                        ViewModelProvider(it)[Cinema::class.java].query = term.take(n)
                    }
                    events.add(SystemClock.uptimeMillis() - start)
                    Thread.sleep(if (n == 5) 950 else 110)
                }
                Thread.sleep(1400)
            }
            activity.onActivity { Choreographer.getInstance().removeFrameCallback(callback) }
            android.util.Log.i(
                "CineviaTiming",
                "frames=" +
                    gaps.size +
                    " p95=" +
                    gaps.sorted()[gaps.size * 95 / 100] +
                    " >50ms=" +
                    gaps.count { it > 50 } +
                    " worst=" +
                    gaps.max() +
                    " inputMax=" +
                    events.max() +
                    " input95=" +
                    events.sorted()[events.size * 95 / 100],
            )
        }
    }
}
