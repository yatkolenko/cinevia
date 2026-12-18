package tv.cinevia.core

import java.net.URLEncoder
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Match by IMDb ID and explicit Wikidata relationships, never by similar title text. */
internal class Franchises(private val web: JsonClient, private val endpoint: String) {
    private val cache = LinkedHashMap<String, List<Title>>()

    suspend fun others(id: String): List<Title> {
        require(imdb.matches(id))
        synchronized(cache) { cache[id] }
            ?.let {
                return it
            }
        val result =
            withTimeoutOrNull(6500) {
                try {
                    val url =
                        endpoint + "?format=json&query=" + URLEncoder.encode(query(id), "UTF-8")
                    val rows = web.get(url).getJSONObject("results").getJSONArray("bindings")
                    withContext(Dispatchers.Default) { parse(id, rows, LocalDate.now()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } ?: return emptyList()
        synchronized(cache) {
            cache[id] = result
            if (cache.size > 24) cache.remove(cache.keys.first())
        }
        return result
    }

    // P179 can point to best-of lists and studio catalogs. Allow film series, trilogies,
    // animated series and franchises, excluding the full Disney Animation filmography.
    // P155/P156 also cover sequels without a series item. Require day-precision dates.
    private fun query(id: String) =
        """
        SELECT ?series ?imdb ?en ?common ?ru (MIN(?date) AS ?released) WHERE {
          ?seed wdt:P345 "$id" .
          {
            ?seed wdt:P179 ?series .
            VALUES ?class { wd:Q24856 wd:Q13593818 wd:Q56884562 wd:Q130371093 wd:Q196600 }
            ?series wdt:P31 ?class .
            FILTER (?series != wd:Q56070713)
            ?film wdt:P179 ?series .
          } UNION {
            ?seed (wdt:P155|wdt:P156) ?film .
          }
          VALUES ?kind { wd:Q11424 wd:Q202866 }
          ?film wdt:P31 ?kind ; wdt:P345 ?imdb ; p:P577/psv:P577 ?debut .
          ?debut wikibase:timePrecision 11 ; wikibase:timeValue ?date .
          OPTIONAL { ?film rdfs:label ?en . FILTER(LANG(?en) = "en") }
          OPTIONAL { ?film rdfs:label ?common . FILTER(LANG(?common) = "mul") }
          OPTIONAL { ?film rdfs:label ?ru . FILTER(LANG(?ru) = "ru") }
        } GROUP BY ?series ?imdb ?en ?common ?ru ORDER BY ?released ?imdb LIMIT 120
        """
            .trimIndent()

    private fun JSONObject.value(key: String) =
        (optJSONObject(key)?.opt("value") as? String)?.trim()?.takeIf { it.length in 1..240 }

    private fun parse(seed: String, rows: JSONArray, today: LocalDate): List<Title> {
        val groups = mutableMapOf<String?, MutableList<Title>>()
        for (i in 0 until minOf(rows.length(), 120)) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.value("imdb")?.takeIf(imdb::matches) ?: continue
            val date = row.value("released")?.take(10) ?: continue
            if (runCatching { LocalDate.parse(date).isAfter(today) }.getOrDefault(true)) continue
            val english = row.value("en") ?: row.value("common")
            val name = row.value("ru") ?: english ?: continue
            groups.getOrPut(row.value("series")) { mutableListOf() } +=
                metahubTitle(
                    id,
                    name,
                    date.take(4),
                    originalName = english ?: name,
                    released = date,
                )
        }
        // Prefer a specific series (e.g. the Avengers) over its entire cinematic universe.
        val adjacent = groups.remove(null).orEmpty()
        val series =
            groups.values
                .map { films -> films.distinctBy { it.id } }
                .filter { films -> films.size > 1 && films.any { it.id == seed } }
                .minByOrNull { it.size }
        return (series ?: adjacent)
            .filter { it.id != seed }
            .sortedWith(compareBy({ it.released }, { it.id }))
            .distinctBy { it.id }
    }
}
