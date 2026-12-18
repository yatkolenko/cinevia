package tv.cinevia.core

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

enum class ChartPeriod {
    MONTH,
    DAY,
    YEAR,
}

class MovieCharts(
    private val web: JsonClient = JsonClient(),
    private val catalog: Catalog = Catalog(web),
    private val base: String = "https://mdblist.com/lists/official/movies",
) {
    private val streaming = "$base/justwatch-streaming-charts"
    private val lock = Mutex()
    private var loadedAt = 0L
    private var lookup = emptyMap<Pair<String, String>, List<Title>>()

    suspend fun top(period: ChartPeriod, ru: Boolean): List<Title> =
        withTimeoutOrNull(5000) {
            val rows =
                when (period) {
                    ChartPeriod.DAY -> streamingChart(1, "Daily")
                    ChartPeriod.MONTH -> streamingChart(30, "Monthly")
                    // This is MDBList's own chart of viewers over the past 12 months.
                    ChartPeriod.YEAR -> movies(web.getArray("$base/most-watched/json/"))
                }
            // The UI numbers the rows consecutively. Never promote another film into
            // a missing rank, even if an entry cannot be matched to an IMDb ID.
            val ranked = rows.withIndex().takeWhile { it.index == it.value.first }
            if (ranked.size < 10) throw IOException("Incomplete $period chart")
            ranked.map { catalog.localized(it.value.second, ru) }
        } ?: throw IOException("Timed out loading $period chart")

    // The JSON export ignores the period and always returns weekly order. Use it only
    // to resolve IMDb IDs for both pages. The rank must come from the requested page.
    private suspend fun index() =
        lock.withLock {
            if (System.currentTimeMillis() - loadedAt !in 0L..1_800_000L) {
                val titles = movies(web.getArray("$streaming/json/")).map { it.second }
                if (titles.isEmpty()) throw IOException("Missing film identifiers")
                lookup = titles.groupBy { it.name to it.year }
                loadedAt = System.currentTimeMillis()
            }
            lookup
        }

    private suspend fun streamingChart(days: Int, label: String) = coroutineScope {
        val ids = async { index() }
        val html = web.getText("$streaming?rank=$days")
        if ("<h1>United States $label Streaming Charts: Movies</h1>" !in html)
            throw IOException("Unexpected JustWatch period")
        val ranked =
            html
                .split("""<article class="jw-chart-card">""", limit = 22)
                .drop(1)
                .take(20)
                .mapNotNull { article ->
                    val position = rank.find(article)?.groupValues?.get(1) ?: return@mapNotNull null
                    val title = card.find(article)?.groupValues ?: return@mapNotNull null
                    position.toInt() - 1 to (unescape(title[1].trim()) to title[2])
                }
        val known = ids.await()
        // A new daily entry can be absent from the weekly index. Try a few exact
        // matches in parallel without letting a missing title delay the entire page.
        val missing =
            ranked
                .map { it.second }
                .filterNot { it in known }
                .take(3)
                .associateWith { (name, year) -> async { resolve(name, year) } }
        ranked
            .mapNotNull { (position, key) ->
                val movie = known[key]?.singleOrNull() ?: missing[key]?.await()
                movie?.let { position to it }
            }
            .distinctBy { it.second.id }
    }

    private suspend fun resolve(name: String, year: String): Title? =
        withTimeoutOrNull(1200) {
            try {
                catalog.list(false, name, false).singleOrNull { it.name == name && it.year == year }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    private fun movies(array: JSONArray): List<Pair<Int, Title>> =
        (0 until array.length())
            .mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("imdb_id")
                val name = (item.opt("title") as? String)?.trim() ?: return@mapNotNull null
                val year = item.optInt("release_year")
                val rank = item.optInt("rank", -1)
                if (
                    !imdb.matches(id) ||
                        item.optString("mediatype") != "movie" ||
                        item.optInt("adult", 0) != 0 ||
                        name.length !in 1..240 ||
                        year !in 1800..2999 ||
                        rank < 0
                )
                    return@mapNotNull null
                rank to metahubTitle(id, name, year.toString())
            }
            .sortedBy { it.first }
            .distinctBy { it.second.id }

    private val rank = Regex("""class="jw-chart-card__rank">#([0-9]{1,2})</span>""")
    private val card =
        Regex("""class="jw-chart-card__title"[^>]{0,500}>\s*([^<]{1,240}) \(([0-9]{4})\)\s*</a>""")

    private fun unescape(text: String) =
        text
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
}
