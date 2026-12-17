package tv.cinevia.core

import java.io.Closeable
import java.io.IOException
import java.security.MessageDigest
import java.util.LinkedHashMap

internal fun ByteArray.sha1(): ByteArray = MessageDigest.getInstance("SHA-1").digest(this)

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

data class Episode(val season: Int, val number: Int, val title: String = "") {
    val code
        get() = "S" + season.toString().padStart(2, '0') + "E" + number.toString().padStart(2, '0')

    val suffix
        get() = ":$season:$number"
}

private val marker = Regex("""(?i)(?:s(\d{1,3})[. _-]*e|(?<!\d)(\d{1,3})x)(\d{1,4})(?!\d)""")

fun String.matchesEpisode(target: Episode?): Boolean {
    if (target == null) return true
    val tags = marker.findAll(this).toList()
    if (tags.isEmpty()) {
        val seasons =
            Regex("""(?i)(?:\bs|season[ ._-]*|сезон[ ._-]*)(\d{1,3})\b""")
                .findAll(this)
                .map { it.groupValues[1].toInt() }
                .toSet()
        return seasons.isEmpty() || target.season in seasons
    }
    return tags.any {
        (it.groupValues[1] + it.groupValues[2]).toInt() == target.season &&
            it.groupValues[3].toInt() == target.number
    }
}

data class MediaFile(val index: Int, val path: String, val offset: Long, val size: Long)

class TorrentInfo(val length: Int, val hashes: ByteArray, val files: List<MediaFile>) {
    val size = files.last().let { Math.addExact(it.offset, it.size) }

    init {
        require(size > 0 && length in 1..16 * 1024 * 1024)
        require((size - 1) / length + 1 == hashes.size / 20L && hashes.size % 20 == 0)
    }

    fun choices(index: Int?, episode: Episode?): List<MediaFile> {
        val videos =
            files.filter { file ->
                val path = file.path
                file.size > 0 &&
                    path.substringAfterLast('.').lowercase() in
                        setOf("mp4", "mkv", "webm", "m4v", "ts", "mov", "avi") &&
                    !Regex(
                            """(?i)(^|[ ./_-])(sample|trailer|extras?|featurette|трейлер)([ ./_-]|$)"""
                        )
                        .containsMatchIn(path) &&
                    path.matchesEpisode(episode)
            }
        if (index != null) return videos.filter { it.index == index }
        val tagged = videos.filter { marker.containsMatchIn(it.path) }
        return if (episode != null && tagged.isNotEmpty()) tagged else videos
    }

    fun pieceSize(n: Int) = minOf(length.toLong(), size - n.toLong() * length).toInt()

    fun verify(n: Int, bytes: ByteArray) =
        bytes.size == pieceSize(n) &&
            bytes.sha1().contentEquals(hashes.copyOfRange(20 * n, 20 * n + 20))
}

interface PieceProvider : Closeable {
    fun fetch(piece: Int, length: Int): ByteArray

    fun interrupt()
}

/**
 * One reader per session. Evict before allocating the next piece, including the in-flight
 * reservation.
 */
class PieceWindow(
    val info: TorrentInfo,
    private val source: PieceProvider,
    private val budget: Int = 24 * 1024 * 1024,
) : Closeable {
    private val cache = LinkedHashMap<Int, ByteArray>(8, 0.75f, true)
    @Volatile private var closed = false
    var resident = 0
        private set

    init {
        require(budget >= info.length)
    }

    @Synchronized
    fun read(file: MediaFile, position: Long, out: ByteArray, start: Int, count: Int): Int {
        require(position >= 0 && start >= 0 && count >= 0 && start <= out.size - count)
        if (closed) throw IOException("Closed")
        if (count == 0) return 0
        if (position >= file.size) return -1
        val absolute = file.offset + position
        val n = (absolute / info.length).toInt()
        val offset = (absolute % info.length).toInt()
        val part =
            cache[n]
                ?: run {
                    val size = info.pieceSize(n)
                    while (resident + size > budget) {
                        val oldest = cache.entries.iterator()
                        resident -= oldest.next().value.size
                        oldest.remove()
                    }
                    val block = source.fetch(n, size)
                    if (closed || !info.verify(n, block))
                        throw IOException("Piece verification failed")
                    cache[n] = block
                    resident += size
                    block
                }
        val len =
            minOf(
                count,
                part.size - offset,
                minOf(file.size - position, Int.MAX_VALUE.toLong()).toInt(),
            )
        part.copyInto(out, start, offset, offset + len)
        return len
    }

    fun interrupt() = source.interrupt()

    override fun close() {
        closed = true
        source.close()
        synchronized(this) {
            cache.clear()
            resident = 0
        }
    }
}
