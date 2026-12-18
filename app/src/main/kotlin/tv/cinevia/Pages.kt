package tv.cinevia

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.delay
import tv.cinevia.core.*

@Composable
fun Detail(vm: Cinema, t: Title) =
    with(vm) {
        Backdrop(t)
        val seasonsFocus = remember { FocusRequester() }
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 52.dp, vertical = 47.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(
                if (t.id == Commons.id) "WIKIMEDIA COMMONS"
                else if (t.series) episode?.label(ru) ?: tr("СЕРИАЛ", "SERIES")
                else tr("ФИЛЬМ", "MOVIE"),
                14,
                Grass,
                true,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (t.poster != null)
                    Cover(t, false, Modifier.size(116.dp, 176.dp).clip(RoundedCornerShape(10.dp)))
                Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Label(t.name, 35, White, true, 2)
                    Label(
                        listOf(
                                t.year,
                                t.genre,
                                t.duration,
                                t.kpLabel(ru),
                                if (t.rating.isEmpty()) "" else "IMDb " + t.rating,
                            )
                            .filter { it.isNotBlank() }
                            .joinToString("   ·   "),
                        15,
                        Quiet,
                        false,
                        2,
                    )
                    Label(detailSummary, 16, White, false, if (t.series) 3 else 5)
                }
            }
            val mark = progressFor(t, episode)?.takeIf { it.position > 0 }
            if (mark != null)
                Label(
                    cutName(Cut.valueOf(mark.cut)) +
                        "   ·   " +
                        clock(mark.position) +
                        " / " +
                        clock(mark.duration),
                    14,
                    Grass,
                )
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                Action(
                    if (mark == null) tr("Смотреть", "Play") else tr("Продолжить", "Resume"),
                    modifier =
                        Modifier.focusProperties {
                            if (t.episodes.isNotEmpty()) down = seasonsFocus
                        },
                    icon = Icons.Default.PlayArrow,
                    first = partFocus == null,
                ) {
                    versions(true)
                }
                Action(tr("Озвучка и качество", "Audio & quality")) { versions(false) }
                Action(
                    if (favorite(t)) tr("В избранном", "Saved") else tr("В избранное", "Favorite"),
                    icon = Icons.Default.Favorite,
                    selected = favorite(t),
                ) {
                    toggle(t)
                }
            }
            if (t.series) {
                val seasons =
                    remember(t.episodes) {
                        t.episodes
                            .filter { it.number > 0 }
                            .groupBy { it.season }
                            .toSortedMap()
                            .toList()
                            .sortedBy { it.first == 0 }
                    }
                if (seasons.isEmpty())
                    Label(tr("Нет вышедших серий", "No released episodes"), 16, Quiet)
                else {
                    val seasonIndex =
                        seasons.indexOfFirst { it.first == episode?.season }.coerceAtLeast(0)
                    val seasonState =
                        rememberLazyListState(initialFirstVisibleItemIndex = seasonIndex)
                    val seasonEpisodes = seasons[seasonIndex].second
                    val marks =
                        remember(t.id, history) {
                            history
                                .filter { it.titleId == t.id }
                                .distinctBy { it.season to it.number }
                                .associateBy { it.season to it.number }
                        }
                    LazyRow(
                        modifier = Modifier.focusRequester(seasonsFocus).focusGroup(),
                        state = seasonState,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(seasons, key = { it.first }) { (season, entries) ->
                            Action(
                                if (season == 0) tr("Спецвыпуски", "Specials")
                                else tr("Сезон ", "Season ") + season,
                                selected = episode?.season == season,
                            ) {
                                if (episode?.season != season) {
                                    val last =
                                        history.firstOrNull {
                                            it.titleId == t.id && it.season == season
                                        }
                                    episode =
                                        entries.firstOrNull { it.number == last?.number }
                                            ?: entries.first()
                                }
                            }
                        }
                    }
                    key(episode?.season) {
                        val episodeState =
                            rememberLazyListState(
                                initialFirstVisibleItemIndex =
                                    seasonEpisodes.indexOf(episode).coerceAtLeast(0)
                            )
                        LazyRow(
                            state = episodeState,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            items(seasonEpisodes, key = { it.suffix }) { e ->
                                val progress = marks[e.season to e.number]
                                val status =
                                    when {
                                        progress == null -> ""
                                        progress.position <= 0 -> "  ✓"
                                        else -> "  ·  " + clock(progress.position)
                                    }
                                val name =
                                    if (
                                        e.title.isBlank() ||
                                            e.season == 0 && e.title == "Серия ${e.number}"
                                    )
                                        e.label(ru, includeSeason = false)
                                    else e.title
                                Action(
                                    name + status,
                                    Modifier.widthIn(max = 230.dp),
                                    selected = e == episode,
                                ) {
                                    episode = e
                                    versions(true)
                                }
                            }
                        }
                    }
                }
            }
            if (!t.series && related.isNotEmpty())
                Shelf(vm, "parts", tr("Другие части", "Other movies in this series"), related)
            if (history.latestFor(t)?.let(::onHome) == true)
                Action(tr("Убрать с главной", "Remove from Home")) {
                    hideContinue(t)
                    back()
                }
        }
    }

fun Cinema.cutName(c: Cut) =
    when (c) {
        Cut.TV -> tr("Расширенная ТВ-версия", "TV extended")
        Cut.EXTENDED -> tr("Расширенная", "Extended")
        Cut.DIRECTOR -> tr("Режиссёрская", "Director’s cut")
        Cut.THEATRICAL -> tr("Прокатная", "Theatrical")
        Cut.FAN -> tr("Фанатский монтаж", "Fan edit")
        Cut.UNKNOWN -> tr("Версия не указана", "Unspecified cut")
    }

fun Cinema.voiceLabel(v: Voice) =
    when (v) {
        Voice.DUB -> tr("Дубляж", "Dub")
        Voice.MULTI -> tr("Многоголосая", "Multi-voice")
        Voice.DUO -> tr("Двухголосая", "Two voices")
        Voice.SOLO -> tr("Одноголосая", "Single voice")
        Voice.ORIGINAL -> tr("Оригинал", "Original")
    }

fun Cinema.editionLabel(e: Edition): String {
    val voice =
        e.voice?.let(::voiceLabel)
            ?: if (e.russian) tr("Русская дорожка", "Russian audio")
            else tr("Звук из файла", "File audio")
    val suffix =
        when (e.cut) {
            Cut.UNKNOWN -> ""
            Cut.DIRECTOR -> tr(" (режиссёрская версия)", " (director’s cut)")
            Cut.EXTENDED -> tr(" (расширенная версия)", " (extended edition)")
            Cut.THEATRICAL -> tr(" (прокатная версия)", " (theatrical cut)")
            Cut.FAN -> tr(" (фанатский монтаж)", " (fan edit)")
            Cut.TV -> tr(" (расширенная ТВ-версия)", " (extended TV cut)")
        }
    return voice + suffix + if (e.russian && e.voice != null && audio != "ru") " · RU" else ""
}

@Composable
fun Versions(vm: Cinema) =
    with(vm) {
        var resolution by remember(variants) { mutableStateOf<Int?>(null) }
        val heights =
            remember(variants, ability) {
                variants
                    .filter { ability.supports(it) && !it.conflict }
                    .mapNotNull { it.height }
                    .distinct()
                    .sortedDescending()
            }
        val options =
            remember(variants, ability, resolution, audio) {
                variants.editions(ability, resolution, audio == "ru")
            }
        val listState = rememberLazyListState()
        LaunchedEffect(resolution) { listState.scrollToItem(0) }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 30.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label(
                title?.name.orEmpty() + episode?.let { "   ·   " + it.label(ru) }.orEmpty(),
                26,
                White,
                true,
                2,
            )
            if (issue.isNotBlank()) Label(issue, 15, Grass, false, 2)
            if (options.isEmpty()) {
                if (issue.isBlank())
                    Label(
                        tr(
                            "Нет совместимых вариантов для этого устройства",
                            "No compatible video for this device",
                        ),
                        17,
                        Quiet,
                    )
                Action(tr("Повторить", "Retry"), first = true) { versions(false) }
                Action(tr("Настройки", "Settings")) { go(Page.SETTINGS) }
            } else {
                val quality =
                    resolution?.let { if (it == 2160) "4K" else it.toString() + "p" }
                        ?: tr("Авто", "Auto")
                if (heights.isNotEmpty()) {
                    Action(tr("Качество · ", "Quality · ") + quality, first = true) {
                        resolution =
                            heights.getOrNull((resolution?.let { heights.indexOf(it) } ?: -1) + 1)
                    }
                }
                Label(tr("Озвучка", "Audio"), 20, White, true)
                Label(
                    tr(
                        "Нажмите ОК для просмотра. Дорожки в плеере — ОК → Звук.",
                        "Press OK to play. For audio tracks use OK → Audio.",
                    ),
                    15,
                    Quiet,
                )
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(options, key = { _, opt -> opt.edition.toString() }) { index, opt
                        ->
                        Action(
                            editionLabel(opt.edition),
                            Modifier.fillMaxWidth(),
                            icon = Icons.Default.PlayArrow,
                            first = heights.isEmpty() && index == 0,
                        ) {
                            choose(opt.first, true, opt.edition.voice, resolution)
                        }
                    }
                }
            }
        }
    }

@Composable
fun Settings(vm: Cinema) =
    with(vm) {
        var url by remember { mutableStateOf("") }
        var expanded by remember { mutableStateOf(false) }
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 52.dp, vertical = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(tr("Настройки", "Settings"), 31, White, true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(tr("Интерфейс  ·  Русский", "Interface  ·  English"), first = true) {
                    set("ui", tr("en", "ru"))
                    reload()
                }
                Action(tr("Звук  ·  ", "Audio  ·  ") + audio.uppercase()) {
                    set("audio", if (audio == "ru") "en" else "ru")
                }
                Action(
                    if (slow) tr("Слабая сеть", "Slow network")
                    else tr("Сеть  ·  Авто", "Network  ·  Auto")
                ) {
                    set("slow", if (slow) "0" else "1")
                }
            }
            Label(tr("Воспроизведение", "Playback"), 21, White, true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(
                    if (stereo) tr("Вывод звука  ·  Стерео PCM", "Audio output  ·  Stereo PCM")
                    else tr("Вывод звука  ·  Системный", "Audio output  ·  System")
                ) {
                    set("output", if (stereo) "device" else "pcm")
                }
                val size = bufferGiB
                Action(
                    tr("Буфер P2P  ·  ", "P2P buffer  ·  ") +
                        if (size == 0) tr("Только память", "Memory only")
                        else tr("до $size ГиБ", "up to $size GiB")
                ) {
                    set(
                        "pauseGiB",
                        when (size) {
                            8 -> "2"
                            2 -> "0"
                            else -> "8"
                        },
                    )
                }
            }
            if (bufferGiB > 0)
                Label(
                    tr(
                        "Видео загружается заранее при просмотре и на паузе. При выходе из плеера кеш удаляется.",
                        "Video loads ahead while playing and paused. Leaving the player clears this cache.",
                    ),
                    14,
                    Quiet,
                    lines = 2,
                )
            Label(
                tr("Видео  ·  ", "Video  ·  ") +
                    (address.toUri().host ?: tr("источник недоступен", "unavailable")),
                16,
                Quiet,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(
                    if (expanded) tr("Скрыть источники", "Hide sources")
                    else tr("Сменить источник", "Change source")
                ) {
                    expanded = !expanded
                }
                if (get("p2p") == "internet")
                    Action(tr("Сбросить согласие P2P", "Reset P2P consent")) { set("p2p", "") }
            }
            if (expanded) {
                (sources + BuildConfig.VIDEO_SOURCE).distinct().forEach { s ->
                    Action(
                        (s.toUri().host ?: "") +
                            if (s == BuildConfig.VIDEO_SOURCE) tr("  ·  основной", "  ·  default")
                            else "",
                        selected = s == address,
                    ) {
                        source(s)
                    }
                }
                Label(
                    tr(
                        "Другой источник  ·  HTTPS-адрес дополнения Stremio",
                        "Another source  ·  HTTPS address of a Stremio add-on",
                    ),
                    16,
                    Quiet,
                )
                Field(
                    url,
                    "https://…/manifest.json",
                    false,
                    Modifier.fillMaxWidth(),
                    { url = it.take(2048) },
                ) {
                    source(url)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Action(tr("Подключить", "Connect")) { source(url) }
                    if (sources.any { it != BuildConfig.VIDEO_SOURCE })
                        Action(tr("Сбросить источники", "Reset sources")) {
                            set("source", "")
                            set("others", "")
                            url = ""
                        }
                }
                if (warning.isNotBlank()) Label(warning, 15, Grass, false, 2)
            }
            Label(
                tr(
                    "Поиск  ·  Cinemeta. Топы  ·  MDBList и JustWatch. Названия и другие части  ·  Wikidata. Для перевода MyMemory получает опубликованное описание фильма. Источник видео получает ID при запросе версий.",
                    "Search  ·  Cinemeta. Charts  ·  MDBList and JustWatch. Names and related films  ·  Wikidata. MyMemory receives public summaries for Russian translation. The video source receives the ID when you request streams.",
                ),
                14,
                Quiet,
                false,
                4,
            )
        }
    }

@Composable
fun Message(vm: Cinema) =
    with(vm) {
        Column(
            Modifier.fillMaxSize().padding(60.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(15.dp, Alignment.CenterVertically),
        ) {
            when (page) {
                Page.CONSENT -> {
                    Label(tr("Обмен данными P2P", "Peer-to-peer transfer"), 28, White, true)
                    Label(
                        tr(
                            "Участники P2P и трекеры увидят ваш внешний IP и идентификатор раздачи. При медленном запуске Cinevia может проверять две раздачи сразу. При просмотре и на паузе видео может загружаться во временный кеш. Согласие действует до сброса в настройках. Используйте только разрешённые материалы.",
                            "Internet peers and trackers can see your public IP and torrent ID. If startup is slow, Cinevia can check two torrents at once. Video may load ahead into temporary storage while playing and paused. Consent is saved until reset in Settings. Use only authorized media.",
                        ),
                        18,
                        Quiet,
                        false,
                        6,
                    )
                    Action(tr("Отмена", "Cancel"), first = true) { back() }
                    Action(tr("Разрешить P2P и смотреть", "Allow P2P and play")) { consent() }
                }
                Page.FILES -> {
                    Label(tr("Выберите видео", "Choose video"), 25, White, true)
                    files.forEachIndexed { i, f -> Action(f.path, first = i == 0) { file(f) } }
                }
                Page.ERROR -> {
                    Label(issue, 21, White, true, 6)
                    Action(tr("Повторить", "Retry"), first = true) { retry() }
                    if (variants.isNotEmpty())
                        Action(tr("Озвучка и качество", "Audio & quality")) { page = Page.VERSIONS }
                    Action(tr("Назад", "Back")) { back() }
                }
                else -> {
                    var seconds by remember(attempt) { mutableIntStateOf(0) }
                    LaunchedEffect(attempt) {
                        while (true) {
                            delay(1000)
                            seconds++
                        }
                    }
                    title?.let { Label(it.name, 28, White, true, 2) }
                    Label(phase + "  ·  " + seconds + tr(" с", " s"), 20, Grass, true)
                    if (attempt > 1)
                        Label(
                            tr("Проверяем запасной вариант", "Checking another option") +
                                " · $attempt/$attempts",
                            16,
                            Quiet,
                        )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (attempt > 0 && variants.isNotEmpty())
                            Action(tr("Озвучка и качество", "Audio & quality"), first = true) {
                                showVersions()
                            }
                        Action(tr("Отмена", "Cancel"), first = attempt == 0) { back() }
                    }
                }
            }
        }
    }
