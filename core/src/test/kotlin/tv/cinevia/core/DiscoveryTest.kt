package tv.cinevia.core

import java.io.*
import java.math.BigInteger
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DiscoveryTest {
    private val loop = InetAddress.getByName("127.0.0.1")

    @Test
    fun queuedAddressesSurviveEmptyReplies() = runBlocking {
        val ports = mutableSetOf<Int>()
        val seeds = listOf(InetSocketAddress(loop, 5000))
        lookupDht(seeds, { false }) { addr ->
            check(ports.add(addr.port))
            if (addr.port == 5000)
                (1..9).map {
                    Contact(BigInteger.valueOf(it.toLong()), InetSocketAddress(loop, 5000 + it))
                }
            else if (addr.port == 5009)
                listOf(Contact(BigInteger.TEN, InetSocketAddress(loop, 5010)))
            else emptyList()
        }
        assertEquals((5000..5010).toSet(), ports)
    }

    @Test
    fun trackerFormatsKeepPortsAndRejectLocalAddresses() {
        val expected = listOf(InetSocketAddress("198.51.100.8", 54000))
        val encoded =
            listOf(
                    "127.0.0.1",
                    "10.0.0.2",
                    "198.51.100.8",
                    "169.254.0.1",
                    "100.65.0.1",
                    "198.51.100.8.extra",
                    "::1",
                )
                .map { mapOf("ip" to it, "port" to 54000) }
        assertEquals(expected, trackerPeers(encode(mapOf("peers" to encoded))))
        val raw = expected.single().address.address + byteArrayOf(0xd2.toByte(), 0xf0.toByte())
        assertEquals(expected, trackerPeers(encode(mapOf("peers" to raw))))
        assertEquals(expected, compact(ByteArray(20) + raw, 26))
    }

    @Test
    fun udpTrackerRequiresSameSourcePort() {
        DatagramSocket(0, loop).use { server ->
            server.soTimeout = 2500
            val remote =
                thread(isDaemon = true) {
                    val packet = DatagramPacket(ByteArray(128), 128)
                    server.receive(packet)
                    val first = packet.socketAddress
                    val id = ByteBuffer.wrap(packet.data).getInt(12)
                    val reply = ByteBuffer.allocate(16).putInt(0).putInt(id).putLong(45).array()
                    server.send(DatagramPacket(reply, reply.size, first))
                    packet.length = 128
                    server.receive(packet)
                    val announce = ByteBuffer.wrap(packet.data)
                    if (packet.socketAddress != first || announce.long != 45L || announce.int != 1)
                        return@thread
                    val response =
                        ByteBuffer.allocate(26)
                            .putInt(1)
                            .putInt(announce.int)
                            .put(ByteArray(12))
                            .put(byteArrayOf(1, 2, 3, 4))
                            .putShort(5001)
                            .array()
                    server.send(DatagramPacket(response, response.size, first))
                }
            DatagramSocket(0, loop).use {
                it.connect(server.localSocketAddress)
                it.soTimeout = 2600
                val peers = it.announce(ByteArray(20), ByteArray(20), SecureRandom())
                assertEquals(5001, peers.single().port)
            }
            remote.join(3000)
        }
    }

    @Test
    fun metadataOnlyPeerCannotHoldUpAnAvailableReader() = runBlocking {
        val bytes = ByteArray(8192) { it.toByte() }
        val metadata =
            encode(
                mapOf(
                    "name" to "fixture.mp4",
                    "pieces" to bytes.sha1(),
                    "length" to bytes.size,
                    "piece length" to 16384,
                )
            )
        fun serve(server: ServerSocket, metadataOnly: Boolean) =
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket =
                        try {
                            server.accept()
                        } catch (_: IOException) {
                            break
                        }
                    thread(isDaemon = true) {
                        try {
                            socket.use {
                                val input = DataInputStream(it.getInputStream())
                                val out = DataOutputStream(it.getOutputStream())
                                fun send(raw: ByteArray) {
                                    out.writeInt(raw.size)
                                    out.write(raw)
                                }
                                val header = ByteArray(68).also(input::readFully)
                                if (!metadataOnly) header[25] = 0
                                out.write(header)
                                if (metadataOnly) {
                                    send(
                                        byteArrayOf(20, 0) +
                                            encode(
                                                mapOf(
                                                    "m" to mapOf("ut_metadata" to 9),
                                                    "metadata_size" to metadata.size,
                                                )
                                            )
                                    )
                                } else {
                                    send(byteArrayOf(5, 128.toByte()))
                                    send(byteArrayOf(1))
                                }
                                while (true) {
                                    val msg = ByteArray(input.readInt()).also(input::readFully)
                                    when (msg.first().toInt()) {
                                        20 ->
                                            if (metadataOnly && msg[1].toInt() == 9)
                                                send(
                                                    byteArrayOf(20, 1) +
                                                        encode(
                                                            mapOf("msg_type" to 1, "piece" to 0)
                                                        ) +
                                                        metadata
                                                )
                                        6 ->
                                            if (!metadataOnly)
                                                send(byteArrayOf(7) + msg.copyOfRange(1, 9) + bytes)
                                    }
                                }
                            }
                        } catch (_: IOException) {
                            /* closed by reader */
                        }
                    }
                }
            }
        ServerSocket(0, 4, loop).use { a ->
            ServerSocket(0, 4, loop).use { b ->
                serve(a, true)
                serve(b, false)
                Swarm(metadata.sha1().hex(), emptyList()).use { swarm ->
                    val info =
                        swarm.local(
                            a.localSocketAddress as InetSocketAddress,
                            b.localSocketAddress as InetSocketAddress,
                        )
                    val start = System.nanoTime()
                    assertArrayEquals(bytes, swarm.fetch(0, info.pieceSize(0)))
                    assertTrue(
                        "Should not wait for the other socket timeout",
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3500,
                    )
                }
            }
        }
    }
}
