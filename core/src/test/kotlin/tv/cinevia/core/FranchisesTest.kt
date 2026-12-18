package tv.cinevia.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FranchisesTest {
    @Test
    fun localSeriesAreSeparateAndWorkWithoutNetwork() = runBlocking {
        MockWebServer().use { server ->
            val catalog = Catalog(wikidata = server.url("/").toString())
            val chamber = Title("tt0295297", "Search hit", "")
            val ru = catalog.franchise(chamber, true)
            assertEquals(7, ru.size)
            assertEquals(
                listOf("2001", "2004", "2005", "2007", "2009", "2010", "2011"),
                ru.map { it.year },
            )
            assertTrue(ru.all { it.name.startsWith("Гарри Поттер") && it.id != chamber.id })
            assertTrue(
                catalog.franchise(ru.last(), false).all { it.name.startsWith("Harry Potter") }
            )
            for ((prefix, count) in
                listOf("Один дома" to 6, "Хоббит" to 3, "Властелин колец" to 3)) {
                val group = FilmSelection.search(prefix, true)
                assertEquals(count, group.size)
                for (film in group) {
                    assertEquals(group - film, catalog.franchise(film, true))
                }
            }
            assertTrue(catalog.franchise(chamber.copy(series = true), true).isEmpty())
            assertTrue(catalog.franchise(Commons.title(true), true).isEmpty())
            assertTrue(catalog.franchise(chamber.copy(id = "tt1234567\""), true).isEmpty())
            assertEquals(0, server.requestCount)
        }
    }

    private fun film(
        id: String,
        date: String,
        en: String? = "A",
        ru: String? = null,
        common: String? = null,
        series: String? = "series",
    ): JSONObject {
        fun value(text: String?) = text?.let { JSONObject().put("value", it) }
        return JSONObject()
            .put("series", value(series))
            .put("imdb", value(id))
            .put("released", value(date + "T00:00:00Z"))
            .put("en", value(en))
            .put("common", value(common))
            .put("ru", value(ru))
    }

    private fun MockWebServer.reply(vararg rows: JSONObject) {
        enqueue(MockResponse().setBody("""{"results":{"bindings":[${rows.joinToString()}]}}"""))
    }

    @Test
    fun narrowSeriesWinsOverUniverseAndRowsAreValidatedAndLocalized() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val catalog = Catalog(base = base, wikidata = "$base/sparql")
            val seed = Title("tt1234567", "Private name", "2011")
            val previous = film("tt1234568", "2001-02-01", null, "Начало серии", "First")
            server.reply(
                film(seed.id, "2011-01-01", series = "universe"),
                film("tt1234568", "2001-02-01", series = "universe"),
                film("tt1234569", "2012-01-01", series = "universe"),
                film("tt1234570", "2013-01-01", series = "universe"),
                film("tt1234569", "2012-01-01", "Three"),
                previous,
                previous,
                film(seed.id, "2011-01-01"),
                film("tt1234570", "2999-01-01"),
                film("tt1234571", "2020-02-31"),
                film("tt1234572", "2001-01-01", null),
                film("bad", "2001-01-01"),
                film("tt1234573", "2001-01-01", series = "unrelated"),
            )
            val ru = catalog.franchise(seed, true)
            assertEquals(listOf("tt1234568", "tt1234569"), ru.map { it.id })
            assertEquals(listOf("Начало серии", "Three"), ru.map { it.name })
            assertTrue(ru.all { !it.series && it.poster?.contains(it.id) == true })
            val query = server.takeRequest().requestUrl!!.queryParameter("query")!!
            assertTrue(query.contains(seed.id) && !query.contains(seed.name))
            assertEquals(listOf("First", "Three"), catalog.franchise(seed, false).map { it.name })
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setBody("""{"meta":{"id":"tt1234568","name":"First"}}"""))
            assertEquals("Начало серии", catalog.details(ru.first(), true).name)
        }
    }

    @Test
    fun transientErrorsDoNotHideDirectSequelsOnRetry() = runBlocking {
        MockWebServer().use { server ->
            val catalog = Catalog(wikidata = server.url("/").toString())
            val seed = Title("tt1234567", "Name", "2010")
            server.enqueue(MockResponse().setResponseCode(429))
            server.enqueue(MockResponse().setBody("malformed"))
            server.reply(
                film("tt1234569", "2012-06-01", series = null),
                film("tt1234568", "2012-02-01", series = null),
                film(seed.id, "2010-01-01"),
            )
            repeat(2) { assertTrue(catalog.franchise(seed, true).isEmpty()) }
            assertEquals(
                listOf("tt1234568", "tt1234569"),
                catalog.franchise(seed, true).map { it.id },
            )
            assertEquals(3, server.requestCount)
        }
    }
}
