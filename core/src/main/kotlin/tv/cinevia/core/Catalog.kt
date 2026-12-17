package tv.cinevia.core

import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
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
    val demo: Int? = null,
) {
    val type
        get() = if (series) "series" else "movie"

    fun first() = episodes.firstOrNull { it.season > 0 && it.number > 0 } ?: episodes.firstOrNull()

    fun next(episode: Episode?) =
        episodes.dropWhile { it != episode }.drop(1).firstOrNull { it.season > 0 && it.number > 0 }

    fun key(episode: Episode?) = id + episode?.suffix.orEmpty()
}

sealed interface Stream {
    data class Direct(val url: String) : Stream

    data class Torrent(val hash: String, val index: Int?, val sources: List<String>) : Stream

    data class External(val url: String) : Stream

    data class Demo(val reel: Int, val endMs: Long? = null) : Stream
}

private fun JSONArray?.items() =
    (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

private fun JSONArray?.strings() =
    (0 until (this?.length() ?: 0)).mapNotNull { this?.opt(it) as? String }

private fun JSONObject.str(key: String) = (opt(key) as? String)?.trim()?.takeIf { it.isNotBlank() }

private fun JSONObject.href(key: String) = str(key)?.takeIf { it.startsWith("https://") }

private val imdb = Regex("tt[0-9]{7,12}")
private val torrent = Regex("[0-9a-fA-F]{40}")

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
    suspend fun get(url: String): JSONObject = suspendCancellableCoroutine { continuation ->
        val call =
            http.newCall(
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "cinevia/0.1")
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
                                JSONObject(src.readUtf8())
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
) {
    private fun title(item: JSONObject, series: Boolean, ru: Boolean): Title? {
        val id = (item.str("imdb_id") ?: item.str("id"))?.takeIf(imdb::matches) ?: return null
        val eps =
            item
                .optJSONArray("videos")
                .items()
                .mapNotNull { v ->
                    val s = v.optInt("season", -1)
                    val e = v.optInt("episode", v.optInt("number", -1))
                    if (s < 0 || e < 0) null
                    else Episode(s, e, v.str("title") ?: v.str("name").orEmpty())
                }
                .distinctBy { it.suffix }
                .sortedWith(compareBy({ it.season }, { it.number }))
        val local = if (ru) item.optJSONObject("translations")?.optJSONObject("ru") else null
        return Title(
            id,
            local?.str("name") ?: item.str("name") ?: id,
            item.str("releaseInfo") ?: item.optString("year", ""),
            series,
            item.href("poster"),
            item.href("background"),
            local?.str("description") ?: item.str("description").orEmpty(),
            item.optString("imdbRating", "").takeUnless { it == "null" }.orEmpty(),
            item.str("runtime").orEmpty(),
            (item.optJSONArray("genres") ?: item.optJSONArray("genre"))
                .strings()
                .take(3)
                .joinToString(" · "),
            eps,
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
    }

    suspend fun details(t: Title, ru: Boolean): Title {
        require(imdb.matches(t.id))
        val meta = web.get("$base/meta/" + t.type + "/" + t.id + ".json").getJSONObject("meta")
        return title(meta, t.series, ru)?.takeIf { it.id == t.id }
            ?: throw IOException("Wrong title")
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

    suspend fun supports(type: String): Boolean {
        val m = web.get("$base/manifest.json")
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
        if (!supports(t.type)) throw IOException("Unsupported resource")
        val streams =
            web.get("$base/stream/" + t.type + "/" + t.key(episode) + ".json")
                .getJSONArray("streams")
        return streams
            .items()
            .mapNotNull { s ->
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
                val ids = Regex("""\btt[0-9]{7,12}\b""").findAll(label).map { it.value }.toSet()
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
    }
}

object Commons : Provider {
    const val id = "commons-165859879"

    fun title(ru: Boolean) =
        Title(
            id,
            if (ru) "Ночь перед Рождеством" else "The Night Before Christmas",
            "1951",
            description = "Wikimedia Commons · 165859879",
            duration = "47:50",
        )

    override suspend fun variants(t: Title, episode: Episode?): List<Variant> {
        require(t.id == id && episode == null)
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
