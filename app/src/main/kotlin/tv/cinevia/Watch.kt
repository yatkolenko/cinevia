@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.cinevia

import android.os.SystemClock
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

    val tier
        get() = videoTier(format.width, format.height)

    val title
        get() =
            with(format) {
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    val hdr =
                        when {
                            sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
                            colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "HDR"
                            colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "HLG"
                            else -> null
                        }
                    listOfNotNull(
                            qualityName(tier).ifBlank { null },
                            if (width > 0 && height > 0) "$width × $height" else null,
                            hdr,
                        )
                        .joinToString(" · ")
                        .ifBlank { "Video" }
                } else {
                    val voice =
                        label?.takeIf {
                            it.length in 1..45 &&
                                !it.contains(".mkv", true) &&
                                it.count { c -> c == '.' } < 4
                        }
                    val codec =
                        when (sampleMimeType) {
                            MimeTypes.AUDIO_AC3 -> "AC-3"
                            MimeTypes.AUDIO_E_AC3,
                            MimeTypes.AUDIO_E_AC3_JOC -> "E-AC-3"
                            MimeTypes.AUDIO_AAC -> "AAC"
                            MimeTypes.AUDIO_DTS,
                            MimeTypes.AUDIO_DTS_HD -> "DTS"
                            else ->
                                sampleMimeType?.substringAfter('/')?.uppercase()?.takeIf {
                                    it.length <= 10
                                }
                        }
                    listOfNotNull(
                            voice,
                            tv.cinevia.core
                                .language(language)
                                ?.takeUnless { it == "und" }
                                ?.uppercase(),
                            codec,
                            when (channelCount) {
                                1 -> "1.0"
                                2 -> "2.0"
                                6 -> "5.1"
                                8 -> "7.1"
                                else -> null
                            },
                        )
                        .joinToString(" · ")
                        .ifBlank { "#${index+1}" }
                }
            }
}

@Composable
fun Watch(vm: Cinema, p: Playback) =
    with(vm) {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val voiceKey = "voice_" + p.title.id
        val preferred =
            remember(p) {
                if (
                    p.voice != null &&
                        p.voice != Voice.ORIGINAL &&
                        p.choice.audio in setOf(Audio.HINT, Audio.RU)
                )
                    "ru"
                else get("lang_" + p.title.id).ifBlank { audio }
            }
        val useStereo = remember(p) { stereo }
        val player = remember(p) { newPlayer(context, p, preferred, useStereo) }
        val rate =
            remember(player) { DownloadRate(SystemClock.elapsedRealtime(), p.downloadedBytes) }
        var bytesPerSecond by remember(player) { mutableLongStateOf(0) }
        var preview by remember { mutableStateOf<Long?>(null) }
        var buffer by remember(player) { mutableStateOf(BufferProgress()) }
        var paused by remember(player) { mutableStateOf(false) }
        var fill by remember(player) { mutableStateOf(Prefetch.STOPPED) }
        fun stopFill() {
            p.window?.stopPrefetch()
            fill = Prefetch.STOPPED
        }
        var seeking by remember { mutableStateOf(false) }
        var seekable by remember { mutableStateOf(false) }
        var appVolume by remember { mutableIntStateOf(100) }
        var currentVoice by remember(p) { mutableStateOf(p.voice) }
        val otherQualities =
            remember(p, variants, currentVoice) {
                variants.qualityChoices(p.choice, ability, currentVoice)
            }
        val request = remember { FocusRequester() }
        var menu by remember { mutableStateOf(false) }
        var mode by remember { mutableIntStateOf(0) }
        var video by remember { mutableStateOf(false) }
        var preparingSeconds by remember { mutableIntStateOf(0) }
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
        val nextEpisode = remember(p) { p.title.next(p.episode) }
        val previousEpisode = remember(p) { p.title.previous(p.episode) }
        fun saveNow() {
            if (!video || duration <= 0) return
            val track = player.audioFormat
            save(
                p,
                if (ended) 0 else player.currentPosition,
                duration,
                track?.language,
                track?.label,
                completed = ended,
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
            preview = null
            seeking = false
            menu = false
            mode = 0
            request.requestFocus()
        }
        BackHandler(enabled = menu || countdown >= 0) {
            when {
                preview != null -> preview = null
                countdown >= 0 -> countdown = -1
                mode != 0 -> mode = 0
                else -> hide()
            }
        }
        DisposableEffect(player) {
            val listener =
                object : Player.Listener {
                    var prepared = false
                    var studioApplied = false
                    var checkedVoice = false

                    override fun onRenderedFirstFrame() {
                        video = true
                        rendered(p)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (play === p)
                            playbackFailed(
                                p,
                                video,
                                tr("Ошибка плеера · ", "Playback failed · ") + error.errorCodeName,
                            )
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        options =
                            tracks.groups.flatMap { g ->
                                (0 until g.length)
                                    .filter { g.isTrackSupported(it) }
                                    .map { Track(g, it) }
                            }
                        val tracksForLanguage =
                            options.filter {
                                it.group.type == C.TRACK_TYPE_AUDIO &&
                                    language(it.format.language) == preferred
                            }
                        val item =
                            when (val voice = p.voice) {
                                null ->
                                    tracksForLanguage.find {
                                        it.format.label == get(voiceKey) &&
                                            get(voiceKey).isNotBlank()
                                    }
                                Voice.ORIGINAL ->
                                    options.find {
                                        it.group.type == C.TRACK_TYPE_AUDIO &&
                                            voice in voiceTags(it.format.label.orEmpty())
                                    }

                                else ->
                                    tracksForLanguage.firstOrNull {
                                        voice in voiceTags(it.format.label.orEmpty())
                                    }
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
                        if (a != null && p.voice != null && !checkedVoice) {
                            checkedVoice = true
                            if (item == null)
                                notice =
                                    tr(
                                        "Не удалось подтвердить озвучку. Выбор дорожки — ОК → Звук.",
                                        "Audio label unconfirmed. Select a track with OK → Audio.",
                                    )
                        } else if (
                            a != null &&
                                p.voice != Voice.ORIGINAL &&
                                language(a.format.language) != preferred
                        ) {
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
                        paused = !playWhenReady
                        if (paused) saveNow()
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) {
                            duration = player.duration.coerceAtLeast(0)
                            seekable = player.isCurrentMediaItemSeekable
                            if (!prepared) {
                                prepared = true
                                val prior = history.firstOrNull { it.key == p.key }
                                val point = p.resume ?: prior?.let { it.position to it.duration }
                                if (point != null && point.first > 0 && seekable) {
                                    val resume = resumeAt(point.first, point.second, duration)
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
                if (event == Lifecycle.Event.ON_PAUSE) {
                    stopFill()
                    player.pause()
                }
                if (event == Lifecycle.Event.ON_STOP && play === p) {
                    saveNow()
                    back()
                }
            }
            owner.lifecycle.addObserver(observer)
            player.addListener(listener)
            player.prepare()
            onDispose {
                stopFill()
                saveNow()
                owner.lifecycle.removeObserver(observer)
                player.removeListener(listener)
                player.release()
            }
        }
        LaunchedEffect(player, owner) {
            p.fillAhead(
                context,
                eligible = {
                    video &&
                        !ended &&
                        (!player.isLoading || p.window?.canPrefetchWhileLoading == true) &&
                        player.playbackState == Player.STATE_READY &&
                        play === p &&
                        owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                },
            ) {
                fill = it
            }
        }
        LaunchedEffect(player) {
            request.requestFocus()
            var cycles = 0
            while (true) {
                delay(250)
                if (menu || showTime || !playing) {
                    position = player.currentPosition
                    buffer = p.bufferProgress(player, duration)
                    seekable = player.isCurrentMediaItemSeekable
                }
                cycles++
                if (cycles % 2 == 0)
                    bytesPerSecond =
                        rate.bytesPerSecond(SystemClock.elapsedRealtime(), p.downloadedBytes)
                if (!video && cycles % 4 == 0) preparingSeconds = cycles / 4
                if (cycles % 16 == 0 && playing) saveNow()
                if (cycles == 120 && !video) {
                    playbackFailed(
                        p,
                        false,
                        tr("Нет первого кадра за 30 секунд", "No first frame in 30 seconds"),
                    )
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
        LaunchedEffect(tick, menu, mode, playing, seeking, preview != null) {
            if (menu && playing && mode == 0 && !seeking && preview == null) {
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
        fun commitSeek(time: Long) {
            preview = null
            if (duration <= 0 || !player.isCurrentMediaItemSeekable) return
            val target = time.coerceIn(0, duration - 1)
            if (target < player.currentPosition || target > player.bufferedPosition) {
                p.window?.interrupt()
                fill = Prefetch.STOPPED
            }
            buffer = BufferProgress(target)
            countdown = -1
            ended = false
            player.seekTo(target)
            position = target
            hud++
        }
        fun seek(sign: Int, repeat: Int) {
            if (duration <= 0 || !player.isCurrentMediaItemSeekable) return
            commitSeek(player.currentPosition + sign * seekDistance(repeat, duration))
        }
        LaunchedEffect(preview, menu) {
            val time = preview
            if (!menu && time != null) {
                delay(240)
                commitSeek(time)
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
                                if (down && duration > 0 && player.isCurrentMediaItemSeekable) {
                                    val sign =
                                        if (ev.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                                    preview =
                                        ((preview ?: player.currentPosition) +
                                                sign * seekDistance(ev.repeatCount, duration))
                                            .coerceIn(0L, duration - 1)
                                    hud++
                                }
                                true
                            } else false
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_DOWN ->
                            if (!menu) {
                                if (!down) {
                                    preview?.let { time -> commitSeek(time) }
                                    position = player.currentPosition
                                    buffer = p.bufferProgress(player, duration)
                                    menu = true
                                }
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
                        setOnClickListener {
                            if (menu) hide()
                            else {
                                position = player.currentPosition
                                menu = true
                            }
                        }
                        this.player = player
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (!video)
                Label(
                    (if (p.window != null)
                        tr("Получаем видео от участников P2P", "Buffering from P2P peers")
                    else tr("Загружаем видео", "Buffering video")) +
                        "  ·  " +
                        preparingSeconds +
                        tr(" с", " s"),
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(
                            p.title.name,
                            22,
                            White,
                            true,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        p.episode?.let { Label("   ·   " + it.label(ru), 18, White, true) }
                    }
                    val details =
                        remember(options, useStereo) {
                            val videoTrack =
                                options.firstOrNull {
                                    it.selected && it.group.type == C.TRACK_TYPE_VIDEO
                                }
                            val sound =
                                options.firstOrNull {
                                    it.selected && it.group.type == C.TRACK_TYPE_AUDIO
                                }
                            listOfNotNull(
                                    videoTrack?.title,
                                    sound?.title,
                                    if (sound != null && useStereo) "PCM 2.0" else null,
                                )
                                .joinToString("   /   ")
                        }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Label(details, 15, Quiet, modifier = Modifier.weight(1f))
                        if (duration > 0 && !ended)
                            Label(
                                bufferLabel(
                                    buffer,
                                    position,
                                    if (paused) fill else Prefetch.STOPPED,
                                    remember(bytesPerSecond, ru) {
                                        downloadLabel(bytesPerSecond, ru)
                                    },
                                ),
                                15,
                                White,
                                true,
                            )
                    }
                    Timeline(
                        position,
                        buffer.until,
                        duration,
                        seekable && duration > 0 && mode == 0,
                        ru,
                        preview,
                        { preview = it },
                        { commitSeek(it) },
                        { seeking = it },
                    )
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
                                    if (seekable) {
                                        Action("− 10 " + tr("с", "s")) { seek(-2, 0) }
                                        Action("+ 10 " + tr("с", "s")) { seek(2, 0) }
                                    }
                                    for ((type, label) in
                                        listOf(
                                            C.TRACK_TYPE_AUDIO to tr("Звук", "Audio"),
                                            C.TRACK_TYPE_TEXT to tr("Субтитры", "Subtitles"),
                                            C.TRACK_TYPE_VIDEO to tr("Качество", "Quality"),
                                        )) {
                                        if (options.any { it.group.type == type })
                                            Action(label) { mode = type }
                                    }
                                    if (previousEpisode != null)
                                        Action(
                                            previousEpisode.jumpLabel(
                                                p.episode,
                                                ru,
                                                previous = true,
                                            )
                                        ) {
                                            next(previousEpisode)
                                        }
                                    if (nextEpisode != null)
                                        Action(
                                            nextEpisode.jumpLabel(p.episode, ru, previous = false)
                                        ) {
                                            next(nextEpisode)
                                        }
                                } else {
                                    val builder =
                                        player.trackSelectionParameters
                                            .buildUpon()
                                            .clearOverridesOfType(mode)
                                    val tracks = options.filter { it.group.type == mode }
                                    if (mode == C.TRACK_TYPE_AUDIO) {
                                        Action("− 10%") {
                                            appVolume = (appVolume - 10).coerceAtLeast(0)
                                            player.volume = appVolume / 100f
                                        }
                                        Label(
                                            tr("Громкость", "Volume") + "  $appVolume%",
                                            15,
                                            White,
                                            modifier = Modifier.align(Alignment.CenterVertically),
                                        )
                                        Action("+ 10%") {
                                            appVolume = (appVolume + 10).coerceAtMost(100)
                                            player.volume = appVolume / 100f
                                        }
                                    }
                                    if (mode == C.TRACK_TYPE_VIDEO && tracks.size == 1) {
                                        val active = tracks.first()
                                        Action(
                                            tr("Сейчас  ·  ", "Current  ·  ") + active.title,
                                            first = true,
                                            selected = true,
                                        ) {
                                            mode = 0
                                        }
                                        for ((height, option) in otherQualities) {
                                            if (height != active.tier)
                                                Action(qualityName(height)) {
                                                    saveNow()
                                                    changeQuality(
                                                        p,
                                                        option,
                                                        player.currentPosition,
                                                        duration,
                                                        currentVoice,
                                                    )
                                                }
                                        }
                                        if (otherQualities.keys.none { it != active.tier }) {
                                            Label(
                                                tr(
                                                    "Доступно одно качество",
                                                    "Only one resolution available",
                                                ),
                                                15,
                                                Quiet,
                                                modifier =
                                                    Modifier.align(Alignment.CenterVertically),
                                            )
                                        }
                                    } else {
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
                                        for (track in tracks) {
                                            Action(track.title, selected = track.selected) {
                                                if (mode == C.TRACK_TYPE_AUDIO) {
                                                    currentVoice =
                                                        voiceTags(track.format.label.orEmpty())
                                                            .singleOrNull()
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
            if (
                paused &&
                    !ended &&
                    fill != Prefetch.STOPPED &&
                    (fill == Prefetch.ADDED || (p.window?.ahead?.bytes ?: 0) > 0)
            ) {
                PauseScreen(tick)
            }
        }
    }
