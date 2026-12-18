package tv.cinevia

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import tv.cinevia.core.*

/** Live checks are optional. The only media opened here comes from Commons over HTTPS. */
class OnlinePlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    private fun visible(text: String) {
        assertTrue("Missing " + text, device.wait(Until.hasObject(By.textContains(text)), 24000))
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("capture") == "true") {
            Thread.sleep(800)
            device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("$name.png"))
        }
    }

    private fun ActivityScenario<MainActivity>.model(block: (Cinema) -> Unit) {
        onActivity { block(ViewModelProvider(it)[Cinema::class.java]) }
    }

    @Test
    fun chartsAndSeasons() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveCatalog") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            visible("Топ-10 за месяц")
            val deadline = android.os.SystemClock.elapsedRealtime() + 35000
            do {
                var ready = false
                screen.model { ready = !it.loading }
                if (ready) break
                Thread.sleep(250)
            } while (android.os.SystemClock.elapsedRealtime() < deadline)
            capture("charts")
            screen.model {
                for (feed in HomeFeed.entries) {
                    val titles = it.feeds.getValue(feed)
                    assertTrue("$feed: ${titles.size} ${it.warning}", titles.size > PREVIEW_SIZE)
                    assertEquals(titles.size, titles.distinctBy { title -> title.id }.size)
                }
                val newMovies = it.feeds.getValue(HomeFeed.RECENT)
                assertTrue(newMovies.zipWithNext().all { (a, b) -> a.released >= b.released })
                assertTrue(
                    newMovies.all { row -> row.released <= java.time.LocalDate.now().toString() }
                )
                it.chart(HomeFeed.BEST)
            }
            visible("Кинопоиск · выборка Cinevia")
            capture("rated")
            device.pressBack()
            visible("Топ-10 за месяц")
            screen.model { it.chart(HomeFeed.RECENT) }
            visible("По дате премьеры")
            capture("recent")
            device.pressBack()
            visible("Топ-10 за месяц")
            screen.model { it.details(Title("tt0903747", "Breaking Bad", "2008", series = true)) }
            visible("Сезон 1")
            visible("Сезон 2")
            screen.model {
                val t = it.title!!
                assertEquals(62, t.episodes.count { e -> e.season > 0 })
                assertEquals("S01E01", it.episode?.code)
                assertEquals("S02E01", t.next(t.episodes.first { e -> e.code == "S01E07" })?.code)
            }
            device.waitForIdle()
            device.pressDPadDown()
            device.waitForIdle()
            device.pressDPadRight()
            device.waitForIdle()
            device.pressDPadCenter()
            visible("Сезон 2, серия 1")
            capture("seasons")
            screen.model { assertEquals("S02E01", it.episode?.code) }
        }
    }

    @Test
    fun languagesOnDetails() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveCatalog") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            fun awaitState(expected: String, condition: (Cinema) -> Boolean) {
                val deadline = android.os.SystemClock.elapsedRealtime() + 25000
                do {
                    var matched = false
                    screen.model { matched = condition(it) }
                    if (matched) {
                        device.waitForIdle()
                        return
                    }
                    Thread.sleep(150)
                } while (android.os.SystemClock.elapsedRealtime() < deadline)
                fail("Timed out waiting for $expected")
            }
            fun russianDetail() {
                awaitState("Russian movie detail") { vm ->
                    vm.page == Page.DETAIL &&
                        vm.ru &&
                        vm.title?.name?.contains("философский камень") == true &&
                        vm.title?.genre?.contains("Приключения") == true &&
                        vm.detailSummary.any { it in 'А'..'я' }
                }
            }
            awaitState("Russian home") { it.ready && it.ru && it.page == Page.HOME }
            try {
                screen.model { it.details(Title("tt0241527", "Harry Potter", "2001")) }
                russianDetail()
                screen.model { it.go(Page.SETTINGS) }
                awaitState("Russian settings") { it.page == Page.SETTINGS && it.ru }
                capture("settings")
                device.pressDPadCenter()
                awaitState("English settings") { it.page == Page.SETTINGS && !it.ru }
                capture("english-settings")
                device.pressBack()
                awaitState("English movie detail") { vm ->
                    vm.page == Page.DETAIL &&
                        !vm.ru &&
                        vm.title?.name?.contains("Harry Potter") == true &&
                        vm.title?.genre?.contains("Adventure") == true &&
                        vm.detailSummary.any { it in 'A'..'Z' } &&
                        vm.detailSummary.none { it in 'А'..'я' }
                }
                capture("english")
                screen.model { it.go(Page.SETTINGS) }
                awaitState("English settings") { it.page == Page.SETTINGS && !it.ru }
                device.pressDPadCenter()
                awaitState("Russian settings") { it.page == Page.SETTINGS && it.ru }
                device.pressBack()
                russianDetail()
                capture("back-ru")
            } finally {
                screen.model { if (!it.ru) it.set("ui", "ru") }
            }
        }
    }

    @Test
    fun directMovieAndResume() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("livePlayback") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            visible("Топ-10 за месяц")
            screen.model {
                it.go(Page.SEARCH)
                it.query = "Ночь перед Рождеством"
            }
            var movie: Title? = null
            for (i in 0..140) {
                Thread.sleep(150)
                screen.model {
                    movie = it.searchMovies.firstOrNull { row -> row.id == "tt1550321" }
                }
                if (movie != null) break
            }
            assertNotNull(movie)
            assertTrue(Commons.supports(movie!!))
            screen.model { it.details(movie!!) }
            visible("В избранное")
            device.pressDPadCenter()
            Thread.sleep(8000)
            device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
            visible("Запас")
            visible("Б/с")
            screen.model {
                assertTrue(it.play?.choice?.stream is Stream.Direct)
                assertTrue((it.play?.downloadedBytes ?: 0L) > 0)
            }
            device.pressDPadRight()
            Thread.sleep(1800)
            capture("stream")
            device.pressBack()
            visible("Продолжить")
            val title = movie!!
            screen.model {
                assertTrue((it.last(title)?.position ?: 0L) > 4000)
                assertTrue(it.continued(title))
                it.go(Page.HOME)
            }
            visible("История просмотров")
            visible("Продолжить")
            capture("continue")
        }
        // A new activity and ViewModel must recover the position from Room.
        ActivityScenario.launch(MainActivity::class.java).use { screen ->
            visible("Продолжить")
            device.waitForIdle()
            screen.model {
                assertEquals("continue_tt1550321", it.focus)
                val title = it.restore(it.saved.first { row -> row.id == "tt1550321" })
                assertTrue((it.last(title)?.position ?: 0L) > 4000)
                assertTrue(it.continued(title))
                it.hideContinue(title)
                assertFalse(it.continued(title))
                it.go(Page.HISTORY)
            }
            visible("История просмотров")
            visible("1951")
            capture("history")
        }
    }
}
