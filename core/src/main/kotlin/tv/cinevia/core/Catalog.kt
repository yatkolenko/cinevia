package tv.cinevia.core

import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject

data class Title(
    val id: String,
    val name: String,
    val year: String,
    val series: Boolean = false,
    val poster: String? = null,
    val background: String? = null,
    val description: String = "",
    val rating: String = "",
    val duration: String = "",
    val genre: String = "",
    val episodes: List<Episode> = emptyList(),
    val released: String = "",
    val originalName: String = name,
    val kp: Double? = null,
) {
    val type
        get() = if (series) "series" else "movie"

    fun first() = episodes.firstOrNull { it.season > 0 && it.number > 0 } ?: episodes.firstOrNull()

    fun next(episode: Episode?) =
        episode?.let { current ->
            episodes.firstOrNull {
                it.season > 0 &&
                    it.number > 0 &&
                    (it.season > current.season ||
                        it.season == current.season && it.number > current.number)
            }
        }

    fun previous(episode: Episode?) =
        episode?.let { current ->
            episodes.lastOrNull {
                it.season > 0 &&
                    it.number > 0 &&
                    (it.season < current.season ||
                        it.season == current.season && it.number < current.number)
            }
        }

    fun key(episode: Episode?) = id + episode?.suffix.orEmpty()
}

internal fun metahubTitle(
    id: String,
    name: String,
    year: String,
    originalName: String = name,
    released: String = "",
    kp: Double? = null,
) =
    Title(
        id,
        name,
        year,
        poster = "https://images.metahub.space/poster/small/$id/img",
        background = "https://images.metahub.space/background/medium/$id/img",
        originalName = originalName,
        released = released,
        kp = kp,
    )

sealed interface Stream {
    data class Direct(val url: String) : Stream

    data class Torrent(val hash: String, val index: Int?, val sources: List<String>) : Stream

    data class External(val url: String) : Stream
}

private fun JSONArray?.items() =
    (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

private fun JSONArray?.strings() =
    (0 until (this?.length() ?: 0)).mapNotNull { this?.opt(it) as? String }

private fun JSONObject.str(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotBlank() }

private fun JSONObject.href(key: String) = str(key)?.takeIf { it.startsWith("https://") }

internal val imdb = Regex("tt[0-9]{7,12}")
private val embeddedImdb = Regex("""\btt[0-9]{7,12}\b""")
private val torrent = Regex("[0-9a-fA-F]{40}")

private val russianGenres =
    mapOf(
        "Action" to "Боевик",
        "Adventure" to "Приключения",
        "Animation" to "Анимация",
        "Biography" to "Биография",
        "Comedy" to "Комедия",
        "Crime" to "Криминал",
        "Documentary" to "Документальный",
        "Drama" to "Драма",
        "Family" to "Семейный",
        "Fantasy" to "Фэнтези",
        "History" to "История",
        "Horror" to "Ужасы",
        "Music" to "Музыка",
        "Musical" to "Мюзикл",
        "Mystery" to "Детектив",
        "Romance" to "Мелодрама",
        "Sci Fi" to "Фантастика",
        "Superhero" to "Супергерои",
        "Thriller" to "Триллер",
        "Reality Tv" to "Реалити-шоу",
        "Science Fiction" to "Фантастика",
        "Short" to "Короткометражный",
        "Sport" to "Спорт",
        "War" to "Военный",
        "Western" to "Вестерн",
    )

class HttpFailure(val status: Int) : IOException("HTTP $status")

class JsonClient(
    private val http: OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
) {
    suspend fun get(url: String): JSONObject = read(url, parse = ::JSONObject)

    internal suspend fun getArray(url: String): JSONArray = read(url, parse = ::JSONArray)

    internal suspend fun getText(url: String): String =
        read(url, "text/plain, text/html, */*") { it }

    private suspend fun <T> read(
        url: String,
        accept: String = "application/json",
        parse: (String) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val call =
            http.newCall(
                Request.Builder()
                    .url(url)
                    .header("Accept", accept)
                    .header("User-Agent", "cinevia/0.1.8 (https://github.com/yatkolenko/cinevia)")
                    .build()
            )
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(
                        runCatching {
                            response.use {
                                if (!it.isSuccessful || it.code == 206) throw HttpFailure(it.code)
                                val max = 6L * 1024 * 1024
                                val src = it.body?.source() ?: throw IOException("Missing response")
                                if (src.request(max + 1)) throw IOException("Response too large")
                                parse(src.readUtf8())
                            }
                        }
                    )
                }
            }
        )
    }
}

class Catalog(
    private val web: JsonClient = JsonClient(),
    private val base: String = "https://v3-cinemeta.strem.io",
    private val wikidata: String = "https://query.wikidata.org/sparql",
    translation: String = "https://api.mymemory.translated.net/get",
    private val cacheDir: java.io.File? = null,
) {
    // Keep only display names. Never send the search term to the translation service.
    private val names = LinkedHashMap<String, String>()
    private val about = LinkedHashMap<String, String>()
    private val translator = Synopsis(web, translation)
    private val franchises = Franchises(web, wikidata)
    private val original = LinkedHashMap<String, String>()
    private val lookup = kotlinx.coroutines.sync.Mutex()

    private val diskLock = kotlinx.coroutines.sync.Mutex()

    // Persist only public Russian metadata. No search terms, private URLs or playback data.
    suspend fun restoreNames() =
        withContext(Dispatchers.IO) {
            val dir = cacheDir ?: return@withContext
            runCatching {
                val file = java.io.File(dir, "ru-v1.json")
                if (
                    !file.isFile ||
                        file.length() > 1_500_000 ||
                        System.currentTimeMillis() - file.lastModified() > 30L * 86400000
                )
                    return@runCatching
                val data = JSONObject(file.readText())
                synchronized(names) {
                    for (id in data.keys()) {
                        if (!imdb.matches(id)) continue
                        val entry = data.optJSONObject(id) ?: continue
                        entry.str("name")?.let { names[id] = it.take(240) }
                        entry.str("about")?.let { about[id] = it.take(240) }
                        entry.str("summary")?.let { translator.save(id, it) }
                    }
                }
            }
            Unit
        }

    private suspend fun saveNames() =
        withContext(Dispatchers.IO) {
            val dir = cacheDir ?: return@withContext
            diskLock.withLock {
                runCatching {
                    val data = JSONObject()
                    val summaries = translator.snapshot()
                    val (ns, desc) = synchronized(names) { names.toMap() to about.toMap() }
                    for (id in ns.keys + summaries.keys) {
                        data.put(
                            id,
                            JSONObject()
                                .put("name", ns[id])
                                .put("about", desc[id])
                                .put("summary", summaries[id]),
                        )
                    }
                    dir.mkdirs()
                    val tmp = java.io.File.createTempFile("titles", ".tmp", dir)
                    try {
                        tmp.writeText(data.toString())
                        tmp.renameTo(java.io.File(dir, "ru-v1.json"))
                    } finally {
                        tmp.delete()
                    }
                }
            }
            Unit
        }

    fun hasRussianName(t: Title) =
        FilmSelection.byId.containsKey(t.id) ||
            synchronized(names) { t.id in names } ||
            t.name.any { it in 'А'..'я' || it == 'Ё' || it == 'ё' }

    fun localized(t: Title, ru: Boolean = true): Title {
        FilmSelection.byId[t.id]?.let { film ->
            return t.copy(
                name = if (ru) film.ru else film.en,
                originalName = film.en,
                kp = t.kp ?: film.score,
            )
        }
        if (!ru) return t.copy(name = synchronized(names) { original[t.id] } ?: t.originalName)
        val name = synchronized(names) { names[t.id] }
        return if (name.isNullOrBlank() || t.name == name) t else t.copy(name = name)
    }

    fun summary(t: Title, ru: Boolean): String {
        if (!ru) return t.description
        return translator.cached(t) ?: synchronized(names) { about[t.id] }.orEmpty()
    }

    suspend fun overview(t: Title, ru: Boolean): String {
        if (!ru || !imdb.matches(t.id)) return t.description
        translator.cached(t)?.let {
            return it
        }
        return translator.translate(t)?.also { saveNames() }
            ?: summary(t, true).ifBlank { "Описание на русском пока недоступно" }
    }

    suspend fun translate(titles: List<Title>, ru: Boolean = true): Unit =
        lookup.withLock {
            val ids =
                synchronized(names) {
                    titles
                        .map { it.id }
                        .filter {
                            imdb.matches(it) &&
                                it !in FilmSelection.byId &&
                                it !in (if (ru) names else original)
                        }
                        .distinct()
                        .take(100)
                }
            if (ids.isEmpty()) return
            val values = ids.joinToString(" ") { "\"" + it + "\"" }
            val language = if (ru) "ru" else "en"
            val query =
                """SELECT ?imdb ?name ?about WHERE { VALUES ?imdb { $values } ?s wdt:P345 ?imdb ; rdfs:label ?name. FILTER(LANG(?name) = "$language") OPTIONAL { ?s schema:description ?about . FILTER(LANG(?about) = "$language") } }"""
            val data =
                withTimeoutOrNull(5500) {
                    try {
                        web.get(
                                wikidata + "?format=json&query=" + URLEncoder.encode(query, "UTF-8")
                            )
                            .getJSONObject("results")
                            .getJSONArray("bindings")
                            .items()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Results stay usable when translations are unavailable.
                        null
                    }
                } ?: return
            synchronized(names) {
                for (row in data) {
                    val id = row.optJSONObject("imdb")?.str("value") ?: continue
                    val name = row.optJSONObject("name")?.str("value") ?: continue
                    if (id !in ids || name.length > 240) continue
                    if (ru) {
                        names[id] = name
                        row.optJSONObject("about")?.str("value")?.let { about[id] = it.take(240) }
                    } else original[id] = name
                }
                for (map in listOf(names, original, about)) while (map.size > 600) map.remove(
                    map.keys.first()
                )
            }
            if (ru && data.isNotEmpty()) saveNames()
        }

    private fun title(
        item: JSONObject,
        series: Boolean,
        ru: Boolean,
        detail: Boolean = false,
    ): Title? {
        val id = (item.str("imdb_id") ?: item.str("id"))?.takeIf(imdb::matches) ?: return null
        val eps =
            if (!detail) emptyList()
            else
                item
                    .optJSONArray("videos")
                    .items()
                    .mapNotNull { v ->
                        val s = v.optInt("season", -1)
                        val e = v.optInt("episode", v.optInt("number", -1))
                        if (
                            s < 0 ||
                                e < 1 ||
                                v.optString("firstAired").take(10).let {
                                    it.length == 10 && it > LocalDate.now().toString()
                                }
                        )
                            null
                        else
                            Episode(
                                s,
                                e,
                                if (ru)
                                    v.optJSONObject("translations")
                                        ?.optJSONObject("ru")
                                        ?.str("name") ?: "Серия $e"
                                else v.str("title") ?: v.str("name").orEmpty(),
                            )
                    }
                    .distinctBy { it.suffix }
                    .sortedWith(compareBy({ it.season }, { it.number }))
        val local = item.optJSONObject("translations")?.optJSONObject(if (ru) "ru" else "en")
        return Title(
            id,
            local?.str("name") ?: item.str("name") ?: id,
            item.str("releaseInfo") ?: item.optString("year", ""),
            series,
            item.href("poster"),
            item.href("background"),
            local?.str("description") ?: item.str("description").orEmpty(),
            item.optString("imdbRating", "").takeUnless { it == "null" }.orEmpty(),
            item.str("runtime").orEmpty().let {
                if (ru && it.endsWith(" min")) it.dropLast(4) + " мин" else it
            },
            (item.optJSONArray("genres") ?: item.optJSONArray("genre"))
                .strings()
                .take(3)
                .map {
                    it.replace('-', ' ').split(' ').joinToString(" ") { word ->
                        word.replaceFirstChar(Char::uppercaseChar)
                    }
                }
                .mapNotNull { if (ru) russianGenres[it] else it }
                .joinToString(" · "),
            eps,
            item.str("released")?.take(10).orEmpty(),
        )
    }

    suspend fun list(series: Boolean, q: String, ru: Boolean): List<Title> {
        require(q.length <= 180)
        val type = if (series) "series" else "movie"
        val path =
            if (q.isBlank()) ""
            else "/search=" + URLEncoder.encode(q.trim(), "UTF-8").replace("+", "%20")
        return web.get("$base/catalog/$type/top$path.json")
            .getJSONArray("metas")
            .items()
            .mapNotNull { title(it, series, ru) }
            .distinctBy { it.id }
            .map { if (ru) localized(it) else it }
    }

    suspend fun releases(ru: Boolean, today: LocalDate = LocalDate.now()): List<Title> =
        coroutineScope {
            val pages =
                listOf("", "/skip=50")
                    .map { suffix ->
                        async {
                            try {
                                web.get("$base/catalog/movie/year$suffix.json")
                                    .getJSONArray("metas")
                                    .items()
                                    .mapNotNull { title(it, false, ru) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }
                    .awaitAll()
                    .flatten()
            val out =
                pages
                    .filter { row ->
                        runCatching { !LocalDate.parse(row.released).isAfter(today) }
                            .getOrDefault(false)
                    }
                    .distinctBy { it.id }
                    .sortedByDescending { it.released }
            if (out.isEmpty()) throw IOException("No released films")
            out.take(60)
        }

    suspend fun franchise(t: Title, ru: Boolean): List<Title> {
        if (t.series || !imdb.matches(t.id)) return emptyList()
        FilmSelection.franchise(t.id)?.let { films ->
            return films.filter { it.id != t.id }.map { it.title(ru) }
        }
        val others = franchises.others(t.id)
        // Opening a related film can reuse the translation fetched with the series.
        synchronized(names) {
            for (film in others) {
                if (film.name != film.originalName) names[film.id] = film.name
            }
            while (names.size > 600) names.remove(names.keys.first())
        }
        return others.map { localized(it, ru) }
    }

    suspend fun details(t: Title, ru: Boolean): Title {
        require(imdb.matches(t.id))
        val meta = web.get("$base/meta/" + t.type + "/" + t.id + ".json").getJSONObject("meta")
        val full =
            title(meta, t.series, ru, true)?.takeIf { it.id == t.id }
                ?: throw IOException("Wrong title")
        return localized(full, ru)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
fun <T> Flow<String>.latestSearch(load: suspend (String) -> T): Flow<T> =
    distinctUntilChanged().mapLatest { term ->
        if (term.isNotBlank()) delay(320)
        load(term.trim())
    }

interface Provider {
    suspend fun variants(t: Title, episode: Episode?): List<Variant>
}

class Addon(address: String, private val web: JsonClient = JsonClient()) : Provider {
    private val base = address.trim().trimEnd('/').removeSuffix("/manifest.json")

    init {
        require(base.startsWith("https://") || base.startsWith("http://localhost:"))
    }

    private var manifest: JSONObject? = null
    private var lastResult: Pair<String, List<Variant>>? = null
    private var expiresAt = 0L

    suspend fun supports(type: String): Boolean {
        val m = manifest ?: web.get("$base/manifest.json").also { manifest = it }
        val resources = m.getJSONArray("resources")
        val global = m.optJSONArray("types").strings()
        fun ids(o: JSONObject) =
            o.optJSONArray("idPrefixes").strings().let { it.isEmpty() || "tt" in it }
        return (global.isEmpty() || type in global) &&
            ids(m) &&
            ("stream" in resources.strings() ||
                resources.items().any {
                    it.str("name") == "stream" &&
                        ids(it) &&
                        it.optJSONArray("types").strings().let { types ->
                            types.isEmpty() || type in types
                        }
                })
    }

    override suspend fun variants(t: Title, episode: Episode?): List<Variant> {
        require(imdb.matches(t.id) && t.series == (episode != null))
        lastResult
            ?.takeIf { it.first == t.key(episode) && System.nanoTime() < expiresAt }
            ?.let {
                return it.second
            }
        if (!supports(t.type)) throw IOException("Unsupported resource")
        val streams =
            web.get("$base/stream/" + t.type + "/" + t.key(episode) + ".json")
                .getJSONArray("streams")
        return streams
            .items()
            .mapNotNull { s ->
                currentCoroutineContext().ensureActive()
                val idx = s.optInt("fileIdx", -1).takeIf { it >= 0 }
                if (s.has("fileIdx") && !s.isNull("fileIdx") && idx == null) return@mapNotNull null
                val hash = s.str("infoHash")?.takeIf(torrent::matches)
                val url = s.href("url")
                val ext = s.href("externalUrl")
                val source =
                    when {
                        url != null -> Stream.Direct(url)
                        hash != null ->
                            Stream.Torrent(
                                hash.lowercase(),
                                idx,
                                s.optJSONArray("sources").strings(),
                            )
                        ext != null -> Stream.External(ext)
                        else -> return@mapNotNull null
                    }
                val hints = s.optJSONObject("behaviorHints")
                val label =
                    listOfNotNull(s.str("title") ?: s.str("description"), hints?.str("filename"))
                        .distinct()
                        .joinToString(" ")
                if (!label.matchesEpisode(episode)) return@mapNotNull null
                if (s.str("imdbId")?.let { it != t.id } == true) return@mapNotNull null
                val ids = embeddedImdb.findAll(label).map { it.value }.toSet()
                if (ids.isNotEmpty() && t.id !in ids) return@mapNotNull null
                val year = t.year.take(4).toIntOrNull()
                val reported = s.optInt("year", 0)
                if (!t.series && year != null && reported > 0 && year != reported)
                    return@mapNotNull null
                assess(
                    label,
                    s.str("name").orEmpty(),
                    source,
                    hints?.optLong("videoSize", 0L)?.takeIf { it > 0 },
                )
            }
            .distinctBy { it.key }
            .also { options ->
                if (options.isNotEmpty()) {
                    lastResult = t.key(episode) to options
                    expiresAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                }
            }
    }
}

object Commons : Provider {
    const val id = "commons-165859879"

    fun supports(title: Title) = title.id == id || (!title.series && title.id == "tt1550321")

    fun title(ru: Boolean) =
        Title(
            id,
            if (ru) "Ночь перед Рождеством" else "The Night Before Christmas",
            "1951",
            description =
                if (ru)
                    "В рождественскую ночь кузнец Вакула отправляется в Петербург за туфельками для Оксаны. По повести Николая Гоголя."
                else
                    "On Christmas Eve, Vakula travels to St. Petersburg in search of a pair of slippers for Oksana. Based on Nikolai Gogol's story.",
            duration = "47:50",
        )

    override suspend fun variants(t: Title, episode: Episode?): List<Variant> {
        require(supports(t) && episode == null)
        val data =
            JsonClient()
                .get(
                    "https://commons.wikimedia.org/w/api.php?action=query&prop=videoinfo&viprop=url%7Csize%7Cmime%7Cderivatives&format=json&formatversion=2&pageids=165859879"
                )
        val media =
            data
                .getJSONObject("query")
                .getJSONArray("pages")
                .getJSONObject(0)
                .getJSONArray("videoinfo")
                .getJSONObject(0)
        return media.getJSONArray("derivatives").items().mapNotNull { entry ->
            val url =
                entry.href("src")?.takeIf { it.startsWith("https://upload.wikimedia.org/") }
                    ?: return@mapNotNull null
            val h = entry.optInt("height", 0)
            if (h == 0) return@mapNotNull null
            assess("Wikimedia Commons · " + h + "p VP9", stream = Stream.Direct(url))
                .copy(height = h)
        }
    }
}
