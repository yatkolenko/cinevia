package tv.cinevia.core

import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PieceTransferTest {
    private val data = ByteArray(128 * 1024) { (it * 31 + it / 16384).toByte() }
    private val meta =
        encode(
            mapOf(
                "length" to data.size,
                "name" to "test.mp4",
                "piece length" to data.size,
                "pieces" to data.sha1(),
            )
        )
    private val hash = meta.sha1().hex()

    // A real socket, with a choice of slow unchoke or a disconnect midway through a piece.
    private inner class Peer(
        val limit: Int = 8,
        val waitMs: Long = 0,
        val corrupt: Boolean = false,
    ) : Closeable {
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val address
            get() = server.localSocketAddress as InetSocketAddress

        val sent = AtomicInteger()

        init {
            thread(isDaemon = true) {
                try {
                    while (!server.isClosed) {
                        val conn = server.accept()
                        thread(isDaemon = true) {
                            try {
                                conn.use(::serve)
                            } catch (_: IOException) {
                                /* closed */
                            }
                        }
                    }
                } catch (_: SocketException) {
                    /* closed */
                }
            }
        }

        fun serve(socket: Socket) {
            socket.tcpNoDelay = true
            socket.soTimeout = 15000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            fun send(packet: ByteArray) {
                output.writeInt(packet.size)
                output.write(packet)
            }
            output.write(ByteArray(68).also(input::readFully))
            send(
                byteArrayOf(20, 0) +
                    encode(
                        mapOf(
                            "m" to mapOf("ut_metadata" to 3),
                            "metadata_size" to meta.size,
                            "reqq" to 4,
                        )
                    )
            )
            send(byteArrayOf(5, 128.toByte()))
            while (true) {
                val msg = ByteArray(input.readInt()).also(input::readFully)
                if (msg[0].toInt() == 20 && msg[1].toInt() == 3) {
                    send(byteArrayOf(20, 1) + encode(mapOf("msg_type" to 1, "piece" to 0)) + meta)
                    Thread.sleep(waitMs)
                    send(byteArrayOf(1))
                }
                if (msg[0].toInt() == 6) {
                    if (sent.get() >= limit) return
                    val request = ByteBuffer.wrap(msg, 1, 12)
                    check(request.int == 0)
                    val from = request.int
                    val payload = data.copyOfRange(from, from + request.int)
                    if (corrupt) payload[0] = payload[0].inc()
                    send(byteArrayOf(7) + msg.copyOfRange(1, 9) + payload)
                    if (sent.incrementAndGet() >= limit) {
                        // Deliver the last block before EOF. Closing with unread pipelined
                        // requests can instead generate a TCP reset and discard in-flight data.
                        socket.shutdownOutput()
                        while (input.read() != -1) {}
                        return
                    }
                }
            }
        }

        override fun close() = server.close()
    }

    @Test
    fun delayedPermissionStillPlays() = runBlocking {
        Peer(waitMs = 5100).use { slow ->
            Swarm(hash, emptyList()).use { swarm ->
                swarm.local(slow.address)
                assertArrayEquals(data, swarm.fetch(0, data.size))
            }
        }
    }

    @Test
    fun twoInterruptedPeersCanCompleteOnePiece() = runBlocking {
        Peer(4).use { a ->
            Peer(4).use { b ->
                Swarm(hash, emptyList()).use { swarm ->
                    swarm.local(a.address, b.address)
                    assertArrayEquals(data, swarm.fetch(0, data.size))
                    assertEquals(data.size.toLong(), swarm.downloadedBytes)
                    assertEquals(4, a.sent.get())
                    assertEquals(4, b.sent.get())
                }
            }
        }
    }

    @Test
    fun incompleteAndCorruptPiecesHaveDifferentDiagnostics() = runBlocking {
        for (broken in listOf(false, true)) {
            Peer(limit = if (broken) 8 else 4, corrupt = broken).use { peer ->
                Swarm(hash, emptyList()).use { swarm ->
                    swarm.local(peer.address)
                    assertThrows(IOException::class.java) { swarm.fetch(0, data.size) }
                    if (broken) assertEquals(1, swarm.corruptPieces)
                    else {
                        assertEquals(0, swarm.corruptPieces)
                        assertEquals(data.size / 2, swarm.receivedBytes)
                        assertEquals(data.size / 2L, swarm.downloadedBytes)
                        assertEquals(data.size, swarm.expectedBytes)
                    }
                }
            }
        }
    }
}
