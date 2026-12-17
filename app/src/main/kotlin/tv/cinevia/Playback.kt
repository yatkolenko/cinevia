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
import android.view.Display
import androidx.core.net.toUri
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import tv.cinevia.core.*

data class Playback(
    val title: Title,
    val episode: Episode?,
    val choice: Variant,
    val window: PieceWindow? = null,
    val file: MediaFile? = null,
) {
    val key = progressKey(title, episode, choice.cut)
}

fun capabilities(ctx: Context, slow: Boolean): Ability {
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
            .filter { (key, value) -> value in outs || "audio/" + key.lowercase() in formats }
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

fun newPlayer(ctx: Context, play: Playback, preferred: String): ExoPlayer {
    val factory =
        if (play.window != null) DataSource.Factory { PieceSource(play.window, play.file!!) }
        else
            DefaultDataSource.Factory(
                ctx,
                OkHttpDataSource.Factory(streams)
                    .setUserAgent("cinevia/0.1 (Android TV; https://github.com/yatkolenko)"),
            )
    val player =
        ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(factory)).build()
    val item = MediaItem.Builder()
    fun resource(id: Int) = ("android.resource://" + ctx.packageName + "/" + id).toUri()
    when (val s = play.choice.stream) {
        is Stream.Demo -> {
            item.setUri(resource(reels[s.reel])).setMimeType(MimeTypes.VIDEO_MP4)
            s.endMs?.let {
                item.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setEndPositionMs(it).build()
                )
            }
            item.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(resource(R.raw.captions))
                        .setMimeType(MimeTypes.TEXT_VTT)
                        .setLabel("RU / EN")
                        .setLanguage("ru")
                        .build()
                )
            )
        }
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
