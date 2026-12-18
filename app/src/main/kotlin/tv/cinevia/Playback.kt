@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.cinevia

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.view.Display
import androidx.media3.common.*
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.audio.*
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import tv.cinevia.core.*

data class Playback(
    val title: Title,
    val episode: Episode?,
    val choice: Variant,
    val window: PieceWindow? = null,
    val file: MediaFile? = null,
    val voice: Voice? = null,
    val resume: Pair<Long, Long>? = null,
) {
    val key = progressKey(title, episode, choice.cut)
    private val httpDownloads = HttpDownloads()
    internal val downloadedBytes
        get() = window?.downloadedBytes ?: httpDownloads.total

    internal fun httpFactory(client: OkHttpClient = streams) =
        OkHttpDataSource.Factory(client)
            .setTransferListener(httpDownloads)
            .setUserAgent("cinevia/0.1 (Android TV; https://github.com/yatkolenko)")
}

// Register only on the HTTP factory. PieceSource reports reads from RAM and disk to Media3 too.
private class HttpDownloads : TransferListener {
    private val bytes = AtomicLong()
    val total
        get() = bytes.get()

    override fun onBytesTransferred(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
        bytesTransferred: Int,
    ) {
        if (isNetwork) bytes.addAndGet(bytesTransferred.toLong())
    }

    override fun onTransferInitializing(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
    ) = Unit

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
}

fun capabilities(
    ctx: Context,
    slow: Boolean,
    stereo: Boolean = BuildConfig.PRIVATE_AUDIO,
): Ability {
    val display =
        ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    val formats =
        MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .codecInfos
            .filterNot { it.isEncoder }
            .flatMap { it.supportedTypes.toList() }
    val codecs =
        mapOf(
                "AVC" to "video/avc",
                "HEVC" to "video/hevc",
                "AV1" to "video/av01",
                "VP9" to "video/x-vnd.on2.vp9",
            )
            .filterValues { it in formats }
            .keys
    val hdrTypes = display.hdrCapabilities?.supportedHdrTypes?.toList().orEmpty()
    val hdr = buildSet {
        if (Display.HdrCapabilities.HDR_TYPE_HDR10 in hdrTypes) {
            add("HDR")
            add("HDR10")
        }
        if (
            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in hdrTypes &&
                "video/dolby-vision" in formats
        )
            add("DV")
    }
    val outs =
        ctx.getSystemService(AudioManager::class.java)
            .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in listOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC) }
            .flatMap { it.encodings.toList() }
    val sound =
        mapOf(
                "AC3" to AudioFormat.ENCODING_AC3,
                "EAC3" to AudioFormat.ENCODING_E_AC3,
                "TrueHD" to AudioFormat.ENCODING_DOLBY_TRUEHD,
                "DTS" to AudioFormat.ENCODING_DTS,
            )
            .filter { (key, value) ->
                (!stereo && value in outs) ||
                    (BuildConfig.PRIVATE_AUDIO && key in setOf("AC3", "EAC3", "DTS", "TrueHD")) ||
                    (if (key == "TrueHD") "audio/true-hd" else "audio/" + key.lowercase()) in
                        formats
            }
            .keys
    val net = ctx.getSystemService(ConnectivityManager::class.java)
    val rate = net.getNetworkCapabilities(net.activeNetwork)?.linkDownstreamBandwidthKbps ?: 0
    return Ability(
        display.supportedModes.maxOfOrNull { it.physicalHeight } ?: 1080,
        codecs,
        hdr,
        sound,
        slow || rate in 1..11999,
    )
}

class PieceSource(private val window: PieceWindow, private val file: MediaFile) :
    BaseDataSource(true) {
    private var current: Uri? = null
    private var offset = 0L
    private var remaining = 0L

    override fun getUri() = current

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.position > file.size) throw IOException("Position outside file")
        current = dataSpec.uri
        offset = dataSpec.position
        remaining = minOf(file.size - offset, dataSpec.length.takeIf { it >= 0 } ?: Long.MAX_VALUE)
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n =
            window.read(
                file,
                this.offset,
                buffer,
                offset,
                minOf(remaining, length.toLong()).toInt(),
            )
        if (n > 0) {
            remaining -= n
            this.offset += n
            bytesTransferred(n)
        }
        return n
    }

    override fun close() {
        if (current != null) {
            current = null
            transferEnded()
        }
    }
}

private val streams =
    OkHttpClient.Builder()
        .connectTimeout(9, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

// A TV box can advertise HDMI passthrough while the display only plays PCM.
// Offer encoded audio to decoders, then mix their decoded output to stereo.
private class TvRenderers(context: Context, val stereo: Boolean, val tap: AudioProcessor?) :
    DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val mode =
            when {
                !BuildConfig.PRIVATE_AUDIO -> EXTENSION_RENDERER_MODE_OFF
                stereo -> EXTENSION_RENDERER_MODE_PREFER
                else -> EXTENSION_RENDERER_MODE_ON
            }
        super.buildAudioRenderers(
            context,
            mode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? {
        if (!stereo)
            return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        val mixer =
            ChannelMixingAudioProcessor().apply {
                // Media3 reads one [left, right] pair per input channel. Its 1.8.0
                // constant-power factory puts a 5.1 center-only tone on the left.
                // Keep stereo unchanged and send dialogue equally to both speakers.
                for (n in 1..8) {
                    val matrix = FloatArray(n * 2)
                    fun mix(channel: Int, left: Float, right: Float) {
                        matrix[channel * 2] = left
                        matrix[channel * 2 + 1] = right
                    }
                    if (n == 1) mix(0, 1f, 1f)
                    else {
                        mix(0, 1f, 0f)
                        mix(1, 0f, 1f)
                        if (n == 3 || n >= 5) mix(2, .707f, .707f) // center
                        if (n >= 6) mix(3, .25f, .25f) // LFE
                        if (n == 7) mix(4, .5f, .5f) // back center
                        if (n == 8) {
                            mix(4, .5f, 0f)
                            mix(5, 0f, .5f)
                        }
                        if (n >= 4) {
                            mix(n - 2, .5f, 0f)
                            mix(n - 1, 0f, .5f)
                        }
                    }
                    val gain = if (n <= 2) 1f else .6f
                    putChannelMixingMatrix(ChannelMixingMatrix(n, 2, matrix).scaleBy(gain))
                }
            }
        val sink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setAudioProcessors(listOfNotNull<AudioProcessor>(mixer, tap).toTypedArray())
                .build()
        return object : ForwardingAudioSink(sink) {
            override fun supportsFormat(format: Format) =
                format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

            override fun getFormatSupport(format: Format) =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                else AudioSink.SINK_FORMAT_UNSUPPORTED

            override fun getFormatOffloadSupport(format: Format) =
                AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
    }
}

fun newPlayer(
    ctx: Context,
    play: Playback,
    preferred: String,
    stereo: Boolean = BuildConfig.PRIVATE_AUDIO,
    tap: AudioProcessor? = null,
): ExoPlayer {
    val factory =
        if (play.window != null) DataSource.Factory { PieceSource(play.window, play.file!!) }
        else DefaultDataSource.Factory(ctx, play.httpFactory())
    val player =
        ExoPlayer.Builder(ctx, TvRenderers(ctx, stereo, tap).setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(12000, 35000, 900, 2400)
                    .setTargetBufferBytes(24 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build()
            )
            .build()
    val item = MediaItem.Builder()
    when (val s = play.choice.stream) {
        is Stream.Direct -> item.setUri(s.url)
        is Stream.Torrent ->
            item.setUri(
                Uri.Builder()
                    .scheme("piece")
                    .authority("local")
                    .appendPath(play.file!!.path.substringAfterLast('/'))
                    .build()
            )
        is Stream.External -> error("External link")
    }
    player.trackSelectionParameters =
        player.trackSelectionParameters.buildUpon().setPreferredAudioLanguage(preferred).build()
    player.setAudioAttributes(AudioAttributes.DEFAULT, true)
    player.setMediaItem(item.build())
    return player
}
