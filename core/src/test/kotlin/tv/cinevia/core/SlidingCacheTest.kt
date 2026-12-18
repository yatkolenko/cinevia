package tv.cinevia.core

import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SlidingCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private var space = 32L shl 30
    private val dir by lazy {
        object : File(folder.root.path) {
            override fun getUsableSpace() = space
        }
    }

    private val data = ByteArray(59) { it.toByte() }
    private val file = MediaFile(1, "../film.mkv", 3, 50)
    private val info =
        TorrentInfo(
            8,
            data.indices.step(8).fold(byteArrayOf()) { a, i ->
                a + data.copyOfRange(i, minOf(i + 8, data.size)).sha1()
            },
            listOf(MediaFile(0, "intro", 0, 3), file, MediaFile(2, "extra", 53, 6)),
        )
    private val requests = mutableListOf<Int>()

    private open inner class Source : PieceProvider {
        override fun fetch(piece: Int, length: Int, cancelled: () -> Boolean): ByteArray {
            requests.add(piece)
            return data.copyOfRange(piece * 8, piece * 8 + length)
        }

        override fun interrupt() {}

        override fun close() {}
    }

    private fun PieceWindow.fill() = prefetch(file, dir, prefetchEpoch)

    private fun PieceWindow.checkByte(position: Long, memoryLimit: Int = 8) {
        val out = ByteArray(1)
        assertEquals(1, read(file, position, out, 0, 1))
        assertEquals(data[(file.offset + position).toInt()], out[0])
        assertTrue(resident <= memoryLimit)
    }

    @Test
    fun rollingLimitReusesDiskWithoutRepeatingRequests() {
        val w = PieceWindow(info, Source(), 8, 24)
        w.use {
            w.checkByte(0)
            repeat(3) { assertEquals(Prefetch.ADDED, w.fill()) }
            assertEquals(Prefetch.FULL, w.fill())
            assertEquals(20L, w.ahead.bytes)
            assertTrue(dir.listFiles()!!.isEmpty())
            for (position in 1L..20L) w.checkByte(position)
            assertEquals(0L, w.ahead.bytes)
            repeat(3) { assertEquals(Prefetch.ADDED, w.fill()) }
            assertEquals(Prefetch.FULL, w.fill())
            assertEquals(24L, w.ahead.bytes)
            w.checkByte(30)
            assertEquals(Prefetch.ADDED, w.fill())
            assertEquals(Prefetch.COMPLETE, w.fill())
            assertEquals(19L, w.ahead.bytes)
            for (position in 31L..49L) w.checkByte(position)
            assertEquals(0L, w.ahead.bytes)
            assertEquals((0..6).toList(), requests)
        }
        assertEquals(0L, w.ahead.bytes)
        assertEquals(0, w.resident)
    }

    @Test
    fun seekDoesNotBridgeHolesOrIncludeAdjacentFiles() {
        PieceWindow(info, Source(), 8, 24).use { w ->
            w.checkByte(47)
            assertEquals(Prefetch.ADDED, w.fill())
            assertEquals(2L, w.ahead.bytes)
            assertEquals(Prefetch.COMPLETE, w.fill())
            w.interrupt()
            assertEquals(0L, w.ahead.bytes)
            assertEquals(Prefetch.STOPPED, w.fill())
            w.checkByte(0)
            assertEquals(0L, w.ahead.bytes)
            repeat(2) { w.fill() }
            assertEquals(12L, w.ahead.bytes)
            w.checkByte(40)
            assertEquals(0L, w.ahead.bytes)
            w.fill()
            assertEquals(4L, w.ahead.bytes)
        }
    }

    @Test
    fun lowSpaceAndCacheErrorsDoNotBreakForegroundReads() {
        space = (1L shl 30) + 15
        PieceWindow(info, Source(), 8, 24).use { w ->
            w.checkByte(1)
            assertEquals(Prefetch.LOW_SPACE, w.fill())
            space += 100
            assertEquals(Prefetch.ADDED, w.fill())
            space = 0
            assertEquals(Prefetch.LOW_SPACE, w.fill())
            w.checkByte(38)
        }
        PieceWindow(info, Source(), 8, 24).use { w ->
            w.checkByte(0)
            val bad =
                object : File(folder.newFile().path) {
                    override fun getUsableSpace() = 4L shl 30
                }
            assertEquals(Prefetch.UNAVAILABLE, w.prefetch(file, bad, w.prefetchEpoch))
            w.checkByte(8)
        }
    }

    @Test
    fun largeMovieStartsAtTheReaderAndStopsAtThePartialLastPiece() {
        val width = 64 * 1024
        val offset = 5L shl 30
        val movie = MediaFile(0, "large.mkv", 0, offset + width + 17)
        val hashes = ByteArray(((offset / width).toInt() + 2) * 20)
        ByteArray(width) { 1 }.sha1().copyInto(hashes, hashes.size - 40)
        ByteArray(17) { 2 }.sha1().copyInto(hashes, hashes.size - 20)
        val source =
            object : Source() {
                override fun fetch(piece: Int, length: Int, cancelled: () -> Boolean): ByteArray {
                    requests.add(piece)
                    return ByteArray(length) { if (length == width) 1 else 2 }
                }
            }
        PieceWindow(TorrentInfo(width, hashes, listOf(movie)), source, width, 8L shl 30).use { w ->
            val out = ByteArray(1)
            assertEquals(1, w.read(movie, offset + 7, out, 0, 1))
            assertEquals(0L, w.ahead.bytes)
            repeat(2) { assertEquals(Prefetch.ADDED, w.prefetch(movie, dir, w.prefetchEpoch)) }
            assertTrue(w.ahead.complete)
            assertEquals(width + 9L, w.ahead.bytes)
            assertEquals(1, w.read(movie, offset + 100, out, 0, 1))
            assertEquals(1, out[0].toInt())
            assertEquals(1, w.read(movie, movie.size - 1, out, 0, 1))
            assertEquals(2, out[0].toInt())
            assertEquals(2, requests.size)
        }
    }

    @Test
    fun freeSpaceLimitsReadAheadEvenWhenTheSettingIsHigher() {
        space = (1L shl 30) + 32
        PieceWindow(info, Source(), 8, 24).use { w ->
            w.checkByte(0)
            repeat(2) { assertEquals(Prefetch.ADDED, w.fill()) }
            assertEquals(Prefetch.FULL, w.fill())
            assertEquals(12L, w.ahead.bytes)
            space = 0
            w.checkByte(10)
            assertEquals(Prefetch.LOW_SPACE, w.fill())
            assertEquals(listOf(0, 1), requests)
        }
    }

    @Test
    fun corruptSpeculativePieceNeverAdvancesBuffer() {
        var corrupt = true
        val source =
            object : Source() {
                override fun fetch(piece: Int, length: Int, cancelled: () -> Boolean) =
                    super.fetch(piece, length, cancelled).also {
                        if (piece == 1 && corrupt) it[0]++
                    }
            }
        PieceWindow(info, source, 8, 24).use { w ->
            w.checkByte(0)
            w.fill()
            assertEquals(Prefetch.RETRY, w.fill())
            assertEquals(4L, w.ahead.bytes)
            corrupt = false
            assertEquals(Prefetch.ADDED, w.fill())
            assertEquals(12L, w.ahead.bytes)
            w.checkByte(6)
        }
    }

    @Test
    fun memoryOnlySkipsReadAhead() {
        PieceWindow(info, Source(), 8).use { w ->
            w.checkByte(0)
            assertEquals(Prefetch.STOPPED, w.fill())
            assertEquals(0L, w.ahead.bytes)
            assertEquals(listOf(0), requests)
        }
    }

    private inner class SlowSource(private val slow: Int) : Source() {
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)

        override fun fetch(piece: Int, length: Int, cancelled: () -> Boolean): ByteArray {
            if (piece == slow) {
                started.countDown()
                if (!proceed.await(3, TimeUnit.SECONDS)) throw IOException("Timed out")
                if (cancelled()) throw InterruptedIOException()
            }
            return super.fetch(piece, length, cancelled)
        }

        override fun interrupt() = proceed.countDown()
    }

    @Test(timeout = 5000)
    fun cachedReadsProceedDuringSlowNetworkAndRewindProtectsTheOldSlot() {
        val source = SlowSource(3)
        PieceWindow(info, source, 16, 24).use { w ->
            w.checkByte(0)
            repeat(3) { assertEquals(Prefetch.ADDED, w.fill()) }
            w.checkByte(6, memoryLimit = 16)
            var result: Prefetch? = null
            val pending = thread { result = w.fill() }
            try {
                assertTrue(source.started.await(1, TimeUnit.SECONDS))
                // The provider stays blocked. Read two different pieces from disk,
                // finally returning to the slot about to be overwritten.
                w.checkByte(14)
                w.checkByte(1)
                assertTrue(pending.isAlive)
                assertEquals(1L, source.proceed.count)
                assertEquals(19L, w.ahead.bytes)
            } finally {
                source.proceed.countDown()
                pending.join(1000)
            }
            assertEquals(Prefetch.FULL, result)
            assertEquals(listOf(0, 1, 2, 3), requests)
        }
    }

    @Test(timeout = 5000)
    fun foregroundMissPreemptsAnUnrelatedTransfer() {
        val source = SlowSource(1)
        PieceWindow(info, source, 16, 24).use { w ->
            w.checkByte(0)
            w.fill()
            var result: Prefetch? = null
            val pending = thread { result = w.fill() }
            assertTrue(source.started.await(1, TimeUnit.SECONDS))
            w.checkByte(30)
            pending.join(1000)
            assertEquals(Prefetch.STOPPED, result)
            assertEquals(listOf(0, 4), requests)
            assertEquals(0L, w.ahead.bytes)
        }
    }

    @Test(timeout = 5000)
    fun catchingUpToPendingPieceUsesOneTransfer() {
        val source = SlowSource(1)
        PieceWindow(info, source, 16, 24).use { w ->
            w.checkByte(0)
            w.fill()
            var result: Prefetch? = null
            val pending = thread { result = w.fill() }
            assertTrue(source.started.await(1, TimeUnit.SECONDS))
            val output = ByteArray(1)
            val player = thread { w.read(file, 6, output, 0, 1) }
            try {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                while (player.state != Thread.State.WAITING && System.nanoTime() < deadline) Thread
                    .sleep(1)
                assertEquals(Thread.State.WAITING, player.state)
            } finally {
                source.proceed.countDown()
                pending.join(1000)
                player.join(1000)
            }
            assertEquals(Prefetch.ADDED, result)
            assertEquals(9, output[0].toInt())
            assertEquals(listOf(0, 1), requests)
        }
    }

    @Test(timeout = 5000)
    fun leavingPlayerInterruptsSlowSpeculationAndRejectsLateJobs() {
        val source = SlowSource(1)
        PieceWindow(info, source, 8, 24).use { w ->
            w.checkByte(0)
            w.fill()
            val old = w.prefetchEpoch
            var result: Prefetch? = null
            val pending = thread { result = w.fill() }
            assertTrue(source.started.await(1, TimeUnit.SECONDS))
            w.stopPrefetch()
            pending.join(1000)
            assertEquals(Prefetch.STOPPED, result)
            assertEquals(Prefetch.STOPPED, w.prefetch(file, dir, old))
            w.checkByte(8)
        }
    }
}
