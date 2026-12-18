package tv.cinevia

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

internal fun videoTier(width: Int, height: Int): Int =
    when {
        width >= 3700 || height >= 2070 -> 2160
        width >= 2432 || height >= 1400 -> 1440
        width >= 1824 || height >= 1024 -> 1080
        width >= 1216 || height >= 704 -> 720
        else -> height
    }

internal fun qualityName(tier: Int): String =
    when (tier) {
        2160 -> "4K UHD"
        1440 -> "1440p"
        1080 -> "Full HD · 1080p"
        720 -> "HD · 720p"
        else -> if (tier > 0) "${tier}p" else ""
    }

internal fun seekDistance(repeat: Int, duration: Long): Long =
    when {
        repeat >= 30 -> (duration / 40).coerceIn(30000L, 300000L)
        repeat >= 12 -> 60000L
        repeat >= 4 -> 20000L
        else -> 5000L
    }

/** Hovering over a new time never opens a new network connection. */
@Composable
internal fun Timeline(
    position: Long,
    buffered: Long,
    duration: Long,
    enabled: Boolean,
    russian: Boolean,
    preview: Long?,
    onPreview: (Long?) -> Unit,
    onCommit: (Long) -> Unit,
    onFocus: (Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val display = preview ?: position
    val currentPreview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val active = (focused && enabled) || preview != null
    val title = if (russian) "Перемотка" else "Seek"
    Column {
        if (focused && enabled)
            Label(
                if (russian) "← →  Выбрать время     ОК  Перейти     Назад  Отменить"
                else "← →  Choose time     OK  Seek     Back  Cancel",
                14,
                Grass,
                true,
            )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label(clock(display), 16, if (active) Grass else White, true)
            Canvas(
                Modifier.weight(1f)
                    .height(36.dp)
                    .semantics {
                        contentDescription = title
                        if (enabled) {
                            progressBarRangeInfo =
                                ProgressBarRangeInfo(display.toFloat(), 0f..duration.toFloat())
                            setProgress { value ->
                                commit(value.toLong())
                                true
                            }
                        }
                    }
                    .onFocusChanged {
                        if (focused && !it.isFocused) currentPreview(null)
                        focused = it.isFocused
                        onFocus(focused)
                    }
                    .onPreviewKeyEvent { key ->
                        if (!enabled) return@onPreviewKeyEvent false
                        val event = key.nativeKeyEvent
                        when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT,
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (event.action == KeyEvent.ACTION_DOWN) {
                                    val sign =
                                        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                                    currentPreview(
                                        (display + sign * seekDistance(event.repeatCount, duration))
                                            .coerceIn(0L, duration - 1)
                                    )
                                }
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_CENTER,
                            KeyEvent.KEYCODE_ENTER -> {
                                if (event.action == KeyEvent.ACTION_UP) commit(display)
                                true
                            }
                            else -> false
                        }
                    }
                    .focusable(enabled)
                    .pointerInput(enabled, duration) {
                        if (!enabled) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            fun time(x: Float) =
                                ((x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f) *
                                        (duration - 1))
                                    .toLong()
                            down.consume()
                            currentPreview(time(down.position.x))
                            while (true) {
                                val change =
                                    awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                if (change == null || change.isConsumed) {
                                    currentPreview(null)
                                    break
                                }
                                val target = time(change.position.x)
                                change.consume()
                                if (!change.pressed) {
                                    commit(target)
                                    break
                                }
                                currentPreview(target)
                            }
                        }
                    }
            ) {
                fun x(ms: Long) =
                    size.width * (ms.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
                val center = size.height / 2
                val stroke = (if (active) 6.dp else 4.dp).toPx()
                fun line(
                    from: Float,
                    to: Float,
                    color: androidx.compose.ui.graphics.Color,
                    width: Float,
                ) {
                    if (to > from)
                        drawLine(
                            color,
                            Offset(from, center),
                            Offset(to, center),
                            width,
                            StrokeCap.Round,
                        )
                }
                line(0f, size.width, White.copy(alpha = .26f), stroke * .75f)
                // Moving the thumb previews a seek. The actual playback and buffer stay put.
                line(x(position), x(buffered), White, stroke + 2.dp.toPx())
                line(0f, x(position), Grass, stroke + 1.dp.toPx())
                if (active) drawCircle(Ink, 11.dp.toPx(), Offset(x(display), center))
                drawCircle(Grass, (if (active) 9.dp else 6.dp).toPx(), Offset(x(display), center))
            }
            Label(clock(duration), 15)
        }
    }
}
