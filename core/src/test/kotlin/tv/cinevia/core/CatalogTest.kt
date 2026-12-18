package tv.cinevia.core

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    @Test
    fun editionRegressions() {
        val tv =
            assess(
                "TV Extended Cut • 1080p • Dub 🇷🇺 👤 14",
                stream = Stream.Torrent("a", 0, emptyList()),
            )
        val old = assess("Director's Cut DVDRip • Dub 🇷🇺 👤 100")
        val remaster = assess("Extended Edition • HDR10 • 2160p • Dub 🇷🇺 👤 12", "4K")
        val mixed = assess("Extended • 1080p • Dub 🇷🇺 👤 80", "4K")
        val standard = assess("Theatrical • 2160p • Dub 🇷🇺 👤 50", "4K")
        assertEquals(Cut.TV, tv.cut)
        assertEquals(Cut.TV, assess("Расширенная ТВ-версия").cut)
        assertEquals(Cut.EXTENDED, assess("Расширенная версия").cut)
        assertEquals(Cut.FAN, assess("Фанатский монтаж Extended").cut)
        assertEquals(Cut.UNKNOWN, assess("Film v2.1 Open Matte Pan & Scan").cut)
        assertEquals(Cut.UNKNOWN, assess("Theatrical + Extended").cut)
        assertTrue(
            assess("Russian subtitles / Sub Rus").let { it.audio == Audio.UNKNOWN && !it.dub }
        )
        assertTrue(old.cut == Cut.DIRECTOR && old.height == null)
        assertEquals(Cut.DIRECTOR, assess("Director’s Cut").cut)
        assertTrue(remaster.cut == Cut.EXTENDED && remaster.height == 2160)
        assertTrue(mixed.conflict && mixed.height == 1080)
        assertEquals(Cut.THEATRICAL, standard.cut)
        assertEquals(remaster, listOf(old, mixed, standard, remaster).rank(Ability(), true).first())
        assertEquals(tv, listOf(standard, tv).rank(Ability(), true).first())
        assertEquals(
            standard,
            listOf(remaster.copy(seeds = 0), standard).rank(Ability(), true).first(),
        )
        assertTrue((tv.stream as Stream.Torrent).index == 0 && tv.audio == Audio.HINT && tv.dub)
        assertEquals(tv, listOf(remaster, tv).rank(Ability(slow = true), true).first())
        assertFalse(Ability(hdr = emptySet()).supports(remaster))
        assertEquals("ru", language("RU-ru"))
        assertEquals("ru", language("rus"))
        assertNull(assess("1080p").seeds)
        val verified = old.copy(audio = Audio.RU)
        assertEquals(verified, listOf(tv, verified).rank(Ability(), true).first())
    }

    @Test
    fun episodeOrderAndResume() {
        val e1 = Episode(1, 3)
        val e2 = Episode(2, 1)
        val t = Title("tt1234567", "test", "", true, episodes = listOf(Episode(0, 1), e1, e2))
        assertEquals(e1, t.first())
        assertFalse("Season 2 pack".matchesEpisode(e1))
        assertTrue("Season 2 pack".matchesEpisode(e2))
        assertEquals(e2, t.next(e1))
        assertNull(t.next(e2))
        assertNotEquals(progressKey(t, e1, Cut.TV), progressKey(t, e1, Cut.EXTENDED))
        assertNotEquals(progressKey(t, e1, Cut.TV), progressKey(t, e2, Cut.TV))
        assertEquals(0L, resumeAt(2500, 10000, 12000))
        assertEquals(2500L, resumeAt(2500, 10000, 10001))
    }

    @Test
    fun lateRequestsAreCancelled() = runTest {
        var cancelled = false
        val terms = flow {
            emit("slow")
            delay(400)
            emit("fast")
        }
        val results =
            terms
                .latestSearch {
                    if (it == "slow")
                        try {
                            delay(1000)
                        } finally {
                            cancelled = !currentCoroutineContext().isActive
                        }
                    it
                }
                .toList()
        assertTrue(cancelled)
        assertEquals(listOf("fast"), results)
    }

    @Test
    fun protocolAndIds() = runBlocking {
        MockWebServer().use { s ->
            val api = Catalog(base = s.url("/").toString().trimEnd('/'))
            fun answer(body: String) {
                s.enqueue(MockResponse().setBody(body))
            }
            answer(
                """{"metas":[{"id":"tt1234567","name":"One","other":1},{"id":"tt1234567"},{"id":"tt1234568","name":"One","releaseInfo":"1998"}]}"""
            )
            val list = api.list(true, "А / B", true)
            assertEquals(2, list.size)
            assertEquals("/catalog/series/top/search=%D0%90%20%2F%20B.json", s.takeRequest().path)
            answer(
                """{"meta":{"id":"tt1234567","videos":[{"season":0,"episode":1},{"season":2,"number":3}]}}"""
            )
            val t = api.details(list.first(), true)
            s.takeRequest()
            val provider = Addon(s.url("/custom/manifest.json").toString())
            answer("""{"resources":[{"name":"stream","types":["series"]}]}""")
            val hash = "b".repeat(40)
            answer(
                """{"streams":[{"infoHash":"$hash","fileIdx":0},{"infoHash":"$hash"},{"infoHash":"$hash"},{"url":"https://example.org/a.m3u8"},{"externalUrl":"https://example.org/b"},{"title":"S01E01","url":"https://example.org/c"}]}"""
            )
            val variants = provider.variants(t, t.first())
            assertEquals("/custom/manifest.json", s.takeRequest().path)
            assertEquals("/custom/stream/series/tt1234567:2:3.json", s.takeRequest().path)
            assertEquals(4, variants.size)
            assertEquals(0, (variants[0].stream as Stream.Torrent).index)
            assertNull((variants[1].stream as Stream.Torrent).index)
            assertTrue(variants[3].stream is Stream.External)
            answer("""{"metas":[]}""")
            assertTrue(api.list(false, "", true).isEmpty())
        }
    }

    @Test
    fun russianSearchAndOptionalNames() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/").toString().trimEnd('/')
            val api = Catalog(base = base, wikidata = base + "/sparql")
            fun reply(json: String) {
                server.enqueue(MockResponse().setBody(json))
            }
            reply(
                """{"metas":[{"id":"tt1234567","name":"The Coast","releaseInfo":"2011"},{"id":"tt1234568","name":"The Coast","releaseInfo":"2019"}]}"""
            )
            val hits = api.list(false, "Берег", true)
            assertEquals(
                "/catalog/movie/top/search=%D0%91%D0%B5%D1%80%D0%B5%D0%B3.json",
                server.takeRequest().path,
            )
            reply(
                """{"results":{"bindings":[{"imdb":{"value":"tt1234567"},"name":{"value":"Берег"}},{"imdb":{"value":"tt1234569"},"name":{"value":"Unrelated"}}]}}"""
            )
            api.translate(hits + Title("invalid", "Test", ""))
            val query = server.takeRequest().requestUrl!!.queryParameter("query")!!
            assertTrue(query.contains("tt1234567") && query.contains("tt1234568"))
            assertFalse(query.contains("Берег") || query.contains("invalid"))
            assertEquals(listOf("Берег", "The Coast"), hits.map { api.localized(it).name })
            assertEquals("Other", api.localized(Title("tt1234569", "Other", "")).name)
            reply(
                """{"meta":{"id":"tt1234567","name":"The Coast","runtime":"100 min","genres":["Adventure","Unknown"]}}"""
            )
            val detail = api.details(hits.first(), true)
            assertEquals("Берег", detail.name)
            assertEquals("Приключения", detail.genre)
            assertEquals("100 мин", detail.duration)
            reply(
                """{"meta":{"id":"tt1234567","name":"The Coast","runtime":"100 min","genres":["Adventure","Unknown"]}}"""
            )
            assertEquals("The Coast", api.details(hits.first(), false).name)
            server.enqueue(MockResponse().setResponseCode(429))
            api.translate(hits)
            assertEquals("The Coast", api.localized(hits.last()).name)
            api.translate(listOf(hits.first()))
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun releasesExcludeFutureAndUnknownDates() = runBlocking {
        MockWebServer().use { server ->
            val api = Catalog(base = server.url("/").toString().trimEnd('/'))
            fun reply(rows: String) {
                server.enqueue(MockResponse().setBody("""{"metas":[$rows]}"""))
            }
            val first =
                """{"imdb_id":"tt1234568","name":"Rank 1","released":"2025-01-05T00:00:00Z"}"""
            val second = """{"id":"tt1234567","name":"Rank 2","released":"2025-01-06"}"""
            reply("""$first,{"id":"tt1234569","released":"2025-01-07"},{"id":"tt1234570"}""")
            reply("""$second,$first,{"id":"tt1234571","released":"2024-02-31"}""")
            val recent = api.releases(false, java.time.LocalDate.parse("2025-01-06"))
            assertEquals(listOf("Rank 2", "Rank 1"), recent.map { it.name })
            assertEquals(
                setOf("/catalog/movie/year.json", "/catalog/movie/year/skip=50.json"),
                setOf(server.takeRequest().path, server.takeRequest().path),
            )
        }
    }

    @Test
    fun descriptionLanguageAndQuota() = runBlocking {
        MockWebServer().use { server ->
            val api = Catalog(translation = server.url("/translate").toString())
            val t = Title("tt1234567", "Name", "1998", description = "Public synopsis.")
            assertEquals(t.description, api.overview(t, false))
            assertEquals("", api.summary(t, true))
            server.enqueue(
                MockResponse().setBody("""{"responseData":{"translatedText":"Описание фильма."}}""")
            )
            assertEquals("Описание фильма.", api.overview(t, true))
            assertEquals("Описание фильма.", api.overview(t, true))
            assertEquals(t.description, api.overview(t, false))
            val url = server.takeRequest().requestUrl!!
            assertEquals(setOf("q", "langpair"), url.queryParameterNames)
            assertEquals(t.description, url.queryParameter("q"))
            assertEquals("en|ru", url.queryParameter("langpair"))
            assertEquals(
                "Украденная картина",
                api.overview(t.copy(id = "tt1234568", description = "Украденная картина"), true),
            )
            server.enqueue(
                MockResponse().setBody("""{"quotaFinished":true,"responseStatus":429}""")
            )
            for (id in listOf("tt1234569", "tt1234570")) {
                assertEquals(
                    "Описание на русском пока недоступно",
                    api.overview(t.copy(id = id), true),
                )
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun episodesAreOrderedLocalizedAndReleased() = runBlocking {
        MockWebServer().use { server ->
            val api = Catalog(base = server.url("/").toString().trimEnd('/'))
            val t = Title("tt1234567", "Name", "2001", series = true)
            fun reply() =
                server.enqueue(
                    MockResponse()
                        .setBody(
                            """{"meta":{"id":"tt1234567","videos":[
                {"season":2,"episode":1,"name":"Next"},
                {"season":1,"episode":2,"name":"Finale","translations":{"ru":{"name":"Финал"}}},
                {"season":1,"episode":2},{"season":0,"episode":1},
                {"season":2,"episode":0},{"season":2,"episode":2,"firstAired":"2999-01-01"}
            ]}}"""
                        )
                )
            reply()
            val ru = api.details(t, true)
            assertEquals(3, ru.episodes.size)
            assertEquals("Финал", ru.first()?.title)
            assertEquals("Серия 1", ru.next(ru.first())?.title)
            assertEquals(ru.first(), ru.previous(ru.episodes.last()))
            reply()
            assertEquals("Finale", api.details(t, false).first()?.title)
        }
    }

    @Test
    fun statusAndTimeout() = runBlocking {
        MockWebServer().use { s ->
            val client =
                JsonClient(OkHttpClient.Builder().readTimeout(300, TimeUnit.MILLISECONDS).build())
            val url = s.url("/").toString()
            for (code in listOf(429, 404, 206)) {
                s.enqueue(MockResponse().setResponseCode(code).setBody("{}"))
                assertEquals(
                    code,
                    (runCatching { client.get(url) }.exceptionOrNull() as HttpFailure).status,
                )
            }
            s.enqueue(MockResponse().setBody("{}").setBodyDelay(1, TimeUnit.SECONDS))
            assertTrue(runCatching { client.get(url) }.exceptionOrNull() is java.io.IOException)
        }
    }
}
