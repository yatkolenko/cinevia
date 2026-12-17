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
import tv.cinevia.core.*

enum class Page {
    HOME,
    SEARCH,
    SAVED,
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
    private val catalog = Catalog()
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

    val slow
        get() = get("slow") == "1"

    val online
        get() = get("online") == "1"

    val address
        get() = get("source")

    val sources
        get() = (listOf(address) + get("others").lines()).filter { it.isNotBlank() }.distinct()

    var saved by mutableStateOf(emptyList<Saved>())
    var history by mutableStateOf(emptyList<Progress>())
    var page by mutableStateOf(Page.HOME)
    var root by mutableStateOf(Page.HOME)
    var focus by mutableStateOf("play")
    var ready by mutableStateOf(false)
    var picked by mutableStateOf<Title?>(null)
    var title by mutableStateOf<Title?>(null)
    var episode by mutableStateOf<Episode?>(null)
    var movies by mutableStateOf(emptyList<Title>())
    var shows by mutableStateOf(emptyList<Title>())
    var loading by mutableStateOf(false)
    var warning by mutableStateOf("")
    var issue by mutableStateOf("")
    var variants by mutableStateOf(emptyList<Variant>())
    var selected by mutableStateOf<Variant?>(null)
    var files by mutableStateOf(emptyList<MediaFile>())
    var play by mutableStateOf<Playback?>(null)
    var ability by mutableStateOf(Ability())
    val query = MutableStateFlow("")
    private var pending: Job? = null
    private var swarm: Swarm? = null
    private var window: PieceWindow? = null
    private var returnTo = Page.DETAIL
    private var settingsFrom = Page.HOME
    private var searchJob: Job? = null

    val current
        get() = title?.let { it.key(episode) }.orEmpty()

    val pinned
        get() = get("pick_" + current)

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
        viewModelScope.launch { library.all().collect { saved = it } }
        viewModelScope.launch { library.progress().collect { history = it } }
        viewModelScope.launch {
            prefs = store.data.first()
            ready = true
            reload()
        }
    }

    fun reload() {
        searchJob?.cancel()
        searchJob =
            viewModelScope.launch {
                query
                    .latestSearch { q ->
                        warning = ""
                        if (!online) {
                            val all =
                                demoTitles(ru).filter { item ->
                                    listOf(item.name, demoTitles(!ru)[item.demo!!].name).any {
                                        it.contains(q, true)
                                    }
                                }
                            loading = false
                            all.partition { !it.series }
                        } else {
                            loading = true
                            coroutineScope {
                                val parts =
                                    listOf(false, true)
                                        .map { kind ->
                                            async {
                                                try {
                                                    catalog.list(kind, q, ru)
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    warning = errorText(e)
                                                    emptyList()
                                                }
                                            }
                                        }
                                        .awaitAll()
                                loading = false
                                parts[0] to parts[1]
                            }
                        }
                    }
                    .collect { (a, b) ->
                        movies = a
                        shows = b
                        picked = a.firstOrNull() ?: b.firstOrNull()
                    }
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
        focus = if (root == Page.SEARCH) "query" else "play"
        set("online", "1")
        warning = ""
        variants = emptyList()
        reload()
        back()
    }

    fun go(dest: Page) {
        if (dest == Page.SETTINGS) {
            settingsFrom = page
            page = dest
            return
        }
        if (dest != Page.SEARCH) query.value = ""
        focus = if (dest == Page.SEARCH) "query" else if (dest == Page.SAVED) "saved" else "play"
        page = dest
        root = dest
        if (dest == Page.HOME && picked == null) reload()
    }

    fun restore(s: Saved) = s.demo?.let { demoTitles(ru)[it] } ?: s.title()

    fun favorite(t: Title) = saved.any { it.id == t.id && it.favorite }

    fun toggle(t: Title) {
        viewModelScope.launch { library.upsert(t.saved(!favorite(t))) }
    }

    fun last(t: Title) = history.firstOrNull { it.titleId == t.id && it.position > 0 }

    fun details(t: Title, start: Boolean = false, choose: Boolean = false) {
        pending?.cancel()
        returnTo = Page.DETAIL
        page = if (t.demo == null && t.id != Commons.id) Page.WAIT else Page.DETAIL
        title = t
        episode = t.first()
        variants = emptyList()
        selected = null
        issue = ""
        pending =
            viewModelScope.launch {
                try {
                    yield()
                    val full =
                        when {
                            t.demo != null -> t
                            t.id == Commons.id -> Commons.title(ru)
                            else -> catalog.details(t, ru)
                        }
                    title = full
                    val recent = last(full)
                    episode =
                        full.episodes.find {
                            it.season == recent?.season && it.number == recent.number
                        } ?: full.first()
                    page = Page.DETAIL
                    if (start || choose) versions(!choose)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(errorText(e))
                }
            }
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
        if (t.demo == null && t.id != Commons.id && address.isBlank()) {
            go(Page.SETTINGS)
            return
        }
        page = Page.WAIT
        pending =
            viewModelScope.launch {
                try {
                    ability = withContext(Dispatchers.IO) { capabilities(getApplication(), slow) }
                    val provider =
                        when {
                            t.demo != null -> DemoProvider
                            t.id == Commons.id -> Commons
                            else -> Addon(address)
                        }
                    val ep = episode
                    val known = history.associateBy { it.variant }
                    val sorted =
                        withContext(Dispatchers.Default) {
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
                            options.rank(ability, audio == "ru", pinned)
                        }
                    variants = sorted
                    val recent =
                        history.firstOrNull {
                            it.titleId == t.id &&
                                it.season == episode?.season &&
                                it.number == episode?.number &&
                                it.position > 0
                        }
                    val best =
                        variants.firstOrNull {
                            ability.supports(it) &&
                                (it.cut != Cut.FAN || it.key == pinned) &&
                                !it.conflict
                        }
                    val manualMissing = pinned.isNotBlank() && best?.key != pinned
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

    fun choose(v: Variant, manual: Boolean) {
        val t = title ?: return
        if (manual) {
            set("pick_" + current, v.key)
            returnTo = Page.VERSIONS
        }
        selected = v
        val s = v.stream
        if (s is Stream.External) {
            fail(
                tr(
                    "Внешняя страница. Выберите встроенный поток.",
                    "External page. Pick an in-app stream.",
                )
            )
            return
        }
        if (s !is Stream.Torrent) {
            play = Playback(t, episode, v)
            page = Page.PLAYER
            return
        }
        if (get("p2p") != "yes") {
            page = Page.CONSENT
            return
        }
        page = Page.WAIT
        val conn = Swarm(s.hash, s.sources)
        swarm = conn
        pending =
            viewModelScope.launch {
                try {
                    val info = conn.open()
                    files = withContext(Dispatchers.Default) { info.choices(s.index, episode) }
                    val savedFile = get("file_" + current + "_" + v.key).toIntOrNull()
                    if (savedFile != null && s.index == null && files.any { it.index == savedFile })
                        files = files.filter { it.index == savedFile }
                    window = PieceWindow(info, conn)
                    when (files.size) {
                        0 ->
                            fail(
                                tr(
                                    "Нет подходящего видео в раздаче",
                                    "No matching video in the torrent",
                                )
                            )
                        1 -> file(files.single())
                        else -> page = Page.FILES
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(tr("Не удалось получить данные от пиров", "Could not fetch peer metadata"))
                }
            }
    }

    fun file(f: MediaFile) {
        if (files.size > 1) set("file_" + current + "_" + selected!!.key, f.index.toString())
        play = Playback(title!!, episode, selected!!, window!!, f)
        page = Page.PLAYER
    }

    fun consent() {
        set("p2p", "yes")
        choose(selected!!, false)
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

    fun save(p: Playback, position: Long, duration: Long, lang: String?, studio: String?) {
        if (duration <= 0) return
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
                page = returnTo
            }
            Page.VERSIONS -> {
                page = Page.DETAIL
                issue = ""
            }
            Page.DETAIL -> {
                pending?.cancel()
                page = root
            }
            Page.SETTINGS -> {
                page =
                    if (settingsFrom == Page.ERROR || settingsFrom == Page.VERSIONS) Page.DETAIL
                    else settingsFrom
            }
            else -> go(Page.HOME)
        }
    }

    override fun onCleared() {
        stop()
        writes.close()
    }
}
