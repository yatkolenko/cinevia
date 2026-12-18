package tv.cinevia.core

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Public IDs, titles and individual KinoPoisk scores checked on 2026-12-18. This is a Cinevia
 * selection. It does not reproduce the ordering of a provider chart.
 */
object FilmSelection {
    data class Film(
        val id: String,
        val kp: String,
        val year: String,
        val ru: String,
        val en: String,
        val score: Double,
    ) {
        fun title(russian: Boolean) =
            metahubTitle(id, if (russian) ru else en, year, originalName = en, kp = score)
    }

    private fun films(data: String) =
        data.trim().lines().map {
            val fields = it.split('|')
            Film(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5].toDouble())
        }

    // One block per series, in release order. These links also work offline.
    private val series =
        """
tt0241527|689|2001|Гарри Поттер и философский камень|Harry Potter and the Sorcerer's Stone|8.321
tt0295297|688|2002|Гарри Поттер и Тайная комната|Harry Potter and the Chamber of Secrets|8.159
tt0304141|322|2004|Гарри Поттер и узник Азкабана|Harry Potter and the Prisoner of Azkaban|8.258
tt0330373|8408|2005|Гарри Поттер и Кубок огня|Harry Potter and the Goblet of Fire|7.989
tt0373889|48356|2007|Гарри Поттер и Орден Феникса|Harry Potter and the Order of the Phoenix|7.856
tt0417741|89515|2009|Гарри Поттер и Принц-полукровка|Harry Potter and the Half-Blood Prince|7.866
tt0926084|276762|2010|Гарри Поттер и Дары Смерти. Часть 1|Harry Potter and the Deathly Hallows: Part 1|7.919
tt1201607|407636|2011|Гарри Поттер и Дары Смерти. Часть 2|Harry Potter and the Deathly Hallows: Part 2|8.175

tt0903624|278522|2012|Хоббит: Нежданное путешествие|The Hobbit: An Unexpected Journey|8.12
tt1170358|408876|2013|Хоббит: Пустошь Смауга|The Hobbit: The Desolation of Smaug|8.037
tt2310332|694633|2014|Хоббит: Битва пяти воинств|The Hobbit: The Battle of the Five Armies|7.917

tt0120737|328|2001|Властелин колец: Братство Кольца|The Lord of the Rings: The Fellowship of the Ring|8.634
tt0167261|312|2002|Властелин колец: Две крепости|The Lord of the Rings: The Two Towers|8.63
tt0167260|3498|2003|Властелин колец: Возвращение короля|The Lord of the Rings: The Return of the King|8.692

tt0099785|8124|1990|Один дома|Home Alone|8.282
tt0104431|5928|1992|Один дома 2: Потерявшийся в Нью-Йорке|Home Alone 2: Lost in New York|8.037
tt0119303|20789|1997|Один дома 3|Home Alone 3|5.709
tt0329200|81576|2002|Один дома 4|Home Alone 4: Taking Back the House|3.086
tt2308733|673340|2012|Один дома 5|Home Alone: The Holiday Heist|2.77
tt11012066|1312838|2021|Один дома 6|Home Sweet Home Alone|2.952
"""
            .trim()
            .split("\n\n")
            .map(::films)

    private val entries =
        series.flatten() +
            films(
                """
tt0111161|326|1994|Побег из Шоушенка|The Shawshank Redemption|9.111
tt0816692|258687|2014|Интерстеллар|Interstellar|8.685
tt0120689|435|1999|Зелёная миля|The Green Mile|9.08
tt0109830|448|1994|Форрест Гамп|Forrest Gump|8.919
tt1675434|535341|2011|1+1|The Intouchables|8.868
tt0108052|329|1994|Список Шиндлера|Schindler's List|8.852
tt1375666|447301|2010|Начало|Inception|8.672
tt0133093|301|1999|Матрица|The Matrix|8.501
tt0110912|342|1994|Криминальное чтиво|Pulp Fiction|8.656
tt0137523|361|1999|Бойцовский клуб|Fight Club|8.682
tt0468569|111543|2008|Тёмный рыцарь|The Dark Knight|8.54
tt0120815|371|1998|Спасти рядового Райана|Saving Private Ryan|8.189
tt0088763|476|1985|Назад в будущее|Back to the Future|8.648
tt0110357|2360|1994|Король Лев|The Lion King|8.774
tt0118799|381|1997|Жизнь прекрасна|Life Is Beautiful|8.63
tt0145487|838|2002|Человек-паук|Spider-Man|7.809
tt0172495|474|2000|Гладиатор|Gladiator|8.594
tt0266543|7908|2003|В поисках Немо|Finding Nemo|7.943
tt0325980|4374|2003|Пираты Карибского моря: Проклятие Чёрной жемчужины|Pirates of the Caribbean: The Curse of the Black Pearl|8.393
tt0361748|9691|2009|Бесславные ублюдки|Inglourious Basterds|8.052
tt0110413|389|1994|Леон|Leon: The Professional|8.667
tt0120382|4541|1998|Шоу Трумана|The Truman Show|8.283
tt0120338|2213|1997|Титаник|Titanic|8.388
tt0102926|345|1991|Молчание ягнят|The Silence of the Lambs|8.332
tt0253474|355|2002|Пианист|The Pianist|8.472
tt0068646|325|1972|Крёстный отец|The Godfather|8.708
tt0209144|335|2000|Помни|Memento|7.868
tt0211915|341|2001|Амели|Amelie|8.04
tt0317248|439|2002|Город Бога|City of God|8.008
tt0130827|413|1998|Беги, Лола, беги|Run Lola Run|7.545
tt0080684|338|1980|Звёздные войны. Эпизод V: Империя наносит ответный удар|Star Wars: Episode V - The Empire Strikes Back|8.137
tt0114709|482|1995|История игрушек|Toy Story|7.951
tt0405094|126196|2006|Жизнь других|The Lives of Others|8.13
tt0372784|47237|2005|Бэтмен: Начало|Batman Begins|7.933
tt0120586|382|1998|Американская история Икс|American History X|8.291
tt0107290|7121|1993|Парк юрского периода|Jurassic Park|7.837
"""
            )
    val byId = entries.associateBy { it.id }

    fun sagas(ru: Boolean) = series.flatten().map { it.title(ru) }

    internal fun franchise(id: String) = series.firstOrNull { films -> films.any { it.id == id } }

    fun rated(ru: Boolean, scores: Map<String, Double> = emptyMap()) =
        entries
            .map { it.title(ru).copy(kp = scores[it.id] ?: it.score) }
            .sortedByDescending { it.kp }

    fun search(term: String, ru: Boolean): List<Title> {
        fun norm(s: String) = s.lowercase().replace('ё', 'е').trim()
        val needle = norm(term)
        if (needle.length < 2) return emptyList()
        return entries
            .filter { norm(it.ru).startsWith(needle) || norm(it.en).startsWith(needle) }
            .map { it.title(ru) }
    }
}

class KinoRatings(
    private val cache: File,
    private val base: String = "https://rating.kinopoisk.ru",
) {
    private val client =
        OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).followRedirects(false).build()
    private val pattern = Regex("""<kp_rating\b[^>]*>([0-9.]+)</kp_rating>""")

    private fun file(id: String) = File(cache, "score-$id")

    fun saved(): Map<String, Double> =
        FilmSelection.byId.keys
            .mapNotNull { id ->
                runCatching {
                        file(id)
                            .takeIf { it.isFile }
                            ?.readText()
                            ?.toDoubleOrNull()
                            ?.takeIf { it > 0 && it <= 10 }
                            ?.let { id to it }
                    }
                    .getOrNull()
            }
            .toMap()

    // Refresh only viewed films. Keep the row stable while the user is navigating.
    suspend fun score(id: String): Double? =
        withContext(Dispatchers.IO) {
            val kp = FilmSelection.byId[id]?.kp ?: return@withContext null
            val path = file(id)
            try {
                if (path.isFile && System.currentTimeMillis() - path.lastModified() in 0..86400000)
                    path
                        .readText()
                        .toDoubleOrNull()
                        ?.takeIf { it > 0 && it <= 10 }
                        ?.let {
                            return@withContext it
                        }
                val request =
                    Request.Builder()
                        .url("$base/$kp.xml")
                        .header(
                            "User-Agent",
                            "cinevia/0.1.8 (https://github.com/yatkolenko/cinevia)",
                        )
                        .build()
                val rating =
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        val xml = response.peekBody(2048).string()
                        pattern.find(xml)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf {
                            it > 0 && it <= 10
                        }
                    }
                if (rating != null) {
                    cache.mkdirs()
                    path.writeText(rating.toString())
                }
                rating
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
}
