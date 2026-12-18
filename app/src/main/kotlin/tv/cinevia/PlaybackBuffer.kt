package tv.cinevia

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import tv.cinevia.core.*

/** One foreground session, including pauses. Only the player reads from the network on startup. */
internal suspend fun Playback.fillAhead(
    context: Context,
    eligible: () -> Boolean,
    status: (Prefetch) -> Unit,
) {
    val reader = window ?: return
    val movie = file ?: return
    if (reader.diskLimit <= 0) return
    val dir = withContext(Dispatchers.IO) { context.cacheDir }
    while (currentCoroutineContext().isActive) {
        if (!eligible()) {
            status(Prefetch.STOPPED)
            delay(250)
            continue
        }
        val epoch = reader.prefetchEpoch
        val before = reader.ahead.remaining
        val result = withContext(Dispatchers.IO) { reader.prefetch(movie, dir, epoch) }
        if (epoch != reader.prefetchEpoch || !eligible()) continue
        status(result)
        when (result) {
            Prefetch.ADDED -> continue
            Prefetch.FULL,
            Prefetch.COMPLETE -> {
                // A full ring needs no disk polling. Wake when the reader moves or seeks.
                while (
                    eligible() && epoch == reader.prefetchEpoch && reader.ahead.remaining == before
                ) delay(250)
            }
            Prefetch.RETRY -> delay(1500)
            Prefetch.STOPPED -> delay(250)
            Prefetch.LOW_SPACE,
            Prefetch.UNAVAILABLE -> delay(10_000)
        }
    }
}

internal data class BufferProgress(val until: Long = 0, val estimated: Boolean = false)

/** Media3 reports time. Extra pieces are bytes, so their duration depends on bitrate. */
internal fun Playback.bufferProgress(player: Player, duration: Long): BufferProgress {
    if (duration <= 0) return BufferProgress()
    val ready = player.bufferedPosition.coerceIn(0L, duration)
    val ahead = window?.ahead ?: return BufferProgress(ready)
    if (ahead.bytes == 0L || ready == duration) return BufferProgress(ready)
    if (ahead.complete) return BufferProgress(duration)
    val ms = ((duration - ready).toDouble() * ahead.bytes / ahead.remaining).toLong()
    return BufferProgress(ready + ms, estimated = true)
}

internal fun downloadLabel(bytesPerSecond: Long, ru: Boolean): String =
    when {
        bytesPerSecond >= 1_000_000 -> {
            val tenths = (bytesPerSecond + 50_000) / 100_000
            val decimal = if (ru) ',' else '.'
            "${tenths / 10}$decimal${tenths % 10} " + if (ru) "МБ/с" else "MB/s"
        }
        bytesPerSecond >= 1_000 -> "${(bytesPerSecond + 500) / 1000} " + if (ru) "КБ/с" else "kB/s"
        else -> "$bytesPerSecond " + if (ru) "Б/с" else "B/s"
    }

internal fun Cinema.bufferLabel(
    progress: BufferProgress,
    position: Long,
    status: Prefetch,
    speed: String,
): String {
    val reserve = clock(progress.until - position)
    val time = if (progress.estimated) "≈ $reserve" else reserve
    val note =
        when (status) {
            Prefetch.ADDED -> tr("Загружаем", "Loading")
            Prefetch.FULL -> tr("Кеш заполнен", "Cache full")
            Prefetch.LOW_SPACE -> tr("Мало места", "Low storage")
            Prefetch.UNAVAILABLE -> tr("Кеш недоступен", "Cache unavailable")
            Prefetch.RETRY -> tr("Ждём данные", "Waiting for data")
            else -> null
        }
    return listOfNotNull(note, tr("Запас ", "Buffered ") + time, "↓ $speed").joinToString("  ·  ")
}

// Going to sleep can stop the activity and release the entire session. Request a bounded
// foreground interval only while building or holding a disk reserve. Never take a wake lock.
@Composable
internal fun PauseScreen(tick: Int) {
    val view = LocalView.current
    LaunchedEffect(view) {
        val original = view.keepScreenOn
        try {
            view.keepScreenOn = true
            delay(20 * 60_000L)
        } finally {
            view.keepScreenOn = original
        }
    }
    var tapped by remember { mutableIntStateOf(0) }
    var dim by remember(tick, tapped) { mutableStateOf(false) }
    LaunchedEffect(tick, tapped) {
        delay(60_000)
        dim = true
    }
    if (dim)
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .85f)).pointerInput(Unit) {
                detectTapGestures { tapped++ }
            }
        )
}
