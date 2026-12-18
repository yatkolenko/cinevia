package tv.cinevia.core

import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal const val BLOCK = 16384

/**
 * A single shared buffer. A block can be reassigned, but only its first valid reply counts. Nothing
 * is handed to the player before the complete piece passes the torrent hash.
 */
internal class PieceTransfer(val index: Int, val size: Int) {
    private val blocks = (size + BLOCK - 1) / BLOCK
    private var data: ByteArray? = ByteArray(size)
    private val owners = arrayOfNulls<InetSocketAddress>(blocks)
    private val requested = LongArray(blocks)
    private val filled = BooleanArray(blocks)
    private val contributors = mutableSetOf<InetSocketAddress>()
    private val done = CountDownLatch(1)
    private val start = System.nanoTime()
    @Volatile private var lastProgress = start
    @Volatile
    var received = 0
        private set

    val finished
        get() = done.count == 0L

    val expired
        get(): Boolean {
            val now = System.nanoTime()
            val inactivity = if (received == 0) 14_000_000_000L else 9_000_000_000L
            return now - start >= 40_000_000_000L || now - lastProgress >= inactivity
        }

    fun awaitData() = done.await(45, TimeUnit.MILLISECONDS)

    fun length(offset: Int) = minOf(BLOCK, size - offset)

    @Synchronized
    fun reserve(peer: InetSocketAddress, pending: Set<Int>): Int? {
        if (finished) return null
        val now = System.nanoTime()
        var candidate = -1
        for (i in 0 until blocks) {
            if (filled[i] || i * BLOCK in pending) continue
            if (owners[i] == null) {
                candidate = i
                break
            }
            // Allow an idle connection to rescue a stalled tail without waiting for TCP timeout.
            if (candidate < 0 && now - requested[i] >= 1_500_000_000L) candidate = i
        }
        if (candidate < 0) return null
        owners[candidate] = peer
        requested[candidate] = now
        return candidate * BLOCK
    }

    @Synchronized
    fun accept(peer: InetSocketAddress, offset: Int, packet: ByteArray) {
        val buffer = data ?: return
        val n = offset / BLOCK
        if (filled[n]) return
        require(packet.size == 9 + length(offset))
        packet.copyInto(buffer, offset, 9)
        contributors.add(peer)
        filled[n] = true
        lastProgress = System.nanoTime()
        received += length(offset)
        if (received == size) done.countDown()
    }

    @Synchronized
    fun release(peer: InetSocketAddress) {
        for (i in 0 until blocks) if (owners[i] == peer && !filled[i]) owners[i] = null
    }

    @Synchronized fun onlyContributor() = contributors.singleOrNull()

    // Detach the payload even if a losing socket is still finishing a read.
    @Synchronized
    fun finish(): ByteArray? {
        val result = data?.takeIf { received == size }
        data = null
        done.countDown()
        return result
    }
}
