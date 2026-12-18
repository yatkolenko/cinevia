package tv.cinevia.core

import org.junit.Assert.*
import org.junit.Test

class DownloadRateTest {
    @Test
    fun usesElapsedTimeAndExcludesBytesFetchedBeforePlayback() {
        val rate = DownloadRate(10_000, 2_500_000)
        assertEquals(0L, rate.bytesPerSecond(10_000, 2_500_000))
        assertEquals(1_000_000L, rate.bytesPerSecond(10_500, 3_000_000))
        assertEquals(1_000_000L, rate.bytesPerSecond(11_140, 3_640_000))
        assertEquals(500_000L, rate.bytesPerSecond(12_280, 3_640_000))
    }

    @Test
    fun averagesBurstsAndDropsToZeroWhenTheBufferIsFull() {
        val rate = DownloadRate(0, 0)
        assertEquals(0L, rate.bytesPerSecond(500, 0))
        assertEquals(2_000_000L, rate.bytesPerSecond(1000, 2_000_000))
        rate.bytesPerSecond(1500, 2_000_000)
        assertEquals(1_000_000L, rate.bytesPerSecond(2000, 2_000_000))
        assertEquals(1_000_000L, rate.bytesPerSecond(2500, 2_000_000))
        assertEquals(0L, rate.bytesPerSecond(3000, 2_000_000))
    }
}
