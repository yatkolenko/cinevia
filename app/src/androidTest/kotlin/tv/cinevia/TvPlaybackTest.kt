package tv.cinevia

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import tv.cinevia.core.*

private const val PIECE = 65536

private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-1").digest(data)

/** The fixture only accepts connections on loopback. Metadata and media come from this APK. */
private class Seed(private val data: ByteArray) : Closeable {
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
                            data.copyOfRange(start, start + b.int)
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

    private fun visible(text: String) {
        assertTrue("Missing " + text, device.wait(Until.hasObject(By.textContains(text)), 15000))
    }

    @Test
    fun remotePlaysSeeksAndRestoresFocus() {
        ActivityScenario.launch(MainActivity::class.java).use {
            visible("За орбитой")
            device.waitForIdle()
            if (device.hasObject(By.text("Продолжить"))) device.pressDPadDown()
            device.pressDPadDown()
            device.pressDPadRight()
            device.pressDPadCenter()
            visible("В избранное")
            device.pressDPadCenter()
            Thread.sleep(2500)
            device.pressDPadRight()
            device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
            device.pressDPadCenter()
            visible("720p")
            visible("Звук")
            device.pressBack()
            device.waitForIdle()
            device.pressBack()
            visible("В избранное")
            device.pressBack()
            visible("Фильмы")
            device.waitForIdle()
            device.pressDPadCenter()
            visible("Свет маяка")
        }
    }

    @Test
    fun media3PlaysAndSeeksLoopbackPieces() {
        val bytes =
            instrumentation.targetContext.resources.openRawResource(R.raw.orbit0).use {
                it.readBytes()
            }
        Seed(bytes).use { seed ->
            val swarm = Swarm(seed.hash, emptyList())
            val info = runBlocking { swarm.local(seed.address) }
            PieceWindow(info, swarm, 2 * PIECE).use { window ->
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    visible("За орбитой")
                    val t = demoTitles(true).first().copy(id = "local-test")
                    val v = assess("720p", stream = Stream.Torrent(seed.hash, 0, emptyList()))
                    scenario.onActivity { activity ->
                        val vm = ViewModelProvider(activity)[Cinema::class.java]
                        vm.title = t
                        vm.play = Playback(t, null, v, window, info.files.single())
                        vm.page = Page.PLAYER
                    }
                    Thread.sleep(3000)
                    device.pressKeyCode(KeyEvent.KEYCODE_MEDIA_PAUSE)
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

    private object ViewModelProviderHolder {
        suspend fun find(scenario: ActivityScenario<MainActivity>, key: String): Progress? {
            lateinit var dao: Library
            scenario.onActivity { dao = ViewModelProvider(it)[Cinema::class.java].library }
            return dao.find(key)
        }
    }
}
