package tv.cinevia.core

import java.io.*
import java.net.*
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class SwarmTest {
    /** Optional interoperability check. Only accepts an explicit loopback port. */
    @Test
    fun independentLoopbackSeed() = runBlocking {
        val localPort = System.getenv("CINEVIA_LOCAL_PORT")
        org.junit.Assume.assumeTrue(!localPort.isNullOrBlank())
        val port = requireNotNull(localPort).toInt()
        val hash = requireNotNull(System.getenv("CINEVIA_LOCAL_HASH"))
        val data = File("../app/src/androidTest/assets/fixtures/orbit0.mp4").readBytes()
        Swarm(hash, emptyList()).use { swarm ->
            val meta =
                kotlinx.coroutines.withTimeout(10000) {
                    swarm.local(InetSocketAddress("127.0.0.1", port))
                }
            PieceWindow(meta, swarm, 2 * meta.length).use { w ->
                val file = meta.files.single()
                assertEquals(data.size.toLong(), file.size)
                for (pos in listOf(0, data.size - 128, 0, data.size / 2)) {
                    val buffer = ByteArray(128)
                    val read = w.read(file, pos.toLong(), buffer, 0, buffer.size)
                    assertArrayEquals(data.copyOfRange(pos, pos + read), buffer.copyOf(read))
                }
            }
        }
    }

    @Test
    fun stalledHandshakeIsCancellable() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 4000
            val stopped = java.util.concurrent.CountDownLatch(1)
            val seed =
                thread(isDaemon = true) {
                    server.accept().use { socket ->
                        socket.soTimeout = 4000
                        val input = socket.getInputStream()
                        while (input.read() != -1) {}
                        stopped.countDown()
                    }
                }
            Swarm("0".repeat(40), emptyList()).use { conn ->
                val info =
                    withTimeoutOrNull(900) {
                        conn.local(server.localSocketAddress as InetSocketAddress)
                    }
                assertNull(info)
            }
            assertTrue(stopped.await(2, java.util.concurrent.TimeUnit.SECONDS))
            seed.join(1000)
        }
    }

    @Test
    fun loopbackPeerServesRandomReadsBeyondCache() = runBlocking {
        val width = 32768
        val data = ByteArray(width * 9 + 55) { (it * 31 + it / width).toByte() }
        val pieces =
            data.asList().chunked(width).map { it.toByteArray().sha1() }.reduce(ByteArray::plus)
        val info =
            encode(
                mapOf(
                    "length" to data.size,
                    "piece length" to width,
                    "pieces" to pieces,
                    "name" to "test.mp4",
                )
            )
        val seen = mutableListOf<Int>()
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val seed =
            thread(isDaemon = true) {
                server.use {
                    it.accept().use { socket ->
                        val input = DataInputStream(socket.getInputStream())
                        val output = DataOutputStream(socket.getOutputStream())
                        fun send(b: ByteArray) {
                            output.writeInt(b.size)
                            output.write(b)
                        }
                        output.write(ByteArray(68).also(input::readFully))
                        send(
                            byteArrayOf(20, 0) +
                                encode(
                                    mapOf(
                                        "metadata_size" to info.size,
                                        "m" to mapOf("ut_metadata" to 4),
                                    )
                                )
                        )
                        send(byteArrayOf(1))
                        while (true) {
                            val len =
                                try {
                                    input.readInt()
                                } catch (_: EOFException) {
                                    break
                                }
                            val packet = ByteArray(len).also(input::readFully)
                            if (packet[0].toInt() == 20 && packet[1].toInt() == 4)
                                send(
                                    byteArrayOf(20, 1) +
                                        encode(mapOf("msg_type" to 1, "piece" to 0)) +
                                        info
                                )
                            if (packet[0].toInt() == 6) {
                                val request = ByteBuffer.wrap(packet, 1, 12)
                                val index = request.int
                                val offset = request.int
                                val start = index * width + offset
                                seen.add(index)
                                send(
                                    byteArrayOf(7) +
                                        packet.copyOfRange(1, 9) +
                                        data.copyOfRange(start, start + request.int)
                                )
                            }
                        }
                    }
                }
            }
        val swarm = Swarm(info.sha1().hex(), emptyList())
        val metadata = swarm.local(server.localSocketAddress as InetSocketAddress)
        PieceWindow(metadata, swarm, 2 * width).use { cache ->
            assertEquals(0L, cache.downloadedBytes)
            for (pos in listOf(0, 8 * width + 33, 9 * width, 20, 20)) {
                val output = ByteArray(30)
                assertEquals(30, cache.read(metadata.files.single(), pos.toLong(), output, 0, 30))
                assertArrayEquals(data.copyOfRange(pos, pos + 30), output)
                assertTrue(cache.resident <= 2 * width)
            }
            // Three full pieces and a short tail. The second read at offset 20 is a RAM hit.
            assertEquals(3L * width + 55, cache.downloadedBytes)
        }
        seed.join(1500)
        assertFalse(seed.isAlive)
        assertEquals(listOf(0, 0, 8, 8, 9, 0, 0), seen)
    }

    @Test
    fun logicalFileExceedsAvailableStorage() {
        val length = 1024 * 1024
        val size = File(".").usableSpace + length
        val file = MediaFile(0, "large.mp4", 0, size)
        val hashes = ByteArray((((size - 1) / length + 1) * 20).toInt())
        val last = ((size - 1) % length + 1).toInt()
        ByteArray(last) { 7 }.sha1().copyInto(hashes, hashes.size - 20)
        val provider =
            object : PieceProvider {
                override fun fetch(piece: Int, length: Int, cancelled: () -> Boolean) =
                    ByteArray(length) { 7 }

                override fun interrupt() = Unit

                override fun close() = Unit
            }
        PieceWindow(TorrentInfo(length, hashes, listOf(file)), provider, length).use {
            assertEquals(1, it.read(file, size - 1, ByteArray(1), 0, 1))
            assertEquals(last, it.resident)
            assertThrows(IOException::class.java) { it.read(file, 0, ByteArray(1), 0, 1) }
        }
    }

    @Test
    fun ambiguousPackagesAreNotGuessed() {
        fun packageInfo(segment: String): TorrentInfo {
            val files =
                listOf("show.s02e02.mkv", "trailer.mp4", "show.s02e01.mp4", "ru.srt", "other.mp4")
            val b =
                encode(
                    mapOf(
                        "piece length" to 8,
                        "pieces" to ByteArray(20),
                        "files" to files.map { mapOf("length" to 1, "path" to listOf(segment, it)) },
                    )
                )
            return parseTorrent(b, b.sha1())
        }
        val pack = packageInfo("season")
        assertEquals(0, pack.choices(0, null).single().index)
        assertEquals(3, pack.choices(null, null).size)
        assertEquals(2, pack.choices(null, Episode(2, 1)).single().index)
        assertTrue(pack.choices(0, Episode(2, 1)).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { packageInfo("..") }
    }
}
