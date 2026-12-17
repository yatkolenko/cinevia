@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.cinevia

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import tv.cinevia.core.*

fun clock(ms: Long): String {
    val n = ms.coerceAtLeast(0) / 1000
    return if (n >= 3600) "%d:%02d:%02d".format(n / 3600, n / 60 % 60, n % 60)
    else "%d:%02d".format(n / 60, n % 60)
}

private data class Track(val group: Tracks.Group, val index: Int) {
    val format
        get() = group.getTrackFormat(index)

    val selected
        get() = group.isTrackSelected(index)

    val title
        get() =
            listOfNotNull(
                    format.label,
                    language(format.language)?.takeUnless { it == "und" }?.uppercase(),
                    format.height.takeIf { it > 0 }?.let { it.toString() + "p" },
                    format.sampleMimeType?.substringAfter('/'),
                    format.channelCount.takeIf { it > 0 }?.let { it.toString() + " ch" },
                )
                .joinToString(" · ")
}

@Composable
fun Watch(vm: Cinema, p: Playback) =
    with(vm) {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val voiceKey = "voice_" + p.title.id
        val preferred = remember { get("lang_" + p.title.id).ifBlank { audio } }
        val player = remember(p) { newPlayer(context, p, preferred) }
        val request = remember { FocusRequester() }
        var menu by remember { mutableStateOf(false) }
        var mode by remember { mutableIntStateOf(0) }
        var video by remember { mutableStateOf(false) }
        var duration by remember { mutableLongStateOf(0) }
        var position by remember { mutableLongStateOf(0) }
        var playing by remember { mutableStateOf(false) }
        var ended by remember { mutableStateOf(false) }
        var options by remember { mutableStateOf(emptyList<Track>()) }
        var countdown by remember { mutableIntStateOf(-1) }
        var notice by remember { mutableStateOf("") }
        var tick by remember { mutableIntStateOf(0) }
        var hud by remember { mutableIntStateOf(0) }
        var showTime by remember { mutableStateOf(false) }
        val nextEpisode = p.title.next(p.episode)
        fun saveNow() {
            if (!video || duration <= 0) return
            val track = player.audioFormat
            save(
                p,
                if (ended) 0 else player.currentPosition,
                duration,
                track?.language,
                track?.label,
            )
        }
        fun togglePlayback() {
            if (ended) {
                player.seekTo(0)
                countdown = -1
                ended = false
            }
            if (player.playWhenReady) player.pause() else player.play()
        }
        fun hide() {
            menu = false
            mode = 0
            request.requestFocus()
        }
        BackHandler(enabled = menu || countdown >= 0) {
            if (countdown >= 0) countdown = -1 else if (mode != 0) mode = 0 else hide()
        }
        DisposableEffect(player) {
            val listener =
                object : Player.Listener {
                    var prepared = false
                    var studioApplied = false

                    override fun onRenderedFirstFrame() {
                        video = true
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (play === p)
                            fail(tr("Ошибка плеера · ", "Playback failed · ") + error.errorCodeName)
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        options =
                            tracks.groups.flatMap { g ->
                                (0 until g.length)
                                    .filter { g.isTrackSupported(it) }
                                    .map { Track(g, it) }
                            }
                        val item =
                            options.find {
                                it.group.type == C.TRACK_TYPE_AUDIO &&
                                    language(it.format.language) == preferred &&
                                    it.format.label == get(voiceKey) &&
                                    get(voiceKey).isNotBlank()
                            }
                        if (!studioApplied && item != null) {
                            studioApplied = true
                            player.trackSelectionParameters =
                                player.trackSelectionParameters
                                    .buildUpon()
                                    .setOverrideForType(
                                        TrackSelectionOverride(
                                            item.group.mediaTrackGroup,
                                            item.index,
                                        )
                                    )
                                    .build()
                        }
                        val a = options.find { it.group.type == C.TRACK_TYPE_AUDIO && it.selected }
                        if (a != null && language(a.format.language) != preferred) {
                            notice =
                                tr("Запрошен ", "Requested ") +
                                    preferred.uppercase() +
                                    tr(", играет ", ", playing ") +
                                    a.title
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playing = isPlaying
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (!playWhenReady) saveNow()
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) {
                            duration = player.duration.coerceAtLeast(0)
                            if (!prepared) {
                                prepared = true
                                val prior = history.firstOrNull { it.key == p.key }
                                if (prior != null && prior.position > 0) {
                                    val resume = resumeAt(prior.position, prior.duration, duration)
                                    if (resume > 0) player.seekTo(resume)
                                    else
                                        notice =
                                            tr(
                                                "Длительность изменилась. Начинаем сначала.",
                                                "Duration changed. Starting at the beginning.",
                                            )
                                }
                                player.play()
                            }
                        }
                        if (state == Player.STATE_ENDED) {
                            ended = true
                            player.pause()
                            saveNow()
                            if (nextEpisode != null) countdown = 7
                            menu = true
                        }
                    }
                }
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) player.pause()
                if (event == Lifecycle.Event.ON_STOP && play === p) {
                    saveNow()
                    back()
                }
            }
            owner.lifecycle.addObserver(observer)
            player.addListener(listener)
            player.prepare()
            onDispose {
                saveNow()
                owner.lifecycle.removeObserver(observer)
                player.removeListener(listener)
                player.release()
            }
        }
        LaunchedEffect(player) {
            request.requestFocus()
            var cycles = 0
            while (true) {
                delay(250)
                position = player.currentPosition
                cycles++
                if (cycles % 16 == 0 && playing) saveNow()
                if (cycles == 120 && !video) {
                    fail(tr("Нет первого кадра за 30 секунд", "No first frame in 30 seconds"))
                    break
                }
            }
        }
        LaunchedEffect(countdown) {
            if (countdown > 0) {
                delay(1000)
                countdown--
            } else if (countdown == 0 && nextEpisode != null) next(nextEpisode)
        }
        LaunchedEffect(tick, menu, mode, playing) {
            if (menu && playing && mode == 0) {
                delay(6500)
                hide()
            }
        }
        LaunchedEffect(notice) {
            if (notice.isNotEmpty()) {
                delay(5500)
                notice = ""
            }
        }
        LaunchedEffect(hud) {
            if (hud > 0) {
                showTime = true
                delay(2200)
                showTime = false
            }
        }
        fun seek(sign: Int, repeat: Int) {
            val step = if (repeat > 12) 60000L else if (repeat > 4) 20000L else 5000L
            if (duration > 0) {
                val target = (player.currentPosition + sign * step).coerceIn(0, duration - 1)
                p.window?.interrupt()
                player.seekTo(target)
                position = target
                hud++
            }
        }
        Box(
            Modifier.fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black)
                .focusRequester(request)
                .onPreviewKeyEvent {
                    val ev = it.nativeKeyEvent
                    val down = ev.action == KeyEvent.ACTION_DOWN
                    if (down) tick++
                    when (ev.keyCode) {
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY,
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                            if (down)
                                when (ev.keyCode) {
                                    KeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
                                    KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
                                    else -> togglePlayback()
                                }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT,
                        KeyEvent.KEYCODE_DPAD_RIGHT ->
                            if (!menu) {
                                if (down)
                                    seek(
                                        if (ev.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1,
                                        ev.repeatCount,
                                    )
                                true
                            } else false
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_DOWN ->
                            if (!menu) {
                                if (!down) menu = true
                                true
                            } else false
                        else -> false
                    }
                }
                .focusable()
        ) {
            AndroidView(
                factory = {
                    PlayerView(it).apply {
                        useController = false
                        isFocusable = false
                        this.player = player
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (!video)
                Label(
                    tr("Подготовка видео…", "Preparing video…"),
                    19,
                    White,
                    true,
                    modifier = Modifier.align(Alignment.Center),
                )
            if (notice.isNotEmpty())
                Label(
                    notice,
                    16,
                    Grass,
                    true,
                    2,
                    Modifier.align(Alignment.TopCenter)
                        .padding(25.dp)
                        .background(Ink)
                        .padding(10.dp),
                )
            if (menu || showTime || (!playing && video)) {
                Column(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Clear, Ink, Ink)))
                        .padding(start = 44.dp, end = 44.dp, bottom = 28.dp, top = 46.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Label(p.title.name + "   " + p.episode?.code.orEmpty(), 22, White, true)
                    val details =
                        options
                            .filter {
                                it.selected &&
                                    it.group.type in listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
                            }
                            .joinToString("   /   ") { it.title }
                    Label(tr("Плеер  ·  ", "Player  ·  ") + details, 15, Quiet)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Label(clock(position), 15)
                        Box(Modifier.weight(1f).height(5.dp).background(Panel)) {
                            Box(
                                Modifier.fillMaxHeight()
                                    .fillMaxWidth(
                                        if (duration > 0)
                                            (position.toFloat() / duration).coerceIn(0f, 1f)
                                        else 0f
                                    )
                                    .background(Grass)
                            )
                        }
                        Label(clock(duration), 15)
                    }
                    if (menu)
                        key(mode, countdown >= 0) {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (countdown >= 0)
                                    Action(
                                        tr("Отменить переход  ·  ", "Cancel next  ·  ") + countdown,
                                        first = true,
                                    ) {
                                        countdown = -1
                                    }
                                if (mode == 0) {
                                    Action(
                                        if (playing) tr("Пауза", "Pause")
                                        else tr("Смотреть", "Play"),
                                        first = countdown < 0,
                                    ) {
                                        togglePlayback()
                                    }
                                    Action("− 10 " + tr("с", "s")) { seek(-2, 0) }
                                    Action("+ 10 " + tr("с", "s")) { seek(2, 0) }
                                    for ((type, label) in
                                        listOf(
                                            C.TRACK_TYPE_AUDIO to tr("Звук", "Audio"),
                                            C.TRACK_TYPE_TEXT to tr("Субтитры", "Subtitles"),
                                            C.TRACK_TYPE_VIDEO to tr("Качество", "Quality"),
                                        )) {
                                        if (options.any { it.group.type == type })
                                            Action(label) { mode = type }
                                    }
                                    if (nextEpisode != null)
                                        Action(nextEpisode.code) { next(nextEpisode) }
                                } else {
                                    val builder =
                                        player.trackSelectionParameters
                                            .buildUpon()
                                            .clearOverridesOfType(mode)
                                    Action(
                                        if (mode == C.TRACK_TYPE_TEXT) tr("Выкл.", "Off")
                                        else tr("Авто", "Auto"),
                                        first = true,
                                    ) {
                                        player.trackSelectionParameters =
                                            builder
                                                .setTrackTypeDisabled(
                                                    mode,
                                                    mode == C.TRACK_TYPE_TEXT,
                                                )
                                                .build()
                                        mode = 0
                                    }
                                    for (track in options.filter { it.group.type == mode }) {
                                        Action(track.title, selected = track.selected) {
                                            if (mode == C.TRACK_TYPE_AUDIO) {
                                                set(voiceKey, track.format.label.orEmpty())
                                                set(
                                                    "lang_" + p.title.id,
                                                    language(track.format.language).orEmpty(),
                                                )
                                            }
                                            player.trackSelectionParameters =
                                                builder
                                                    .setTrackTypeDisabled(mode, false)
                                                    .setOverrideForType(
                                                        TrackSelectionOverride(
                                                            track.group.mediaTrackGroup,
                                                            track.index,
                                                        )
                                                    )
                                                    .build()
                                            mode = 0
                                        }
                                    }
                                }
                            }
                        }
                }
            }
        }
    }
