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
    fun title() = Title(id, name, year, series, poster, backdrop)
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
    Saved(
        id,
        originalName,
        year,
        series,
        poster,
        background,
        null,
        favorite,
        System.currentTimeMillis(),
    )

fun Progress.matches(e: Episode?) = season == e?.season && number == e?.number

fun List<Progress>.latestFor(title: Title) = firstOrNull { it.titleId == title.id }

fun Title.resumeEpisode(mark: Progress?, exact: Boolean = false): Episode? {
    if (mark == null) return first()
    val found = episodes.firstOrNull { mark.matches(it) } ?: return first()
    return if (!exact && mark.position == 0L) next(found) ?: found else found
}
