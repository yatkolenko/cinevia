package tv.cinevia.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

enum class Prefetch {
    ADDED,
    COMPLETE,
    FULL,
    LOW_SPACE,
    UNAVAILABLE,
    RETRY,
    STOPPED,
}

/**
 * A single contiguous run of verified pieces. Once the reader consumes a whole piece, its slot can
 * hold the next one. Only PieceWindow touches this object, under its reader lock on an IO thread.
 */
internal class SlidingCache(
    private val dir: File,
    private val width: Int,
    private val limit: Long,
) : Closeable {
    private val reserve = 1L shl 30
    private var data: RandomAccessFile? = null
    private var slots = 0
    private var base = 0
    private var first = 0
    var end = 0
        private set

    private fun open(): RandomAccessFile {
        val temp = File.createTempFile("stream-", ".tmp", dir)
        try {
            val handle = RandomAccessFile(temp, "rw")
            // Unlink before writing any video. Closing the last fd releases the space,
            // including when Android kills the process.
            if (temp.delete()) return handle
            handle.close()
            throw IOException("Cannot unlink temporary cache")
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun slot(n: Int) = ((n - base) % slots).toLong() * width

    fun availableTo(n: Int): Long = if (n in first until end) end.toLong() * width else 0L

    fun read(n: Int, size: Int): ByteArray? {
        if (n !in first until end) return null
        val file = checkNotNull(data)
        file.seek(slot(n))
        return ByteArray(size).also { file.readFully(it) }
    }

    /** null means the next piece can be appended at end. */
    fun prepare(needed: Int, last: Int): Prefetch? {
        val free = dir.usableSpace
        if (data == null) {
            val cap = minOf(limit, (free - reserve).coerceAtLeast(0) / 2)
            slots = minOf(cap / width, Int.MAX_VALUE.toLong()).toInt()
            if (slots == 0) return Prefetch.LOW_SPACE
            data = open()
        }
        if (needed !in first..end) {
            data!!.setLength(0)
            base = needed
            first = needed
            end = needed
        }
        if (end > last) return Prefetch.COMPLETE
        if (end - needed >= slots) return Prefetch.FULL
        if (free < reserve + width) return Prefetch.LOW_SPACE
        return null
    }

    fun append(needed: Int, bytes: ByteArray): Prefetch {
        // The player may have moved back during the network request. Never replace
        // a slot that is now in front of it, or attach a piece across a gap.
        if (needed !in first..end) return Prefetch.STOPPED
        if (end - needed >= slots) return Prefetch.FULL
        if (dir.usableSpace < reserve + bytes.size) return Prefetch.LOW_SPACE
        val file = checkNotNull(data)
        file.seek(slot(end))
        file.write(bytes)
        end++
        first = maxOf(first, end - slots)
        return Prefetch.ADDED
    }

    override fun close() {
        data?.close()
        data = null
    }
}
