package tv.cinevia

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in on a fresh Russian-language TV AVD. Only reads metadata, never starts a stream. */
@RunWith(AndroidJUnit4::class)
class LiveCatalogTest {
    @Test
    fun searchAndOpenVersions() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("liveCatalog") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        fun capture(name: String) {
            if (args.getString("capture") == "true") {
                device.waitForIdle()
                Thread.sleep(800)
                device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("$name.png"))
            }
        }
        fun visible(text: String) {
            // Compose can reuse a node ID for a different title. Refresh the
            // accessibility snapshot while waiting for the displayed result.
            val deadline = android.os.SystemClock.elapsedRealtime() + 25000
            do {
                if (android.os.Build.VERSION.SDK_INT >= 34)
                    instrumentation.uiAutomation.clearCache()
                if (device.hasObject(By.textContains(text))) return
                Thread.sleep(200)
            } while (android.os.SystemClock.elapsedRealtime() < deadline)
            fail("Missing $text")
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            visible("Топ-10 за месяц")
            visible("Топ-10 за сутки")
            assertFalse(device.hasObject(By.text("Смотреть")))
            assertFalse(device.hasObject(By.text("Киносерии")))
            scenario.onActivity {
                val vm = ViewModelProvider(it)[Cinema::class.java]
                assertTrue(vm.address.isNotBlank())
                assertFalse(vm.feeds.getValue(HomeFeed.BEST).any { film -> film.kp == null })
                assertTrue(vm.focus, vm.focus.startsWith("month_"))
                assertNotEquals("internet", vm.get("p2p"))
            }
            capture("home")
            device.waitForIdle()
            device.pressDPadLeft()
            device.waitForIdle()
            device.pressDPadDown()
            device.pressDPadCenter()
            visible("Поиск")
            device.waitForIdle()
            if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) {
                device.pressBack()
                device.waitForIdle()
            }
            fun search(term: String) {
                val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 6000)
                assertNotNull("Search field not focused", field)
                field!!.text = term
                val deadline = android.os.SystemClock.elapsedRealtime() + 25000
                var match = false
                var state = ""
                do {
                    Thread.sleep(150)
                    scenario.onActivity {
                        val vm = ViewModelProvider(it)[Cinema::class.java]
                        val first = vm.searchMovies.firstOrNull()
                        state =
                            "Results " +
                                vm.searchMovies.size +
                                ", first " +
                                first?.id +
                                ", loading " +
                                vm.searching +
                                ", " +
                                vm.searchError
                        match =
                            vm.query == term &&
                                !vm.searching &&
                                first?.id == "tt0241527" &&
                                first.year == "2001" &&
                                first.name.contains("философский камень")
                    }
                } while (!match && android.os.SystemClock.elapsedRealtime() < deadline)
                assertTrue(state, match)
                // The TV keyboard can cover the poster captions after setText.
                device.waitForIdle()
                if (
                    device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")
                ) {
                    device.pressBack()
                    device.waitForIdle()
                }
                visible("философский камень")
            }
            search("Гарри")
            visible("К результатам")
            visible("Фильмы")
            capture("short-query")
            search("Гарри Поттер")
            visible("2001")
            device.waitForIdle()
            if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) {
                device.pressBack()
                device.waitForIdle()
            }
            device.pressDPadDown()
            capture("full-query")
            device.pressDPadCenter()
            visible("В избранное")
            visible("философский камень")
            visible("Приключения")
            Thread.sleep(3500)
            scenario.onActivity {
                val summary = ViewModelProvider(it)[Cinema::class.java].detailSummary
                assertTrue("Expected a Russian description", summary.any { c -> c in 'А'..'я' })
            }
            capture("detail")
            scenario.onActivity {
                val parts = ViewModelProvider(it)[Cinema::class.java].related
                assertEquals(7, parts.size)
                assertEquals("tt0295297", parts.first().id)
                assertTrue(parts.none { part -> part.id == "tt0241527" })
            }
            device.pressDPadDown()
            device.waitForIdle()
            visible("Другие части")
            capture("parts")
            // Both titles also occur in the related row. Identify the actual detail
            // by ID and wait for its content before sending another remote event.
            fun expectDetail(id: String, selected: String? = null) {
                val deadline = android.os.SystemClock.elapsedRealtime() + 20000
                var state = ""
                var match = false
                do {
                    scenario.onActivity {
                        val vm = ViewModelProvider(it)[Cinema::class.java]
                        state = "${vm.page} movie=${vm.title?.id} selected=${vm.partFocus}"
                        match =
                            vm.page == Page.DETAIL &&
                                vm.title?.id == id &&
                                vm.partFocus == selected &&
                                vm.related.size == 7
                    }
                    if (!match) Thread.sleep(100)
                } while (!match && android.os.SystemClock.elapsedRealtime() < deadline)
                assertTrue("Expected $id with $selected, got $state", match)
                device.waitForIdle()
                visible("Другие части")
                visible("В избранное")
            }
            device.pressDPadCenter()
            expectDetail("tt0295297")
            visible("Тайная комната")
            capture("chamber")
            assertTrue(device.pressBack())
            expectDetail("tt0241527", "tt0295297")
            visible("философский камень")
            // Re-enter the focused sequel without moving. This checks real D-pad
            // focus, not just the saved selection.
            device.pressDPadCenter()
            expectDetail("tt0295297")
            assertTrue(device.pressBack())
            expectDetail("tt0241527", "tt0295297")
            device.pressDPadUp()
            device.waitForIdle()
            if (args.getString("liveVersions") != "true") {
                device.pressBack()
                visible("К результатам")
                device.waitForIdle()
                device.pressDPadRight()
                device.waitForIdle()
                scenario.onActivity {
                    val vm = ViewModelProvider(it)[Cinema::class.java]
                    assertEquals(Page.SEARCH, vm.page)
                    assertEquals("querymovie_tt0295297", vm.focus)
                }
            } else {
                device.pressDPadRight()
                device.pressDPadCenter()
                visible("Качество · Авто")
                visible("Дубляж")
                capture("versions")
                device.pressDPadCenter()
                device.waitForIdle()
                if (android.os.Build.VERSION.SDK_INT >= 34)
                    instrumentation.uiAutomation.clearCache()
                val height = device.findObjects(By.textStartsWith("Качество · ")).first().text
                assertNotEquals("Качество · Авто", height)
                device.pressDPadDown()
                capture("audio")
                scenario.onActivity {
                    val vm = ViewModelProvider(it)[Cinema::class.java]
                    assertEquals(Page.VERSIONS, vm.page)
                    assertTrue(vm.variants.isNotEmpty())
                    assertNull(vm.play)
                    assertNotEquals("internet", vm.get("p2p"))
                }
                device.pressDPadCenter()
                visible("Обмен данными P2P")
                device.pressBack()
                visible("Качество · ")
                device.pressBack()
                visible("В избранное")
                scenario.onActivity {
                    val vm = ViewModelProvider(it)[Cinema::class.java]
                    assertTrue(vm.get("p2p") != "internet")
                }
                device.pressDPadCenter()
                visible("Обмен данными P2P")
                capture("consent")
                device.pressBack()
            }
        }
    }
}
