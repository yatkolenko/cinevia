@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.cinevia

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.cinevia.core.*

@RunWith(AndroidJUnit4::class)
class AudioOutputTest {
    @Test
    fun dolbyDecodesToBothStereoChannels() {
        assumeTrue(BuildConfig.PRIVATE_AUDIO)
        val inst = InstrumentationRegistry.getInstrumentation()
        for (name in listOf("stereo.ac3", "center.eac3")) {
            val file = inst.targetContext.cacheDir.resolve(name)
            inst.context.assets.open("fixtures/" + name).use { from ->
                file.outputStream().use { out -> from.copyTo(out) }
            }
            val decoded = CountDownLatch(1)
            var failure: PlaybackException? = null
            var channels = 0
            var encoding = 0
            var left = 0
            var right = 0
            val tap =
                TeeAudioProcessor(
                    object : TeeAudioProcessor.AudioBufferSink {
                        override fun flush(sampleRateHz: Int, channelCount: Int, pcmEncoding: Int) {
                            channels = channelCount
                            encoding = pcmEncoding
                        }

                        override fun handleBuffer(buffer: ByteBuffer) {
                            if (channels != 2 || encoding != C.ENCODING_PCM_16BIT) return
                            val input = buffer.duplicate().order(ByteOrder.nativeOrder())
                            while (input.remaining() >= 4) {
                                left = maxOf(left, abs(input.short.toInt()))
                                right = maxOf(right, abs(input.short.toInt()))
                            }
                            if (left > 50 && right > 50) decoded.countDown()
                        }
                    }
                )
            lateinit var player: ExoPlayer
            try {
                inst.runOnMainSync {
                    val choice = assess("local", stream = Stream.Direct(file.toURI().toString()))
                    player =
                        newPlayer(
                            inst.targetContext,
                            Playback(Title("local-test", "PCM", "2026"), null, choice),
                            "ru",
                            true,
                            tap,
                        )
                    player.addListener(
                        object : Player.Listener {
                            override fun onPlayerError(error: PlaybackException) {
                                failure = error
                                decoded.countDown()
                            }
                        }
                    )
                    player.prepare()
                    player.play()
                }
                val ready = decoded.await(25, TimeUnit.SECONDS)
                failure?.let { throw it }
                android.util.Log.i("CineviaAudio", "$name channels=$channels peaks=$left/$right")
                assertTrue("$name channels=$channels encoding=$encoding peaks=$left/$right", ready)
                assertEquals(2, channels)
                assertTrue(left > 50 && right > 50)
                if (name == "center.eac3") assertTrue(abs(left - right) <= 3)
            } finally {
                inst.runOnMainSync { player.release() }
                file.delete()
            }
        }
    }
}
