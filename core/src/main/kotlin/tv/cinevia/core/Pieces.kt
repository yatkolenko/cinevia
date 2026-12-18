package tv.cinevia.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal fun ByteArray.sha1(): ByteArray = MessageDigest.getInstance("SHA-1").digest(this)

internal fun ByteArray.hex(): String {
    val digits = "0123456789abcdef"
    return buildString(size * 2) {
        for (byte in this@hex) {
            val value = byte.toInt() and 255
            append(digits[value ushr 4])
            append(digits[value and 15])
        }
    }
}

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
    /** Network payload across all pieces, including requests made by the prefetcher. */
    val downloadedBytes: Long
        get() = 0L

    fun fetch(piece: Int, length: Int, cancelled: () -> Boolean = { false }): ByteArray

    fun interrupt()
}

/** Contiguous verified bytes after the player's cursor, excluding neighboring files. */
data class ReadAhead(val bytes: Long, val remaining: Long) {
    val complete
        get() = bytes > 0 && bytes == remaining
}

/**
 * One reader per session. Evict before allocating the next piece, including the in-flight
 * reservation.
 */
class PieceWindow(
    val info: TorrentInfo,
    private val source: PieceProvider,
    private val budget: Int = 24 * 1024 * 1024,
    val diskLimit: Long = 0,
) : Closeable {
    private val cache = LinkedHashMap<Int, ByteArray>(8, 0.75f, true)
    @Volatile private var closed = false
    var resident = 0
        private set

    val downloadedBytes
        get() = source.downloadedBytes

    init {
        require(budget >= info.length)
    }

    // Cancellation must never wait for the reader lock, which may be held by a slow peer.
    private val control = Any()
    private var fetching = false
    private var speculative = false
    @Volatile
    var prefetchEpoch = 0
        private set

    // Only one transfer uses the provider. While it runs, foreground reads can
    // still take verified pieces from memory or disk within the same RAM budget.
    private val reader = ReentrantLock(true)
    private val available = reader.newCondition()
    private var pending: Int? = null
    @Volatile private var seekEpoch = 0
    private var disk: SlidingCache? = null
    private var cursor = -1L
    private var reading: MediaFile? = null

    private val emptyAhead = ReadAhead(0L, 0L)
    @Volatile
    var ahead = emptyAhead
        private set

    // If two large pieces cannot coexist, leave the memory to the active reader.
    val canPrefetchWhileLoading
        get() = info.length <= budget / 2 && ahead.bytes > 0

    private fun updateAhead() {
        val file = reading ?: return
        val end = disk?.availableTo((cursor / info.length).toInt()) ?: 0L
        val remaining = file.offset + file.size - cursor
        ahead =
            if (end > cursor && remaining > 0) ReadAhead(minOf(end - cursor, remaining), remaining)
            else emptyAhead
    }

    private fun discardDisk() {
        ahead = emptyAhead
        try {
            disk?.close()
        } catch (_: IOException) {
            // The cache file is already unlinked.
        }
        disk = null
    }

    private fun reserve(size: Int) {
        while (resident + size > budget) {
            val oldest = cache.entries.iterator()
            resident -= oldest.next().value.size
            oldest.remove()
        }
    }

    private fun load(n: Int, seek: Int): ByteArray {
        val size = info.pieceSize(n)
        while (true) {
            if (closed || seek != seekEpoch) throw InterruptedIOException()
            cache[n]?.let {
                return it
            }
            val inFlight = pending
            val required = size + (inFlight?.let(info::pieceSize) ?: 0)
            if (required <= budget) {
                reserve(required)
                val stored =
                    try {
                        disk?.read(n, size)?.also {
                            if (!info.verify(n, it)) throw IOException("Damaged video cache")
                        }
                    } catch (_: IOException) {
                        discardDisk()
                        null
                    }
                if (stored != null || inFlight == null) {
                    val block = stored ?: download(n, size, null, seek)
                    cache[n] = block
                    resident += size
                    return block
                }
            }
            // Join a transfer we now need. A different miss or an oversized
            // reservation gives the foreground reader priority over speculation.
            if (inFlight != n) stopPrefetch()
            available.awaitUninterruptibly()
        }
    }

    private fun fetchAhead(n: Int, epoch: Int): ByteArray {
        cache[n]?.let {
            return it
        }
        val size = info.pieceSize(n)
        reserve(size)
        pending = n
        reader.unlock()
        try {
            return download(n, size, epoch)
        } finally {
            reader.lock()
            pending = null
            available.signalAll()
        }
    }

    private fun download(n: Int, size: Int, epoch: Int?, seek: Int = seekEpoch): ByteArray {
        fun cancelled() = closed || seek != seekEpoch || (epoch != null && epoch != prefetchEpoch)
        synchronized(control) {
            if (cancelled()) throw InterruptedIOException()
            fetching = true
            speculative = epoch != null
        }
        val block =
            try {
                source.fetch(n, size, ::cancelled)
            } finally {
                synchronized(control) { fetching = false }
            }
        if (cancelled()) throw InterruptedIOException()
        if (!info.verify(n, block)) throw IOException("Piece verification failed")
        return block
    }

    fun read(file: MediaFile, position: Long, out: ByteArray, start: Int, count: Int): Int =
        reader.withLock {
            require(position >= 0 && start >= 0 && count >= 0 && start <= out.size - count)
            if (closed) throw IOException("Closed")
            if (count == 0) return 0
            if (position >= file.size) return -1
            val absolute = file.offset + position
            val n = (absolute / info.length).toInt()
            val offset = (absolute % info.length).toInt()
            val seek = seekEpoch
            val part = load(n, seek)
            val len =
                minOf(
                    count,
                    part.size - offset,
                    minOf(file.size - position, Int.MAX_VALUE.toLong()).toInt(),
                )
            part.copyInto(out, start, offset, offset + len)
            synchronized(control) {
                if (closed || seek != seekEpoch) throw InterruptedIOException()
                reading = file
                cursor = absolute + len
                updateAhead()
            }
            return len
        }

    /** Fetch one piece at a time so cancellation and the reader cursor take effect promptly. */
    fun prefetch(file: MediaFile, dir: File, epoch: Int): Prefetch =
        reader.withLock {
            if (
                closed ||
                    epoch != prefetchEpoch ||
                    reading != file ||
                    diskLimit <= 0 ||
                    pending != null
            )
                return Prefetch.STOPPED
            val end = file.offset + file.size
            if (cursor >= end) return Prefetch.COMPLETE
            val store = disk ?: SlidingCache(dir, info.length, diskLimit).also { disk = it }
            try {
                val needed = (cursor / info.length).toInt()
                val last = ((end - 1) / info.length).toInt()
                store.prepare(needed, last)?.let {
                    return it
                }
                val part =
                    try {
                        fetchAhead(store.end, epoch)
                    } catch (_: IOException) {
                        return if (closed || epoch != prefetchEpoch) Prefetch.STOPPED
                        else Prefetch.RETRY
                    }
                if (closed || epoch != prefetchEpoch || store !== disk || reading != file)
                    return Prefetch.STOPPED
                val result = store.append((cursor / info.length).toInt(), part)
                synchronized(control) { updateAhead() }
                return result
            } catch (_: IOException) {
                discardDisk()
                return Prefetch.UNAVAILABLE
            }
        }

    fun stopPrefetch() =
        synchronized(control) {
            prefetchEpoch++
            if (fetching && speculative) source.interrupt()
        }

    fun interrupt() =
        synchronized(control) {
            prefetchEpoch++
            seekEpoch++
            ahead = emptyAhead
            reading = null
            if (fetching) source.interrupt()
        }

    override fun close() {
        closed = true
        source.close()
        reader.withLock {
            available.signalAll()
            discardDisk()
            cache.clear()
            resident = 0
        }
    }
}
