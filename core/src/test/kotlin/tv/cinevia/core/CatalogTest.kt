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
