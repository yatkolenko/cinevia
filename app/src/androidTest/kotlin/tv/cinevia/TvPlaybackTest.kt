@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.cinevia

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.KeyEvent
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import tv.cinevia.core.*

private const val PIECE = 65536

private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-1").digest(data)

/** The fixture only accepts connections on loopback. Metadata and media come from this APK. */
private class Seed(private val data: ByteArray, private val corrupt: Boolean = false) : Closeable {
    private val listener = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    val address
        get() = listener.localSocketAddress as InetSocketAddress

    val requests = ConcurrentLinkedQueue<Int>()
    private val info: ByteArray
    val hash: String

    init {
        val hashes = ByteArrayOutputStream()
        for (i in data.indices step PIECE) hashes.write(
            digest(data.copyOfRange(i, minOf(data.size, i + PIECE)))
        )
        info =
            ("d6:lengthi" +
                    data.size +
                    "e4:name8:test.mp412:piece lengthi" +
                    PIECE +
                    "e6:pieces" +
                    hashes.size() +
                    ":")
                .toByteArray() + hashes.toByteArray() + "e".toByteArray()
        hash = digest(info).joinToString("") { "%02x".format(it) }
        thread(isDaemon = true) {
            while (!listener.isClosed) {
                val conn =
                    try {
                        listener.accept()
                    } catch (_: IOException) {
                        break
                    }
                thread(isDaemon = true) {
                    try {
                        conn.use(::serve)
                    } catch (_: IOException) {
                        /* Canceled read or shutdown. */
                    }
                }
            }
        }
    }

    private fun serve(conn: Socket) {
        conn.soTimeout = 15000
        val input = DataInputStream(conn.getInputStream())
        val output = DataOutputStream(conn.getOutputStream())
        fun send(data: ByteArray) {
            output.writeInt(data.size)
            output.write(data)
        }
        output.write(ByteArray(68).also(input::readFully))
        send(
            byteArrayOf(20, 0) +
                ("d1:md11:ut_metadatai7ee13:metadata_sizei" + info.size + "ee").toByteArray()
        )
        send(byteArrayOf(1))
        while (true) {
            val length = input.readInt()
            require(length in 1..8192)
            val packet = ByteArray(length).also(input::readFully)
            when (packet.first().toInt()) {
                20 ->
                    if (packet[1].toInt() == 7)
                        send(byteArrayOf(20, 1) + "d8:msg_typei1e5:piecei0ee".toByteArray() + info)
                6 -> {
                    val b = ByteBuffer.wrap(packet, 1, 12)
                    val index = b.int
                    requests.add(index)
                    val start = index * PIECE + b.int
                    send(
                        byteArrayOf(7) +
                            packet.copyOfRange(1, 9) +
                            data.copyOfRange(start, start + b.int).also {
                                if (corrupt) it[0] = it[0].inc()
                            }
                    )
                }
            }
        }
    }

    override fun close() {
        listener.close()
    }
}

@RunWith(AndroidJUnit4::class)
class TvPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    private fun awaitReady(scenario: ActivityScenario<MainActivity>) {
        repeat(70) {
            var ready = false
            scenario.onActivity { ready = ViewModelProvider(it)[Cinema::class.java].ready }
            if (ready) return
            Thread.sleep(100)
        }
        fail("View model did not start")
    }

    private fun visible(text: String, selector: BySelector = By.textContains(text)) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15000
        do {
            // After a Compose menu changes the automation cache can still show
            // the previous menu. Re-read the current tree without repeating the key.
            if (android.os.Build.VERSION.SDK_INT >= 34) instrumentation.uiAutomation.clearCache()
            if (device.hasObject(selector)) return
            Thread.sleep(150)
        } while (android.os.SystemClock.elapsedRealtime() < deadline)
        device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("missing-menu.png"))
        fail("Missing $text")
    }

    private fun awaitPlayer(
        scenario: ActivityScenario<MainActivity>,
        expected: String,
        timeoutMs: Long = 25000,
        condition: (Player) -> Boolean,
    ) {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
        do {
            var ready = false
            scenario.onActivity { activity ->
                val root = activity.window.decorView as android.view.ViewGroup
                val player = root.descendants.filterIsInstance<PlayerView>().firstOrNull()?.player
                ready = player != null && condition(player)
            }
            if (ready) return
            Thread.sleep(100)
        } while (android.os.SystemClock.elapsedRealtime() < deadline)
        fail("Timed out waiting for $expected")
    }

    @Test
    fun episodeNavigationUsesTheDisplayLanguageAndKeepsTheSavedId() {
        val current = Episode(2, 2)
        assertEquals("Сезон 2, серия 2", current.label(true))
        assertEquals("←  Серия 1", Episode(2, 1).jumpLabel(current, true, true))
        assertEquals("Серия 3  →", Episode(2, 3).jumpLabel(current, true, false))
        assertEquals("←  Сезон 1, серия 23", Episode(1, 23).jumpLabel(Episode(2, 1), true, true))
        assertEquals("Season 3, episode 1  →", Episode(3, 1).jumpLabel(current, false, false))
        assertEquals("Спецвыпуск 1", Episode(0, 1).label(true))
        assertEquals("Special 2", Episode(0, 2).label(false))
        assertEquals("S02E02", current.code)
        assertEquals("Далее · Сезон 2, серия 2", nextEpisodeLabel(current.code, true))
        assertEquals("Next · Season 12, episode 104", nextEpisodeLabel("S12E104", false))
        assertEquals("Следующая серия", nextEpisodeLabel("", true))
    }

    @Test
    fun remotePlaysSeeksAndRestoresFocus() {
        val clip = instrumentation.targetContext.cacheDir.resolve("fixture.mp4")
        instrumentation.context.assets.open("fixtures/orbit0.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        val t =
            Title(
                "fixture-series",
                "Сериал",
                "2026",
                true,
                episodes = listOf(Episode(0, 1), Episode(1, 1), Episode(1, 2), Episode(2, 1)),
            )
        val ep = t.episodes[2]
        val v = assess("720p", stream = Stream.Direct(clip.toURI().toString()))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitReady(scenario)
            scenario.onActivity {
                val vm = ViewModelProvider(it)[Cinema::class.java]
                vm.title = t
                vm.episode = ep
                vm.play = Playback(t, ep, v, resume = 0L to 0L)
                vm.page = Page.PLAYER
            }
            awaitPlayer(scenario, "seekable video") {
                it.isPlaying && it.isCurrentMediaItemSeekable && it.currentPosition > 0
            }
            device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
            var pausedAt = 0L
            awaitPlayer(scenario, "pause") {
                pausedAt = it.currentPosition
                !it.playWhenReady
            }
            device.pressDPadRight()
            awaitPlayer(scenario, "5 second jump") { it.currentPosition >= pausedAt + 4500 }
            device.pressDPadCenter()
            visible("720p")
            visible("Звук")
            visible("Сезон 1, серия 2")
            visible("←  Серия 1")
            visible("Сезон 2, серия 1  →")
            device.takeScreenshot(
                instrumentation.targetContext.cacheDir.resolve("episode-switch.png")
            )
            device.pressBack()
            device.waitForIdle()
            device.pressBack()
            visible("В избранное")
            visible("Сезон 2")
            visible("Сезон 1, серия 2")
            val mark = runBlocking {
                ViewModelProviderHolder.find(scenario, progressKey(t, ep, Cut.UNKNOWN))
            }
            assertNotNull(mark)
            assertTrue(
                "Saved position ${mark!!.position}, paused at $pausedAt",
                mark.position >= pausedAt + 4500,
            )
            assertEquals(ep, t.resumeEpisode(mark))
            assertEquals(Episode(2, 1), t.resumeEpisode(mark.copy(position = 0)))
            scenario.onActivity {
                val vm = ViewModelProvider(it)[Cinema::class.java]
                assertTrue(vm.continued(t))
                vm.hideContinue(t)
                assertFalse(vm.continued(t))
                vm.go(Page.HISTORY)
            }
            visible("История просмотров")
            visible("Сезон 1, серия 2")
        }
        clip.delete()
    }

    // Repeat the local test reel without re-encoding. Its normal 36 s duration
    // barely exceeds Media3's memory buffer, leaving no room to exercise read-ahead.
    private fun longReel(): ByteArray {
        val dir = instrumentation.targetContext.cacheDir
        val input = File.createTempFile("reel", ".mp4", dir)
        val output = File.createTempFile("long", ".mp4", dir)
        val extractor = MediaExtractor()
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            instrumentation.context.assets.open("fixtures/orbit0.mp4").use { stream ->
                input.outputStream().use { stream.copyTo(it) }
            }
            extractor.setDataSource(input.path)
            val index =
                (0 until extractor.trackCount).first {
                    extractor
                        .getTrackFormat(it)
                        .getString(MediaFormat.KEY_MIME)!!
                        .startsWith("video/")
                }
            extractor.selectTrack(index)
            val format = extractor.getTrackFormat(index)
            val duration = format.getLong(MediaFormat.KEY_DURATION)
            val track = muxer.addTrack(format)
            muxer.start()
            val frame = ByteBuffer.allocateDirect(1024 * 1024)
            val sample = MediaCodec.BufferInfo()
            repeat(4) { i ->
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                do {
                    frame.clear()
                    val size = extractor.readSampleData(frame, 0)
                    if (size < 0) break
                    val flags =
                        if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        else 0
                    sample.set(0, size, i * duration + extractor.sampleTime, flags)
                    muxer.writeSampleData(track, frame, sample)
                } while (extractor.advance())
            }
            muxer.stop()
            return output.readBytes()
        } finally {
            muxer.release()
            extractor.release()
            input.delete()
            output.delete()
        }
    }

    private fun playLongReel(
        limit: Long,
        delayMs: Long,
        check: (ActivityScenario<MainActivity>, PieceWindow, Seed) -> Unit,
    ) {
        val bytes = longReel()
        Seed(bytes).use { seed ->
            val swarm = Swarm(seed.hash, emptyList())
            val info = runBlocking { swarm.local(seed.address) }
            val source =
                object : PieceProvider by swarm {
                    override fun fetch(
                        piece: Int,
                        length: Int,
                        cancelled: () -> Boolean,
                    ): ByteArray {
                        if (delayMs > 0) Thread.sleep(delayMs)
                        return swarm.fetch(piece, length, cancelled)
                    }
                }
            PieceWindow(info, source, 2 * PIECE, diskLimit = limit).use { window ->
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    awaitReady(scenario)
                    val title = Title("local-pause", "Орбита", "2026")
                    val variant = assess("720p", stream = Stream.Torrent(seed.hash, 0, emptyList()))
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[Cinema::class.java]
                        vm.title = title
                        vm.play =
                            Playback(
                                title,
                                null,
                                variant,
                                window,
                                info.files.single(),
                                resume = 0L to 0L,
                            )
                        vm.page = Page.PLAYER
                    }
                    check(scenario, window, seed)
                    assertTrue(window.resident <= 2 * PIECE)
                }
            }
        }
    }

    @Test
    fun fullBufferRefillsWithoutPausingOrSeeking() {
        val cap = 4L shl 20
        playLongReel(cap, 0) { scenario, window, seed ->
            awaitPlayer(scenario, "first full ring") {
                it.isPlaying && window.ahead.bytes in (cap - PIECE)..cap
            }
            val first = window.ahead
            val requests = seed.requests.size
            val end = first.remaining - first.bytes
            assertTrue(end > 2L * PIECE)
            device.pressDPadCenter()
            visible("Пауза")
            device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("rolling.png"))
            awaitPlayer(scenario, "filled new slots while playing", timeoutMs = 48000) {
                val now = window.ahead
                it.isPlaying &&
                    now.bytes in (cap - PIECE)..cap &&
                    now.remaining - now.bytes <= end - 2L * PIECE
            }
            val second = window.ahead
            assertTrue(seed.requests.size > requests)
            android.util.Log.i("CineviaBufferTest", "cap=$cap before=$first after=$second")
        }
    }

    @Test
    fun directDownloadsCountOnlyBytesReadInThisSession() {
        val url = "https://example.invalid/fixture.mp4"
        val choice = assess("720p", stream = Stream.Direct(url))
        val play = Playback(Title("local-test", "Test", "2026"), null, choice)
        // Intercept before DNS. The actual Media3 HTTP data source reads this synthetic body.
        val client =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(4096).toResponseBody())
                        .build()
                }
                .build()
        val factory = play.httpFactory(client)
        repeat(2) { i ->
            val source = factory.createDataSource()
            try {
                source.open(DataSpec(android.net.Uri.parse(url)))
                assertEquals(1024, source.read(ByteArray(1024), 0, 1024))
                assertEquals((i + 1) * 1024L, play.downloadedBytes)
            } finally {
                source.close()
            }
        }
        assertEquals(0L, Playback(play.title, null, choice).downloadedBytes)
    }

    @Test
    fun downloadUnitsFollowTheSelectedLanguage() {
        assertEquals("1,3 МБ/с", downloadLabel(1_275_000, true))
        assertEquals("1.3 MB/s", downloadLabel(1_275_000, false))
        assertEquals("736 КБ/с", downloadLabel(735_700, true))
        assertEquals("736 kB/s", downloadLabel(735_700, false))
        assertEquals("0 Б/с", downloadLabel(0, true))
        assertEquals("0 B/s", downloadLabel(0, false))
    }

    @Test
    fun pausedPlayerBuildsAndUsesVerifiedReserve() {
        playLongReel(8L shl 30, 65) { scenario, window, seed ->
            awaitPlayer(scenario, "read-ahead during playback") {
                it.isPlaying && it.currentPosition > 0 && window.ahead.bytes > 2L * PIECE
            }
            val size = window.info.size
            device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
            var pausedAt = 0L
            var ramEnd = 0L
            awaitPlayer(scenario, "stable pause") {
                pausedAt = it.currentPosition
                ramEnd = it.bufferedPosition
                !it.playWhenReady && !it.isLoading && it.playbackState == Player.STATE_READY
            }
            assertTrue(ramEnd < 60000L)
            val start = window.ahead.bytes
            awaitPlayer(scenario, "extra bytes beyond the player buffer") {
                it.currentPosition == pausedAt && window.ahead.bytes > start + size / 5
            }
            visible("Запас ≈")
            visible(
                "active download",
                By.text(Regex(""".*↓ [1-9]\d*(,\d)? [КМ]?Б/с""").toPattern()),
            )
            device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("buffer.png"))
            awaitPlayer(scenario, "the last piece while paused") {
                it.currentPosition == pausedAt &&
                    it.bufferedPosition == ramEnd &&
                    window.ahead.complete
            }
            visible("↓ 0 Б/с")
            val downloaded = window.downloadedBytes
            assertTrue(downloaded > 0L)
            android.util.Log.i(
                "CineviaPauseTest",
                "paused=$pausedAt ramEnd=$ramEnd extra=${window.ahead.bytes}/${size}",
            )
            if (InstrumentationRegistry.getArguments().getString("pauseIdle") == "true") {
                // Exercise the real idle timeout without slowing down the normal suite.
                Thread.sleep(62_000)
                awaitPlayer(scenario, "idle pause") {
                    it.currentPosition == pausedAt && window.ahead.complete
                }
                device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("idle.png"))
                device.pressDPadCenter()
                visible("Качество")
                device.takeScreenshot(instrumentation.targetContext.cacheDir.resolve("awake.png"))
            }
            val requests = seed.requests.size
            scenario.onActivity { activity ->
                val root = activity.window.decorView as android.view.ViewGroup
                val player = root.descendants.filterIsInstance<PlayerView>().first().player!!
                player.seekTo(72000)
                player.play()
            }
            awaitPlayer(scenario, "playing from the sliding cache") {
                it.isPlaying && it.currentPosition > 73000
            }
            assertEquals(requests, seed.requests.size)
            assertEquals(downloaded, window.downloadedBytes)
        }
    }

    @Test
    fun media3PlaysAndSeeksLoopbackPieces() {
        val bytes =
            instrumentation.context.assets.open("fixtures/orbit0.mp4").use { it.readBytes() }
        Seed(bytes).use { seed ->
            val swarm = Swarm(seed.hash, emptyList())
            val info = runBlocking { swarm.local(seed.address) }
            PieceWindow(info, swarm, 2 * PIECE).use { window ->
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    awaitReady(scenario)
                    val t = Title("local-test", "Локальный файл", "2026")
                    val v = assess("720p", stream = Stream.Torrent(seed.hash, 0, emptyList()))
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[Cinema::class.java]
                        vm.title = t
                        vm.play = Playback(t, null, v, window, info.files.single())
                        vm.page = Page.PLAYER
                    }
                    // The initial STATE_READY starts playback. A pause before that
                    // callback can be lost when starting up on a slow TV emulator.
                    val deadline = android.os.SystemClock.elapsedRealtime() + 25000
                    do {
                        Thread.sleep(750)
                        device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
                        if (device.wait(Until.hasObject(By.textContains("720p")), 1200)) break
                    } while (android.os.SystemClock.elapsedRealtime() < deadline)
                    visible("720p")
                    visible("0:36")
                    device.pressDPadRight()
                    device.pressDPadRight()
                    device.pressDPadRight()
                    Thread.sleep(1200)
                    device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY)
                    Thread.sleep(1200)
                    device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
                    visible("720p")
                    assertTrue(seed.requests.any { it > 12 })
                    assertTrue(window.resident <= 2 * PIECE)
                    device.pressBack()
                    visible("В избранное")
                    val saved = runBlocking {
                        ViewModelProviderHolder.find(scenario, progressKey(t, null, Cut.UNKNOWN))
                    }
                    assertTrue("No video frame after seek", (saved?.position ?: 0L) > 14500)
                }
            }
        }
    }

    /**
     * Both endpoints must be loopback. The first deliberately serves invalid bytes. With adb
     * reverse, the second is an independent seed running on the test host.
     */
    @Test
    fun firstBadPieceFallsBackToPlayableVideo() {
        val args = InstrumentationRegistry.getArguments()
        val port = args.getString("loopbackPort")?.toInt()
        val bytes =
            instrumentation.context.assets.open("fixtures/orbit0.mp4").use { it.readBytes() }
        Seed(bytes, true).use { bad ->
            Seed(bytes + byteArrayOf(0)).use { good ->
                val remote =
                    if (port == null) good.address
                    else InetSocketAddress(InetAddress.getByName("127.0.0.1"), port)
                val hash =
                    if (port == null) good.hash else requireNotNull(args.getString("loopbackHash"))
                val first = assess("Dub 720p", stream = Stream.Torrent(bad.hash, 0, emptyList()))
                val second = assess("Dub 720p", stream = Stream.Torrent(hash, 0, emptyList()))
                val count = java.util.concurrent.atomic.AtomicInteger()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    awaitReady(scenario)
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[Cinema::class.java]
                        assertNotEquals("internet", vm.get("p2p"))
                        vm.title = Title("local-test", "Локальная проверка", "2026")
                        vm.variants = listOf(first, second)
                        vm.choose(first, true, Voice.DUB, 720)
                        assertEquals(Page.CONSENT, vm.page)
                        // No consent is given and no public discovery implementation is called.
                        vm.startTorrent(first) { swarm ->
                            swarm.local(if (count.getAndIncrement() == 0) bad.address else remote)
                        }
                    }
                    var reportedProgress = false
                    val until = android.os.SystemClock.elapsedRealtime() + 60000
                    do {
                        Thread.sleep(800)
                        var player = false
                        scenario.onActivity { activity ->
                            val vm = ViewModelProvider(activity)[Cinema::class.java]
                            assertNotEquals(vm.issue, Page.ERROR, vm.page)
                            if (vm.page == Page.WAIT && "%" in vm.phase) reportedProgress = true
                            player = vm.page == Page.PLAYER
                        }
                        if (player) {
                            device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
                            if (device.wait(Until.hasObject(By.textContains("720p")), 1100)) break
                        }
                    } while (android.os.SystemClock.elapsedRealtime() < until)
                    visible("720p")
                    visible("0:36")
                    assertTrue(bad.requests.isNotEmpty())
                    assertEquals(2, count.get())
                    if (args.getString("slowSeed") == "true")
                        assertTrue("No video download progress", reportedProgress)
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[Cinema::class.java]
                        assertEquals(second.key, vm.play?.choice?.key)
                        assertNotEquals("internet", vm.get("p2p"))
                    }
                    device.pressDPadRight()
                    device.pressDPadRight()
                    device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY)
                    Thread.sleep(2000)
                    device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
                    visible("720p")
                    if (args.getString("capture") == "true")
                        device.takeScreenshot(
                            instrumentation.targetContext.cacheDir.resolve("loopback.png")
                        )
                    device.pressBack()
                    visible("Качество")
                }
            }
        }
    }

    @Test
    fun corruptVideoHasSpecificErrorAndNeverReachesPlayer() {
        val bytes =
            instrumentation.context.assets.open("fixtures/orbit0.mp4").use { it.readBytes() }
        Seed(bytes, true).use { bad ->
            val choice = assess("Dub 720p", stream = Stream.Torrent(bad.hash, 0, emptyList()))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitReady(scenario)
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Cinema::class.java]
                    assertNotEquals("internet", vm.get("p2p"))
                    vm.title = Title("local-test", "Локальная проверка", "2026")
                    vm.variants = listOf(choice)
                    vm.choose(choice, true, Voice.DUB, 720)
                    assertEquals(Page.CONSENT, vm.page)
                    vm.startTorrent(choice) { it.local(bad.address) }
                }
                visible("не прошёл проверку целостности")
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Cinema::class.java]
                    assertEquals(Page.ERROR, vm.page)
                    assertNull(vm.play)
                    assertNotEquals("internet", vm.get("p2p"))
                }
            }
        }
    }

    @Test
    fun seekBarAndQualityMenu() {
        assertEquals(2160, videoTier(3840, 1596))
        assertEquals(1080, videoTier(1920, 1038))
        val root = instrumentation.targetContext.cacheDir
        val clip = root.resolve("seek-test.mp4")
        instrumentation.context.assets.open("fixtures/orbit0.mp4").use { input ->
            clip.outputStream().use { out -> input.copyTo(out) }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitReady(scenario)
                val t = Title("local-test", "Проверка перемотки", "2026")
                val v = assess("Dub 720p", stream = Stream.Direct(clip.toURI().toString()))
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Cinema::class.java]
                    vm.title = t
                    vm.play = Playback(t, null, v, resume = 0L to 0L)
                    vm.page = Page.PLAYER
                }
                awaitPlayer(scenario, "seekable video") {
                    it.isPlaying && it.isCurrentMediaItemSeekable && it.currentPosition > 0
                }
                device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
                awaitPlayer(scenario, "pause") { !it.playWhenReady }
                visible("720p")
                visible("↓ 0 Б/с")
                device.pressDPadCenter()
                visible("Качество")
                device.pressDPadUp()
                visible("Выбрать время")
                device.pressDPadRight()
                device.pressDPadRight()
                device.waitForIdle()
                device.takeScreenshot(root.resolve("timeline.png"))
                device.pressDPadCenter()
                Thread.sleep(650)
                val slider =
                    requireNotNull(device.wait(Until.findObject(By.desc("Перемотка")), 7000))
                        .visibleBounds
                val y = slider.centerY()
                assertTrue(
                    device.swipe(slider.left + 10, y, slider.left + slider.width() * 2 / 3, y, 15)
                )
                awaitPlayer(scenario, "drag to two thirds") { it.currentPosition in 22000L..25000L }
                device.waitForIdle()
                val stamp = device.findObjects(By.textStartsWith("0:")).map { it.text }
                assertTrue(
                    "Unexpected drag time $stamp",
                    stamp.any { it in listOf("0:22", "0:23", "0:24", "0:25") },
                )
                val quality =
                    requireNotNull(device.wait(Until.findObject(By.text("Качество")), 5000))
                quality.click()
                visible("Сейчас")
                visible("Доступно одно качество")
                device.takeScreenshot(root.resolve("quality.png"))
                device.pressBack()
                visible("Звук")
                device.findObject(By.text("Звук")).click()
                visible("− 10%")
                device.findObject(By.text("− 10%")).click()
                awaitPlayer(scenario, "90% volume") { it.volume == .9f }
                device.findObject(By.text("+ 10%")).click()
                awaitPlayer(scenario, "100% volume") { it.volume == 1f }
                device.waitForIdle()
                device.takeScreenshot(root.resolve("volume.png"))
            }
        } finally {
            clip.delete()
        }
    }

    @Test
    fun slowFirstSourceDoesNotDelayReadyAlternative() {
        val bytes =
            instrumentation.context.assets.open("fixtures/orbit0.mp4").use { it.readBytes() }
        Seed(bytes).use { seed ->
            val first = assess("Dub 720p", stream = Stream.Torrent("f".repeat(40), 0, emptyList()))
            val fast = assess("Dub 720p", stream = Stream.Torrent(seed.hash, 0, emptyList()))
            val canceled = java.util.concurrent.CountDownLatch(1)
            val calls = java.util.concurrent.atomic.AtomicInteger()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitReady(scenario)
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Cinema::class.java]
                    assertNotEquals("internet", vm.get("p2p"))
                    vm.title = Title("local-test", "Локальный тест", "2026")
                    vm.variants = listOf(first, fast)
                    vm.choose(first, true, Voice.DUB, 720)
                    assertEquals(Page.CONSENT, vm.page)
                    vm.startTorrent(first) { swarm ->
                        if (calls.getAndIncrement() == 0) {
                            try {
                                kotlinx.coroutines.awaitCancellation()
                            } finally {
                                canceled.countDown()
                            }
                        } else swarm.local(seed.address)
                    }
                }
                assertTrue(
                    "First source waited for its full 11 second timeout",
                    canceled.await(9, java.util.concurrent.TimeUnit.SECONDS),
                )
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[Cinema::class.java]
                    assertEquals(fast.key, vm.play?.choice?.key)
                    assertEquals(2, calls.get())
                    assertNotEquals("internet", vm.get("p2p"))
                    vm.back()
                }
            }
        }
    }

    private object ViewModelProviderHolder {
        suspend fun find(scenario: ActivityScenario<MainActivity>, key: String): Progress? {
            lateinit var dao: Library
            scenario.onActivity { dao = ViewModelProvider(it)[Cinema::class.java].library }
            return dao.find(key)
        }
    }
}
