package tv.cinevia.core

import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MovieChartsTest {
    private val streaming = "/justwatch-streaming-charts"
    private val extras =
        (2..11).joinToString(",") {
            """{"imdb_id":"tt${8000000 + it}","title":"Extra $it","release_year":2026,"mediatype":"movie","rank":$it}"""
        }

    private fun chart(label: String, vararg titles: String) =
        "<h1>United States $label Streaming Charts: Movies</h1>" +
            (titles.toList() + (2..11).map { "Extra $it (2026)" }).withIndex().joinToString("") {
                """<article class="jw-chart-card">
                    <span class="jw-chart-card__rank">#${it.index + 1}</span>
                    <a class="jw-chart-card__title" href="/movie/foo">${it.value}</a>
                </article>"""
            }

    private fun MockWebServer.serve(vararg answers: Pair<String, String>): MovieCharts {
        val data = answers.toMap()
        dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = data[request.path] ?: return MockResponse().setResponseCode(404)
                    return MockResponse().setBody(body)
                }
            }
        val base = url("/").toString().trimEnd('/')
        return MovieCharts(catalog = Catalog(base = base), base = base)
    }

    @Test
    fun periodPagesDetermineOrderAndShareOneIdLookup() = runBlocking {
        MockWebServer().use { server ->
            val api =
                server.serve(
                    "$streaming/json/" to
                        """[
                            {"imdb_id":"tt1234567","title":"A & B","release_year":2026,"mediatype":"movie","rank":1},
                            {"imdb_id":"tt0099785","title":"Home Alone","release_year":1990,"mediatype":"movie","rank":2},
                            {"imdb_id":"tt1234568","title":"A & B","release_year":1999,"mediatype":"movie","rank":3},
                            $extras
                        ]""",
                    "$streaming?rank=1" to chart("Daily", "Home Alone (1990)", "A &amp; B (2026)"),
                    "$streaming?rank=30" to chart("Monthly", "A &amp; B (1999)", "A &amp; B (2026)"),
                )
            val day = async { api.top(ChartPeriod.DAY, true) }
            val month = async { api.top(ChartPeriod.MONTH, false) }
            assertEquals(listOf("tt0099785", "tt1234567"), day.await().take(2).map { it.id })
            assertEquals("Один дома", day.await().first().name)
            assertEquals(listOf("tt1234568", "tt1234567"), month.await().take(2).map { it.id })
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun wrongPeriodCannotReplaceDailyChart() = runBlocking {
        MockWebServer().use { server ->
            val api =
                server.serve(
                    "$streaming/json/" to
                        """[{"imdb_id":"tt1234567","title":"A","release_year":2026,"mediatype":"movie","rank":1},$extras]""",
                    "$streaming?rank=1" to chart("Weekly", "A (2026)"),
                )
            val failure = runCatching { api.top(ChartPeriod.DAY, true) }.exceptionOrNull()
            assertTrue(failure is IOException)
        }
    }

    @Test
    fun newEntriesRequireExactUniqueMatchesAndKeepTheirRank() = runBlocking {
        MockWebServer().use { server ->
            val api =
                server.serve(
                    "$streaming/json/" to
                        """[{"imdb_id":"tt1234567","title":"A","release_year":2026,"mediatype":"movie","rank":1},$extras]""",
                    "$streaming?rank=1" to chart("Daily", "B (2026)", "A (2026)"),
                    "$streaming?rank=30" to chart("Monthly", "C (2026)", "A (2026)"),
                    "/catalog/movie/top/search=B.json" to
                        """{"metas":[{"id":"tt1234568","name":"B","releaseInfo":"2016"},{"id":"tt1234569","name":"B","releaseInfo":"2026"}]}""",
                    "/catalog/movie/top/search=C.json" to
                        """{"metas":[{"id":"tt1234570","name":"C","releaseInfo":"2026"},{"id":"tt1234571","name":"C","releaseInfo":"2026"}]}""",
                )
            assertEquals(
                listOf("tt1234569", "tt1234567"),
                api.top(ChartPeriod.DAY, false).take(2).map { it.id },
            )
            val failure = runCatching { api.top(ChartPeriod.MONTH, false) }.exceptionOrNull()
            assertTrue(failure is IOException)
        }
    }

    @Test
    fun pastYearUsesMdbListRanksAndExcludesInvalidOrDuplicateMovies() = runBlocking {
        MockWebServer().use { server ->
            val api =
                server.serve(
                    "/most-watched/json/" to
                        """[
                            {"imdb_id":"tt1234567","title":"Second","release_year":2025,"mediatype":"movie","rank":1},
                            {"imdb_id":"tt1234568","title":"First","release_year":1990,"mediatype":"movie","rank":0},
                            $extras,
                            {"imdb_id":"tt1234568","title":"Duplicate","release_year":1990,"mediatype":"movie","rank":12},
                            {"imdb_id":"bad","title":"Invalid","release_year":2020,"mediatype":"movie","rank":13},
                            {"imdb_id":"tt1234569","title":"Show","release_year":1990,"mediatype":"show","rank":14}
                        ]"""
                )
            val results = api.top(ChartPeriod.YEAR, false)
            assertEquals(listOf("First", "Second"), results.take(2).map { it.name })
            assertEquals(12, results.size)
        }
    }

    @Test
    fun liveChartMetadata() = runBlocking {
        assumeTrue(System.getenv("CINEVIA_CHARTS") == "yes")
        val api = MovieCharts()
        ChartPeriod.entries
            .map { period ->
                async {
                    val list = api.top(period, true)
                    println(
                        "$period: " + list.size + " movies, top ten " + list.take(10).map { it.id }
                    )
                    assertTrue(period.name, list.size > 10)
                    assertEquals(list.size, list.distinctBy { it.id }.size)
                }
            }
            .awaitAll()
        Unit
    }
}
