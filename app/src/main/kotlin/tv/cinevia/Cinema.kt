package tv.cinevia

import android.app.Application
import android.database.sqlite.SQLiteFullException
import androidx.compose.runtime.*
import androidx.core.net.toUri
import androidx.datastore.preferences.core.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.cinevia.core.*

enum class Page {
    HOME,
    SEARCH,
    SAVED,
    HISTORY,
    CHART,
    SETTINGS,
    DETAIL,
    VERSIONS,
    CONSENT,
    FILES,
    WAIT,
    PLAYER,
    ERROR,
}

class Cinema(app: Application) : AndroidViewModel(app) {
    private val catalog = Catalog(cacheDir = app.cacheDir.resolve("catalog"))
    private val ratings = KinoRatings(app.cacheDir.resolve("ratings"))
    private var scores = emptyMap<String, Double>()
    private val charts = MovieCharts(catalog = catalog)
    var feeds by mutableStateOf<Map<HomeFeed, List<Title>>>(emptyMap())
    var chartFeed by mutableStateOf(HomeFeed.MONTH)
    var related by mutableStateOf(emptyList<Title>())
    private var relatedJob: Job? = null
    private var chartJob: Job? = null

    private data class ParentFilm(
        val movie: Title,
        val summary: String,
        val parts: List<Title>,
        val selectedId: String,
        val mark: Progress?,
    )

    private val parents = ArrayDeque<ParentFilm>()
    var partFocus by mutableStateOf<String?>(null)
        private set

    var openingDetails = false
        private set

    var phase by mutableStateOf("")
    var peerCount by mutableIntStateOf(0)
    var attempt by mutableIntStateOf(0)
    var attempts by mutableIntStateOf(0)
    private var ratingJob: Job? = null
    private val store = app.preferences
    private val db = Room.databaseBuilder(app, CinemaDb::class.java, "library.db").build()
    val library = db.library()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writes = Channel<Pair<Saved, Progress>>(Channel.UNLIMITED)
    var prefs by mutableStateOf(emptyPreferences())
    val ru
        get() = get("ui") != "en"

    val audio
        get() = get("audio").ifEmpty { "ru" }

    val stereo
        get() =
            get("output").ifEmpty { if (BuildConfig.PRIVATE_AUDIO) "pcm" else "device" } == "pcm"

    // Retain the existing preference so memory-only devices stay opted out.
    val bufferGiB
        get() =
            when (get("pauseGiB")) {
                "0" -> 0
                "2" -> 2
                else -> 8
            }

    val slow
        get() = get("slow") == "1"

    val address
        get() = get("source").ifBlank { BuildConfig.VIDEO_SOURCE }

    val sources
        get() = (listOf(address) + get("others").lines()).filter { it.isNotBlank() }.distinct()

    var saved by mutableStateOf(emptyList<Saved>())
    var history by mutableStateOf(emptyList<Progress>())
    var page by mutableStateOf(Page.HOME)
    var root by mutableStateOf(Page.HOME)
    var focus by mutableStateOf("")
    var ready by mutableStateOf(false)
    var title by mutableStateOf<Title?>(null)
    var episode by mutableStateOf<Episode?>(null)
    var searchMovies by mutableStateOf(emptyList<Title>())
    var searchSeries by mutableStateOf(emptyList<Title>())
    var searching by mutableStateOf(false)
    var searchError by mutableStateOf("")
    var detailSummary by mutableStateOf("")
    var libraryTitles by mutableStateOf(emptyMap<String, Title>())
    private var detailJob: Job? = null
    private var homeJob: Job? = null
    private var libraryJob: Job? = null
    private var historyChoice: Progress? = null
    private var chartFocus = ""
    private val addonClient = JsonClient()
    private var addon: Pair<String, Addon>? = null
    var loading by mutableStateOf(false)
    var warning by mutableStateOf("")
    var issue by mutableStateOf("")
    var variants by mutableStateOf(emptyList<Variant>())
    var selected by mutableStateOf<Variant?>(null)
    var files by mutableStateOf(emptyList<MediaFile>())
    var play by mutableStateOf<Playback?>(null)
    var ability by mutableStateOf(Ability())
    var query by mutableStateOf("")
    private var pending: Job? = null
    private var swarm: Swarm? = null
    private var window: PieceWindow? = null
    private var returnTo = Page.DETAIL
    private var settingsFrom = Page.HOME
    private var settingsRussian = true
    private var searchJob: Job? = null

    val current
        get() = title?.let { it.key(episode) }.orEmpty()

    val pinned
        get() = get("pick2_" + current)

    fun tr(a: String, b: String) = if (ru) a else b

    fun get(k: String) = prefs[stringPreferencesKey(k)].orEmpty()

    fun set(k: String, v: String) {
        val key = stringPreferencesKey(k)
        prefs = prefs.toMutablePreferences().apply { this[key] = v }
        viewModelScope.launch { store.edit { it[key] = v } }
    }

    init {
        io.launch {
            try {
                for ((row, mark) in writes) {
                    try {
                        library.record(row, mark)
                    } catch (_: SQLiteFullException) {
                        withContext(Dispatchers.Main) {
                            warning =
                                tr(
                                    "Недостаточно места для истории",
                                    "Insufficient space to save progress",
                                )
                        }
                    }
                }
            } finally {
                db.close()
            }
        }
        viewModelScope.launch {
            library.all().collect { rows ->
                val next = rows.filter { it.demo == null }
                val changed = next.map { it.id to it.name } != saved.map { it.id to it.name }
                saved = next
                if (changed) refreshLibrary()
            }
        }
        viewModelScope.launch {
            library.progress().collect {
                history =
                    it.filterNot { p -> p.titleId.startsWith("demo") || p.titleId == "local-test" }
            }
        }
        viewModelScope.launch {
            prefs = store.data.first()
            withContext(Dispatchers.IO) {
                catalog.restoreNames()
                scores = ratings.saved()
                FilmSelection.byId.size
            }
            ready = true
            reload()
        }
    }

    private fun refreshLibrary() {
        libraryJob?.cancel()
        val russian = ru
        val rows = saved.map { if (it.id == Commons.id) Commons.title(russian) else it.title() }
        libraryTitles = rows.associate { it.id to catalog.localized(it, russian) }
        if (rows.isEmpty() || !ready) return
        libraryJob =
            viewModelScope.launch {
                val result =
                    withContext(Dispatchers.Default) {
                        val missing =
                            rows.filter {
                                it.id != Commons.id &&
                                    (if (russian) !it.name.any { c -> c in 'А'..'я' }
                                    else it.name.any { c -> c in 'А'..'я' })
                            }
                        if (missing.isNotEmpty()) catalog.translate(missing.take(50), russian)
                        rows.associate { it.id to catalog.localized(it, russian) }
                    }
                libraryTitles = result
            }
    }

    private suspend fun loadFeed(
        feed: HomeFeed,
        russian: Boolean,
        ratings: Map<String, Double>,
    ): List<Title> =
        try {
            withTimeoutOrNull(6500) {
                    when (feed) {
                        HomeFeed.BEST -> FilmSelection.rated(russian, ratings)
                        HomeFeed.RECENT -> catalog.releases(russian)
                        HomeFeed.SERIES -> catalog.list(true, "", russian)
                        else -> charts.top(requireNotNull(feed.period), russian)
                    }
                }
                .orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

    private fun loadHome() {
        homeJob?.cancel()
        chartJob?.cancel()
        val russian = ru
        val snapshot = scores
        feeds = emptyMap()
        loading = true
        warning = ""
        homeJob =
            viewModelScope.launch {
                val rows =
                    withContext(Dispatchers.Default) {
                        val results =
                            HomeFeed.entries
                                .map { feed -> async { feed to loadFeed(feed, russian, snapshot) } }
                                .awaitAll()
                                .toMap()
                        // Translate previews together. A missing translation never changes a rank.
                        if (russian)
                            catalog.translate(results.values.flatMap { it.take(PREVIEW_SIZE) })
                        results.mapValues { (_, list) ->
                            list.map { catalog.localized(it, russian) }
                        }
                    }
                val missing = rows.filterValues { it.isEmpty() }.keys
                if (missing.isNotEmpty())
                    warning =
                        tr("Не удалось загрузить ", "Couldn't load ") +
                            missing.joinToString { heading(it, true) }
                feeds = rows
                loading = false
            }
    }

    fun reload() {
        detailJob?.cancel()
        searchMovies = emptyList()
        searchSeries = emptyList()
        loadHome()
        refreshLibrary()
        searchJob?.cancel()
        val russian = ru
        searchJob =
            viewModelScope.launch {
                snapshotFlow { query.trim() }
                    .distinctUntilChanged()
                    .onEach {
                        searchError = ""
                        searching = it.isNotBlank()
                        if (it.isBlank()) {
                            searchMovies = emptyList()
                            searchSeries = emptyList()
                        }
                    }
                    .latestSearch { term ->
                        if (term.isNotBlank()) {
                            val matches = FilmSelection.search(term, russian)
                            if (matches.isNotEmpty() && query.trim() == term) {
                                searchMovies = matches
                                searchSeries = emptyList()
                                searching = false
                            }
                            val parts =
                                withContext(Dispatchers.Default) {
                                    listOf(false, true)
                                        .map { kind ->
                                            async {
                                                try {
                                                    catalog.list(kind, term, russian)
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    null
                                                }
                                            }
                                        }
                                        .awaitAll()
                                }
                            ensureActive()
                            if (query.trim() != term) return@latestSearch
                            if (parts.any { it == null })
                                searchError =
                                    tr(
                                        "Не удалось загрузить часть результатов. Проверьте сеть.",
                                        "Some results could not be loaded. Check your connection.",
                                    )
                            val films = (matches + parts[0].orEmpty()).distinctBy { it.id }
                            val series = parts[1].orEmpty()
                            val localized =
                                withContext(Dispatchers.Default) {
                                    if (russian) catalog.translate(films + series)
                                    films.map { catalog.localized(it, russian) } to
                                        series.map { catalog.localized(it, russian) }
                                }
                            if (query.trim() == term) {
                                searchMovies = localized.first
                                searchSeries = localized.second
                                searching = false
                            }
                        }
                    }
                    .collect()
            }
    }

    fun chart(feed: HomeFeed) {
        chartFeed = feed
        chartFocus = focus
        focus = "chart0"
        page = Page.CHART
        root = Page.CHART
        chartJob?.cancel()
        val films = feeds[feed].orEmpty()
        if (ru && films.size > PREVIEW_SIZE)
            chartJob =
                viewModelScope.launch {
                    val localized =
                        withContext(Dispatchers.Default) {
                            catalog.translate(films.drop(PREVIEW_SIZE))
                            films.map { catalog.localized(it) }
                        }
                    if (feeds[feed] === films) feeds = feeds + (feed to localized)
                }
    }

    fun source(url: String) {
        val base = url.trim().trimEnd('/').removeSuffix("/manifest.json")
        val uri = base.toUri()
        if (
            uri.scheme != "https" ||
                uri.host.isNullOrEmpty() ||
                uri.userInfo != null ||
                uri.query != null ||
                uri.fragment != null
        ) {
            warning =
                tr(
                    "Нужен адрес HTTPS без логина, запроса и фрагмента",
                    "Enter an HTTPS base without credentials, query or fragment",
                )
            return
        }
        set("others", sources.filter { it != base }.take(5).joinToString("\n"))
        set("source", base)
        warning = ""
        variants = emptyList()
        back()
        if (page == Page.DETAIL) versions(false)
    }

    fun go(dest: Page) {
        if (dest == Page.SETTINGS) {
            settingsRussian = ru
            settingsFrom = page
            page = dest
            return
        }
        if (dest != Page.SEARCH) query = ""
        focus =
            when (dest) {
                Page.SEARCH -> "query"
                Page.SAVED -> "saved"
                Page.HISTORY -> "history"
                else -> ""
            }
        page = dest
        root = dest
    }

    fun restore(s: Saved) = libraryTitles[s.id] ?: s.title()

    fun favorite(t: Title) = saved.any { it.id == t.id && it.favorite }

    fun toggle(t: Title) {
        viewModelScope.launch { library.upsert(t.saved(!favorite(t))) }
    }

    fun last(t: Title) = history.latestFor(t)?.takeIf { it.position > 0 }

    fun continued(t: Title): Boolean {
        val mark = history.latestFor(t) ?: return false
        if (!onHome(mark)) return false
        return mark.position > 0 || t.series && get("upnext_" + t.id).isNotBlank()
    }

    fun onHome(mark: Progress) = mark.time > (get("hidden_" + mark.titleId).toLongOrNull() ?: -1L)

    fun hideContinue(t: Title) {
        set("hidden_" + t.id, System.currentTimeMillis().toString())
        if (focus.startsWith("continue_")) focus = ""
    }

    fun progressFor(t: Title, ep: Episode?) =
        historyChoice?.takeIf { it.titleId == t.id && it.matches(ep) }
            ?: history.firstOrNull { it.titleId == t.id && it.matches(ep) }

    fun openPart(movie: Title) {
        val parent = title ?: return
        if (parents.size == 12) parents.removeFirst()
        parents.addLast(ParentFilm(parent, detailSummary, related, movie.id, historyChoice))
        details(movie)
    }

    private fun closeDetail() {
        pending?.cancel()
        detailJob?.cancel()
        ratingJob?.cancel()
        relatedJob?.cancel()
        openingDetails = false
        val parent = parents.removeLastOrNull()
        if (parent == null) {
            page = root
            return
        }
        title = parent.movie
        detailSummary = parent.summary
        updateSummary(parent.movie, ru)
        related = parent.parts
        partFocus = parent.selectedId
        historyChoice = parent.mark
        variants = emptyList()
        selected = null
        issue = ""
        page = Page.DETAIL
    }

    fun details(
        t: Title,
        start: Boolean = false,
        choose: Boolean = false,
        mark: Progress? = null,
        selectedEpisode: Episode? = null,
    ) {
        if (page == root) parents.clear()
        partFocus = null
        openingDetails = true
        pending?.cancel()
        detailJob?.cancel()
        relatedJob?.cancel()
        related = emptyList()
        returnTo = Page.DETAIL
        ratingJob?.cancel()
        phase = tr("Загружаем карточку", "Loading details")
        attempt = 0
        page = Page.WAIT
        title = t
        historyChoice = mark
        episode = t.first()
        variants = emptyList()
        selected = null
        issue = ""
        detailSummary = ""
        val russian = ru
        pending =
            viewModelScope.launch {
                try {
                    val full =
                        withContext(Dispatchers.Default) {
                            if (t.id == Commons.id) Commons.title(russian)
                            else if (!t.series && (start || choose) && t.id in FilmSelection.byId)
                                catalog.localized(t, russian)
                            else {
                                val detail =
                                    try {
                                        catalog.details(t, russian)
                                    } catch (e: java.io.IOException) {
                                        if (t.series || t.id !in FilmSelection.byId) throw e
                                        t
                                    }
                                if (russian && !catalog.hasRussianName(detail))
                                    catalog.translate(listOf(detail))
                                catalog.localized(detail, russian)
                            }
                        }
                    title = full
                    episode =
                        full.episodes.firstOrNull { it.suffix == selectedEpisode?.suffix }
                            ?: full.resumeEpisode(mark ?: history.latestFor(full), mark != null)
                    detailSummary = catalog.summary(full, russian)
                    openingDetails = false
                    page = Page.DETAIL
                    if (!full.series && full.id != Commons.id)
                        relatedJob =
                            viewModelScope.launch {
                                val parts = catalog.franchise(full, russian)
                                if (title?.id == full.id && ru == russian) related = parts
                            }
                    if (full.kp != null)
                        ratingJob =
                            viewModelScope.launch {
                                val score = ratings.score(full.id) ?: return@launch
                                scores = scores + (full.id to score)
                                if (title?.id == full.id) title = title?.copy(kp = score)
                            }
                    updateSummary(full, russian)
                    if (start || choose) versions(!choose)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(errorText(e))
                }
            }
    }

    private fun updateSummary(movie: Title, russian: Boolean) {
        if (!russian || movie.id == Commons.id || movie.description.isBlank()) return
        detailSummary = catalog.summary(movie, true).ifBlank { "Загружаем описание…" }
        detailJob =
            viewModelScope.launch {
                val text = withContext(Dispatchers.Default) { catalog.overview(movie, true) }
                if (title?.id == movie.id && ru) detailSummary = text
            }
    }

    private fun videoProvider(): Addon {
        addon
            ?.takeIf { it.first == address }
            ?.let {
                return it.second
            }
        return Addon(address, addonClient).also { addon = address to it }
    }

    fun versions(auto: Boolean, prior: Cut? = null) {
        val t = title ?: return
        returnTo = Page.DETAIL
        selected = null
        issue = ""
        if (t.series && episode == null) {
            fail(tr("Нет доступных серий", "No episodes available"))
            return
        }
        if (!Commons.supports(t) && address.isBlank()) {
            issue =
                tr(
                    "Для просмотра подключите источник видео в настройках.",
                    "Connect a video source in Settings to watch.",
                )
            page = Page.VERSIONS
            return
        }
        variants = emptyList()
        phase = tr("Ищем видео", "Finding video")
        attempt = 0
        page = Page.WAIT
        pending =
            viewModelScope.launch {
                try {
                    ability =
                        withContext(Dispatchers.IO) { capabilities(getApplication(), slow, stereo) }
                    val provider =
                        when {
                            Commons.supports(t) -> Commons
                            else -> videoProvider()
                        }
                    val ep = episode
                    val preferred =
                        progressFor(t, ep)
                            ?.takeIf { it.position > 0 || it == historyChoice }
                            ?.variant ?: pinned
                    val marks = history
                    val preferRussian = audio == "ru"
                    val sorted =
                        withContext(Dispatchers.Default) {
                            val known = marks.asReversed().associateBy { it.variant }
                            val options =
                                provider.variants(t, ep).map { v ->
                                    val verified = known[v.key]?.language
                                    if (verified == null) v
                                    else
                                        v.copy(
                                            audio =
                                                if (language(verified) == "ru") Audio.RU
                                                else Audio.OTHER
                                        )
                                }
                            options.onEach { it.voices }.rank(ability, preferRussian, preferred)
                        }
                    variants = sorted
                    val recent =
                        progressFor(t, ep)?.takeIf { it.position > 0 || it == historyChoice }
                    val best =
                        variants.firstOrNull {
                            ability.supports(it) &&
                                (it.cut != Cut.FAN || it.key == pinned) &&
                                !it.conflict
                        }
                    val manualMissing = preferred.isNotBlank() && best?.key != preferred
                    val cutChanged =
                        (recent != null && best?.cut?.name != recent.cut) ||
                            (prior != null && best?.cut != prior)
                    if (auto && best != null && !cutChanged && !manualMissing) choose(best, false)
                    else {
                        if (cutChanged || manualMissing)
                            issue =
                                tr(
                                    "Прошлый вариант недоступен. Проверьте монтаж и звук.",
                                    "Previous option unavailable. Check the cut and audio.",
                                )
                        page = Page.VERSIONS
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(errorText(e))
                }
            }
    }

    private var qualityResume: Pair<Long, Long>? = null

    fun changeQuality(p: Playback, option: Variant, position: Long, duration: Long, voice: Voice?) {
        if (play !== p || option.height == null || option.cut != p.choice.cut) return
        val destination = returnTo
        stop()
        choose(option, true, voice, option.height)
        qualityResume = position to duration
        returnTo = destination
    }

    private var allowFallback = false
    private var chosenVoice: Voice? = null
    private var chosenHeight: Int? = null
    private var rememberChoice = false
    private var retryBeforeFrame: Variant? = null

    fun choose(v: Variant, manual: Boolean, voice: Voice? = null, height: Int? = null) {
        val t = title ?: return
        qualityResume = null
        rememberChoice = manual
        if (manual) returnTo = Page.VERSIONS
        chosenVoice = voice
        chosenHeight = height
        selected = v
        historyChoice = null
        retryBeforeFrame = null
        when (v.stream) {
            is Stream.External ->
                fail(tr("Видео в приложении недоступно", "No in-app video available"))
            is Stream.Direct -> {
                play = Playback(t, episode, v, voice = voice)
                page = Page.PLAYER
            }
            is Stream.Torrent -> {
                val previous =
                    progressFor(t, episode)?.takeIf { it.variant == v.key && it.position > 0 }
                val replay = !manual && (previous != null || pinned == v.key)
                if (replay) {
                    // On resume constrain the spare to the same resolution and translation.
                    // A stored transport ID alone says nothing about reachability today.
                    chosenHeight = v.height
                    val saved = get("translation_" + current)
                    chosenVoice =
                        voiceTags(previous?.studio.orEmpty()).singleOrNull()
                            ?: Voice.entries.firstOrNull { it.name == saved && it in v.voices }
                }
                allowFallback = !replay || chosenHeight != null
                if (get("p2p") != "internet") page = Page.CONSENT else connect(v)
            }
        }
    }

    fun retry() {
        val old = selected
        if (old != null) {
            val point = qualityResume
            choose(old, rememberChoice, chosenVoice, chosenHeight)
            qualityResume = point
        } else title?.let { details(it, choose = true) }
    }

    fun rendered(p: Playback) {
        if (play !== p) return
        retryBeforeFrame = null
        if (rememberChoice && pinned != p.choice.key) set("pick2_" + current, p.choice.key)
        if (rememberChoice && get("translation_" + current) != p.voice?.name.orEmpty())
            set("translation_" + current, p.voice?.name.orEmpty())
    }

    fun playbackFailed(p: Playback, rendered: Boolean, reason: String) {
        if (play !== p) return
        val alternative = retryBeforeFrame
        retryBeforeFrame = null
        if (!rendered && alternative != null && p.window != null && get("p2p") == "internet") {
            stop()
            allowFallback = false
            connect(alternative)
        } else fail(reason)
    }

    // The blocking reader runs on IO. On timeout the attempt's finally block closes
    // its sockets, so the main dispatcher never waits for a blocking read to finish.
    private suspend fun firstPiece(w: PieceWindow, file: MediaFile) =
        suspendCancellableCoroutine<Boolean> { result ->
            io.launch {
                result.resumeWith(runCatching { w.read(file, 0L, ByteArray(1), 0, 1) == 1 })
            }
        }

    private fun connect(first: Variant) {
        check(get("p2p") == "internet")
        startTorrent(first, Swarm::open)
    }

    private fun readingPhase(conn: Swarm): String {
        val size = conn.expectedBytes
        val received = conn.receivedBytes
        return when {
            size > 0 && received >= size -> tr("Проверяем начало видео", "Verifying video data")
            received > 0 && size > 0 ->
                tr("Загружаем начало видео", "Loading the first piece") +
                    " · " +
                    (100L * received / size) +
                    "%"
            conn.corruptPieces > 0 ->
                tr("Повторно загружаем фрагмент", "Downloading the piece again")
            conn.hasMetadata -> tr("Ждём первые данные видео", "Waiting for video data")
            conn.connectedCount > 0 -> tr("Получаем сведения о файле", "Reading file information")
            conn.peerCount > 0 -> tr("Подключаемся", "Connecting")
            else -> tr("Ищем видео", "Finding video")
        }
    }

    private fun firstPieceError(conn: Swarm): String {
        val size = conn.expectedBytes
        val received = conn.receivedBytes
        return when {
            conn.corruptPieces > 0 ->
                tr(
                    "Первый фрагмент не прошёл проверку целостности.",
                    "The first piece failed its integrity check.",
                )
            received in 1 until size -> {
                val percent = (100L * received / size).coerceIn(1, 99)
                tr(
                    "Загрузка первого фрагмента остановилась на $percent%.",
                    "Download of the first piece stalled at $percent%.",
                )
            }
            received > 0 ->
                tr(
                    "Не удалось завершить проверку первого фрагмента.",
                    "Could not finish verifying the first piece.",
                )
            conn.unchokedCount == 0 ->
                tr(
                    "Файл найден, но никто не начал передачу видео.",
                    "File found, but no peer started sending video.",
                )
            else ->
                tr(
                    "Участники ответили, но не прислали начало видео.",
                    "Peers responded but did not send the first video block.",
                )
        }
    }

    internal fun startTorrent(first: Variant, discover: suspend (Swarm) -> TorrentInfo) {
        val ep = episode
        attempt = 1
        attempts = 1
        peerCount = 0
        phase = tr("Ищем видео", "Finding video")
        page = Page.WAIT
        pending =
            viewModelScope.launch {
                val candidates =
                    withContext(Dispatchers.Default) {
                        variants.startupChoices(
                            first,
                            ability,
                            !allowFallback,
                            chosenVoice,
                            chosenHeight,
                        )
                    }
                attempts = candidates.size
                // All ownership decisions run on Main. Network work and piece reads stay on IO.
                val firstDone = CompletableDeferred<Unit>()
                val finished = CompletableDeferred<Boolean>()
                val large = Mutex()
                val running = mutableMapOf<Int, Swarm>()
                var remaining = candidates.size
                var replies = false
                var discovered = false
                var handshakes = false
                var noFile = false
                val readErrors = mutableListOf<String>()
                val monitor = launch {
                    while (isActive) {
                        val most =
                            running.values.maxByOrNull {
                                when {
                                    it.receivedBytes > 0 -> 4
                                    it.hasMetadata -> 3
                                    it.connectedCount > 0 -> 2
                                    it.peerCount > 0 -> 1
                                    else -> 0
                                }
                            }
                        if (most != null) {
                            phase = readingPhase(most)
                            peerCount = most.peerCount
                        }
                        delay(250)
                    }
                }
                val jobs =
                    candidates.mapIndexed { index, v ->
                        launch candidate@{
                            var conn: Swarm? = null
                            var reader: PieceWindow? = null
                            var keep = false
                            try {
                                if (index > 0) {
                                    withTimeoutOrNull(1800) { firstDone.await() }
                                    // Give a healthy transfer time to finish without a second
                                    // lookup.
                                    if ((running[0]?.receivedBytes ?: 0) > 0)
                                        withTimeoutOrNull(1600) { firstDone.await() }
                                }
                                if (finished.isCompleted) return@candidate
                                attempt = index + 1
                                val stream = v.stream as Stream.Torrent
                                val active =
                                    withContext(Dispatchers.IO) {
                                        Swarm(stream.hash, stream.sources)
                                    }
                                conn = active
                                running[index] = active
                                val info =
                                    withTimeoutOrNull(11000) { discover(active) }
                                        ?: return@candidate
                                val matches =
                                    withContext(Dispatchers.Default) {
                                        info.choices(stream.index, ep)
                                    }
                                if (matches.isEmpty()) {
                                    noFile = true
                                    return@candidate
                                }
                                val saved = get("file_" + current + "_" + v.key).toIntOrNull()
                                val choices =
                                    if (
                                        saved != null &&
                                            stream.index == null &&
                                            matches.any { it.index == saved }
                                    )
                                        matches.filter { it.index == saved }
                                    else matches
                                val opening =
                                    PieceWindow(info, active, diskLimit = bufferGiB.toLong() shl 30)
                                reader = opening
                                if (choices.size == 1) {
                                    val file = choices.single()
                                    val verified =
                                        try {
                                            withTimeoutOrNull(45000) {
                                                // Two candidates share a 24 MiB piece budget during
                                                // startup.
                                                if (info.length > 8 * 1024 * 1024)
                                                    large.withLock {
                                                        !finished.isCompleted &&
                                                            firstPiece(opening, file)
                                                    }
                                                else firstPiece(opening, file)
                                            } == true
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            false
                                        }
                                    if (!verified) {
                                        readErrors += firstPieceError(active)
                                        return@candidate
                                    }
                                } else if (index > 0 && !firstDone.isCompleted) {
                                    // A package needing file selection must not win over a playable
                                    // video.
                                    firstDone.await()
                                }
                                ensureActive()
                                if (finished.isCompleted) return@candidate
                                selected = v
                                swarm = active
                                window = opening
                                files = choices
                                retryBeforeFrame =
                                    if (choices.size == 1) candidates.getOrNull(index + 1) else null
                                keep = true
                                if (choices.size == 1) file(choices.single()) else page = Page.FILES
                                finished.complete(true)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                /* Another compatible candidate can still win. */
                            } finally {
                                running.remove(index)
                                conn?.let { active ->
                                    replies = replies || active.discoveryReplies > 0
                                    discovered = discovered || active.peerCount > 0
                                    handshakes = handshakes || active.connectedCount > 0
                                    if (!keep) io.launch { reader?.close() ?: active.close() }
                                }
                                if (index == 0) firstDone.complete(Unit)
                                if (--remaining == 0) finished.complete(false)
                            }
                        }
                    }
                val opened =
                    try {
                        finished.await()
                    } finally {
                        monitor.cancel()
                        jobs.forEach { it.cancel() }
                    }
                if (opened) return@launch
                fail(
                    when {
                        readErrors.isNotEmpty() -> readErrors.distinct().joinToString("\n")
                        noFile ->
                            tr(
                                "В раздаче нет видео для этого фильма или серии.",
                                "No matching file for this movie or episode.",
                            )
                        handshakes ->
                            tr(
                                "Соединение установлено, но сведения о файле не получены.",
                                "Connected, but file information was unavailable.",
                            )
                        discovered ->
                            tr(
                                "Адреса найдены, но никто не принял подключение.",
                                "Peer addresses found, but no connection succeeded.",
                            )
                        replies ->
                            tr(
                                "Поиск работает, но для этой версии не нашлось участников.",
                                "Discovery responded without any peers for this version.",
                            )
                        else ->
                            tr(
                                "Службы поиска P2P не ответили. Проверьте подключение к интернету.",
                                "No P2P discovery service responded. Check your internet connection.",
                            )
                    }
                )
            }
    }

    fun showVersions() {
        pending?.cancel()
        stop()
        issue = ""
        page = Page.VERSIONS
    }

    fun file(f: MediaFile) {
        if (files.size > 1) set("file_" + current + "_" + selected!!.key, f.index.toString())
        play = Playback(title!!, episode, selected!!, window!!, f, chosenVoice, qualityResume)
        page = Page.PLAYER
    }

    fun consent() {
        set("p2p", "internet")
        connect(selected!!)
    }

    fun background() {
        if (page in setOf(Page.FILES, Page.WAIT, Page.CONSENT)) back()
    }

    fun next(e: Episode) {
        val prior = play?.choice?.cut
        stop()
        episode = e
        versions(true, prior)
    }

    fun save(
        p: Playback,
        position: Long,
        duration: Long,
        lang: String?,
        studio: String?,
        completed: Boolean = false,
    ) {
        if (duration <= 0 || !completed && position <= 0) return
        if (p.title.series) {
            val nextKey = "upnext_" + p.title.id
            val code = if (completed) p.title.next(p.episode)?.code.orEmpty() else ""
            if (get(nextKey) != code) set(nextKey, code)
        }
        val mark =
            Progress(
                p.key,
                p.title.id,
                p.episode?.season,
                p.episode?.number,
                p.choice.cut.name,
                position,
                duration,
                p.choice.key,
                lang,
                studio,
                System.currentTimeMillis(),
            )
        val row = p.title.saved(favorite(p.title))
        writes.trySend(row to mark)
    }

    private fun stop() {
        val w = window
        val s = swarm
        window = null
        swarm = null
        play = null
        io.launch { if (w != null) w.close() else s?.close() }
    }

    fun fail(reason: String) {
        stop()
        issue = reason
        page = Page.ERROR
    }

    fun errorText(e: Exception) =
        when (e) {
            is HttpFailure -> "HTTP " + e.status
            else ->
                tr(
                    "Источник недоступен. Проверьте сеть и адрес.",
                    "Source unavailable. Check the connection and address.",
                )
        }

    fun back() {
        when (page) {
            Page.PLAYER,
            Page.CONSENT,
            Page.WAIT,
            Page.ERROR,
            Page.FILES -> {
                pending?.cancel()
                stop()
                if (openingDetails) closeDetail() else page = returnTo
            }
            Page.VERSIONS -> {
                page = Page.DETAIL
                issue = ""
            }
            Page.CHART -> {
                chartJob?.cancel()
                root = Page.HOME
                page = Page.HOME
                focus = chartFocus
            }
            Page.DETAIL -> closeDetail()
            Page.SETTINGS -> {
                page =
                    if (settingsFrom == Page.ERROR || settingsFrom == Page.VERSIONS) Page.DETAIL
                    else settingsFrom
                if (settingsRussian != ru) parents.clear()
                if (page == Page.DETAIL && settingsRussian != ru) {
                    title?.let { details(it, mark = historyChoice, selectedEpisode = episode) }
                }
            }
            else -> go(Page.HOME)
        }
    }

    override fun onCleared() {
        stop()
        writes.close()
    }
}
