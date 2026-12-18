package tv.cinevia.core

/** Sample a session's cumulative bytes twice a second. Only the player thread updates this ring. */
class DownloadRate(startMs: Long, initialBytes: Long) {
    private val times = LongArray(4) { startMs }
    private val totals = LongArray(4) { initialBytes }
    private var index = 0

    fun bytesPerSecond(nowMs: Long, downloadedBytes: Long): Long {
        val elapsed = nowMs - times[index]
        if (elapsed <= 0) return 0L
        val bytes = downloadedBytes - totals[index]
        times[index] = nowMs
        totals[index] = downloadedBytes
        index = (index + 1) % times.size
        return bytes * 1000 / elapsed
    }
}
