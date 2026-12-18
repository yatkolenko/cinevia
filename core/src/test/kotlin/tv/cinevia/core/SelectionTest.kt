package tv.cinevia.core

import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SelectionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun collections() {
        val ru = FilmSelection.sagas(true)
        assertEquals(20, ru.distinctBy { it.id }.size)
        for ((key, count) in
            listOf("Один дома" to 6, "Гарри" to 8, "Хоббит" to 3, "Властелин колец" to 3)) {
            assertEquals(count, FilmSelection.search(key, true).size)
        }
        assertEquals("1990", FilmSelection.search("Один дома", true).first().year)
        assertEquals(ru.map { it.id }, FilmSelection.sagas(false).map { it.id })
        assertTrue(FilmSelection.rated(true).zipWithNext().all { it.first.kp!! >= it.second.kp!! })
    }

    @Test
    fun ratingsAndNamesPersist() = runBlocking {
        MockWebServer().use { server ->
            val dir = folder.newFolder()
            val base = server.url("/").toString().trimEnd('/')
            val scores = KinoRatings(dir, base)
            server.enqueue(
                MockResponse()
                    .setBody("""<rating><kp_rating num_vote="147">8.544</kp_rating></rating>""")
            )
            assertEquals(8.544, scores.score("tt0099785")!!, 0.001)
            assertEquals("/8124.xml", server.takeRequest().path)
            assertEquals(8.544, KinoRatings(dir, base).score("tt0099785")!!, 0.001)
            val a = Catalog(wikidata = base, cacheDir = dir, translation = base)
            val t = Title("tt1234567", "A film", "2001", description = "Test.")
            server.enqueue(
                MockResponse()
                    .setBody(
                        """{"results":{"bindings":[{"imdb":{"value":"tt1234567"},"name":{"value":"Фильм"}}]}}"""
                    )
            )
            a.translate(listOf(t))
            server.enqueue(
                MockResponse().setBody("""{"responseData":{"translatedText":"Проверка."}}""")
            )
            a.overview(t, true)
            val b = Catalog(wikidata = base, cacheDir = dir, translation = base)
            b.restoreNames()
            assertEquals("Фильм", b.localized(t).name)
            assertEquals("A film", b.localized(t, false).name)
            assertEquals("Проверка.", b.overview(t, true))
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun compatibleFallbackAndVoiceLabels() {
        val a =
            assess(
                "Dub | MVO | DVO | AVO 🇷🇺 👤 1 2160p",
                stream = Stream.Torrent("a", 0, emptyList()),
            )
        val b =
            assess(
                "Dub 🇷🇺 👤 93 1080p",
                stream = Stream.Torrent("b", 0, listOf("tracker:udp://tracker.example")),
            )
        assertEquals(setOf(Voice.DUB, Voice.MULTI, Voice.DUO, Voice.SOLO), a.voices)
        assertEquals(b, listOf(a, b).rank(Ability(), true).first())
        assertEquals(listOf(a, b), listOf(a, b).startupChoices(a, Ability(), false))
        assertEquals(listOf(a), listOf(a, b).startupChoices(a, Ability(), true))
        val wrong =
            listOf(
                b.copy(cut = Cut.EXTENDED),
                b.copy(audio = Audio.UNKNOWN),
                b.copy(dub = false),
                b.copy(conflict = true),
                b.copy(seeds = 0),
            )
        assertEquals(listOf(a), wrong.startupChoices(a, Ability(), false))
    }

    @Test
    fun qualityAndAudioDoNotDependOnASpecificPeer() {
        fun copy(id: String, name: String) =
            assess(name + " 🇷🇺", stream = Stream.Torrent(id, 0, emptyList()))
        val a = copy("a", "Director's Cut Dub 1080p")
        val b = copy("b", "Director's Cut Dub 1080p")
        val low = copy("c", "Director's Cut Dub 720p")
        val other = copy("d", "Director's Cut MVO 1080p")
        val theatrical = copy("e", "Theatrical Dub 1080p")
        val list = listOf(a, low, other, theatrical, b)
        assertEquals(mapOf(720 to low), list.qualityChoices(a, Ability(), Voice.DUB))
        assertTrue(list.qualityChoices(a, Ability(), Voice.MULTI).isEmpty())
        assertEquals(3, list.editions(Ability(), 1080, true).size)
        assertEquals(low, list.editions(Ability(), 720, true).single().first)
        assertEquals(listOf(a, b), list.startupChoices(a, Ability(), false, Voice.DUB, 1080))
        assertEquals(listOf(a), list.startupChoices(a, Ability(), true, Voice.DUB, 1080))
    }

    /** Listing and ranking only. This test never constructs a Swarm or opens a media URL. */
    @Test
    fun liveCatalogMatrix() = runBlocking {
        assumeTrue(System.getenv("CINEVIA_LISTINGS") == "yes")
        val provider = Addon(System.getenv("CINEVIA_VIDEO_SOURCE") ?: "https://torrentio.strem.fun")
        val catalog = Catalog()
        val device =
            Ability(
                maxHeight = 1080,
                codecs = setOf("AVC", "HEVC", "VP9"),
                hdr = emptySet(),
                sound = emptySet(),
            )
        var failed = 0
        for (t in FilmSelection.sagas(true)) {
            try {
                val detail = catalog.details(t, true)
                assertEquals(t.id, detail.id)
                val candidates = provider.variants(t, null).rank(device, true)
                val usable =
                    candidates.filter { device.supports(it) && it.cut != Cut.FAN && !it.conflict }
                val best = usable.firstOrNull()
                val russian = usable.filter { it.audio == Audio.HINT }
                val voices = russian.flatMap { it.voices }.toSet()
                val direct = candidates.count { it.stream is Stream.Direct }
                println(
                    "SET " +
                        listOf(
                                t.id,
                                detail.year,
                                candidates.size,
                                direct,
                                russian.size,
                                best?.height,
                                best?.seeds,
                                best?.discovery,
                                voices.joinToString(","),
                            )
                            .joinToString("|")
                )
                if (best == null) failed++
            } catch (e: Exception) {
                println("SET " + t.id + "|unavailable|" + e.javaClass.simpleName)
                failed++
            }
        }
        assertEquals(0, failed)
    }
}
