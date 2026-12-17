package tv.cinevia

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import tv.cinevia.core.*

val Context.preferences by preferencesDataStore("settings")

@Entity
data class Saved(
    @PrimaryKey val id: String,
    val name: String,
    val year: String,
    val series: Boolean,
    val poster: String?,
    val backdrop: String?,
    val demo: Int?,
    val favorite: Boolean,
    val updated: Long,
) {
    fun title() = Title(id, name, year, series, poster, backdrop, demo = demo)
}

@Entity
data class Progress(
    @PrimaryKey val key: String,
    val titleId: String,
    val season: Int?,
    val number: Int?,
    val cut: String,
    val position: Long,
    val duration: Long,
    val variant: String,
    val language: String?,
    val studio: String?,
    val time: Long,
)

@Dao
interface Library {
    @Query("SELECT * FROM Saved ORDER BY updated DESC") fun all(): Flow<List<Saved>>

    @Query("SELECT * FROM Progress ORDER BY time DESC") fun progress(): Flow<List<Progress>>

    @Upsert suspend fun upsert(s: Saved)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertIfMissing(s: Saved)

    @Query("UPDATE Saved SET updated=:time WHERE id=:id") suspend fun touch(id: String, time: Long)

    @Upsert suspend fun checkpoint(p: Progress)

    @Transaction
    suspend fun record(row: Saved, mark: Progress) {
        insertIfMissing(row)
        touch(row.id, mark.time)
        checkpoint(mark)
    }

    @Query("SELECT * FROM Progress WHERE key=:key") suspend fun find(key: String): Progress?
}

@Database(entities = [Saved::class, Progress::class], version = 1, exportSchema = true)
abstract class CinemaDb : RoomDatabase() {
    abstract fun library(): Library
}

fun Title.saved(favorite: Boolean) =
    Saved(id, name, year, series, poster, background, demo, favorite, System.currentTimeMillis())

val covers =
    listOf(
        R.drawable.sky0,
        R.drawable.sky1,
        R.drawable.sky2,
        R.drawable.sky3,
        R.drawable.sky4,
        R.drawable.sky5,
        R.drawable.sky6,
        R.drawable.sky7,
    )
val reels =
    listOf(
        R.raw.orbit0,
        R.raw.orbit1,
        R.raw.orbit2,
        R.raw.orbit3,
        R.raw.orbit4,
        R.raw.orbit5,
        R.raw.orbit6,
        R.raw.orbit7,
    )

fun demoTitles(ru: Boolean): List<Title> {
    val names =
        if (ru)
            listOf(
                "За орбитой",
                "Северный свет",
                "После заката",
                "Сигнал",
                "Тихий город",
                "Параллакс",
            )
        else
            listOf(
                "Beyond Orbit",
                "Northern Lights",
                "After Dusk",
                "Signal",
                "The Quiet City",
                "Parallax",
            )
    val lines =
        if (ru)
            listOf(
                "Путник встречает метеорный поток на краю далёкой планеты.",
                "Свет маяка скользит над хвойным лесом.",
                "Последние лучи солнца отражаются в окнах пустого города.",
                "Одинокий маяк встречает рассвет в горах.",
                "Два вечера над городом, который никогда не спит.",
                "Знакомый горизонт меняется с каждой новой орбитой.",
            )
        else
            listOf(
                "A traveller watches a meteor shower on a distant planet.",
                "A beacon shines above a forest of pines.",
                "The last sunlight fills the windows of an empty city.",
                "A mountain beacon meets the dawn.",
                "Two evenings above a city that never sleeps.",
                "Each orbit changes a familiar horizon.",
            )
    return names.indices.map { i ->
        val serial = i >= 4
        Title(
            "demo$i",
            names[i],
            "2026",
            serial,
            description = lines[i],
            duration =
                if (i == 0) "0:36"
                else if (serial) (if (ru) "2 серии" else "2 episodes") else "0:22",
            genre = if (ru) "Анимация" else "Animation",
            demo = i,
            episodes =
                if (serial)
                    listOf(
                        Episode(1, 1, names[i]),
                        Episode(1, 2, if (ru) "Возвращение" else "Return"),
                    )
                else emptyList(),
        )
    }
}

object DemoProvider : Provider {
    override suspend fun variants(t: Title, episode: Episode?): List<Variant> {
        val n = t.demo!! + if (episode?.number == 2) 2 else 0
        fun reel(i: Int) =
            assess("720p AVC · RU / EN · AAC", stream = Stream.Demo(i)).copy(audio = Audio.RU)
        return if (n == 0)
            listOf(
                reel(n).copy(cut = Cut.EXTENDED),
                reel(n).copy(stream = Stream.Demo(0, 20000L), cut = Cut.THEATRICAL),
            )
        else listOf(reel(n))
    }
}
