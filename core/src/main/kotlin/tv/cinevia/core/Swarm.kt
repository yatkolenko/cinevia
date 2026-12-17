package tv.cinevia.core

import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request

private const val BLOCK = 16384
private val random = SecureRandom()

private fun compact(raw: ByteArray, step: Int = 6): List<InetSocketAddress> {
    require(raw.size % step == 0)
    return (0 until raw.size step step).take(100).mapNotNull { i ->
        val p = i + step - 6
        val ip = InetAddress.getByAddress(raw.copyOfRange(p, p + 4))
        val port = ByteBuffer.wrap(raw, p + 4, 2).short.toInt() and 65535
        if (
            port < 1024 ||
                ip.isAnyLocalAddress ||
                ip.isLinkLocalAddress ||
                ip.isSiteLocalAddress ||
                ip.isLoopbackAddress ||
                ip.isMulticastAddress
        )
            null
        else InetSocketAddress(ip, port)
    }
}

/** Outbound BitTorrent v1 reader. No incoming listener, file creation or background seeding. */
class Swarm(hash: String, private val sources: List<String>) : PieceProvider {
    private val id = ByteArray(20).also(random::nextBytes)
    private val target = hash.unhex().also { require(it.size == 20) }
    private val peers = ConcurrentHashMap.newKeySet<InetSocketAddress>()
    private val active = ConcurrentHashMap.newKeySet<Closeable>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val generation = AtomicInteger()
    @Volatile private var closed = false
    @Volatile private var current: Wire? = null
    private var info: TorrentInfo? = null
    private val client =
        OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).followRedirects(false).build()

    private fun <T : Closeable> watch(c: T): T {
        active.add(c)
        if (closed) {
            c.close()
            throw IOException("Stopped")
        }
        return c
    }

    private fun exchange(remote: InetSocketAddress, request: ByteArray): ByteArray {
        val s = watch(DatagramSocket())
        try {
            s.soTimeout = 1700
            s.connect(remote)
            s.send(DatagramPacket(request, request.size))
            val p = DatagramPacket(ByteArray(16384), 16384)
            s.receive(p)
            return p.data.copyOf(p.length)
        } finally {
            s.close()
            active.remove(s)
        }
    }

    private fun tracker(raw: String) {
        val uri = URI(raw)
        val ip = InetAddress.getByName(uri.host ?: return)
        if (
            ip.isSiteLocalAddress ||
                ip.isLoopbackAddress ||
                ip.isLinkLocalAddress ||
                ip.isAnyLocalAddress
        )
            return
        when (uri.scheme) {
            "udp" -> {
                val remote = InetSocketAddress(ip, uri.port)
                val tx = random.nextInt()
                val a =
                    ByteBuffer.wrap(
                        exchange(
                            remote,
                            ByteBuffer.allocate(16)
                                .putLong(0x41727101980L)
                                .putInt(0)
                                .putInt(tx)
                                .array(),
                        )
                    )
                require(a.int == 0 && a.int == tx)
                val b =
                    ByteBuffer.wrap(
                        exchange(
                            remote,
                            ByteBuffer.allocate(98)
                                .putLong(a.long)
                                .putInt(1)
                                .putInt(tx + 1)
                                .put(target)
                                .put(id)
                                .putLong(0)
                                .putLong(1)
                                .putLong(0)
                                .putInt(2)
                                .putInt(0)
                                .putInt(random.nextInt())
                                .putInt(50)
                                .putShort(6881)
                                .array(),
                        )
                    )
                require(b.int == 1 && b.int == tx + 1)
                peers.addAll(compact(b.array().copyOfRange(20, b.limit())))
            }
            "https" -> {
                fun escape(a: ByteArray) = a.joinToString("") { "%%%02X".format(it) }
                val url =
                    raw +
                        (if (uri.query == null) "?" else "&") +
                        "info_hash=" +
                        escape(target) +
                        "&peer_id=" +
                        escape(id) +
                        "&port=6881&uploaded=0&downloaded=0&left=1&compact=1&numwant=50"
                client.newCall(Request.Builder().url(url).build()).execute().use {
                    val data = it.peekBody(128 * 1024L).bytes()
                    peers.addAll(compact(Bencode(data).dict()["peers"] as ByteArray))
                }
            }
        }
    }

    private suspend fun dht() = coroutineScope {
        val seen = mutableSetOf<InetSocketAddress>()
        var queue =
            listOf("router.bittorrent.com", "router.utorrent.com", "dht.transmissionbt.com").map {
                InetSocketAddress(it, 6881)
            }
        repeat(12) {
            if (peers.size >= 16 || queue.isEmpty()) return@coroutineScope
            val answers =
                queue
                    .filter { seen.add(it) }
                    .take(6)
                    .map { remote ->
                        async {
                            runCatching {
                                    val t = ByteArray(4).also(random::nextBytes)
                                    val packet =
                                        encode(
                                            mapOf(
                                                "t" to t,
                                                "y" to "q",
                                                "q" to "get_peers",
                                                "a" to mapOf("id" to id, "info_hash" to target),
                                            )
                                        )
                                    val response = Bencode(exchange(remote, packet)).dict()
                                    require((response["t"] as ByteArray).contentEquals(t))
                                    val r = response["r"] as Map<*, *>
                                    (r["values"] as? List<*>)
                                        ?.filterIsInstance<ByteArray>()
                                        ?.filter { it.size == 6 }
                                        ?.forEach { peers.addAll(compact(it)) }
                                    val nodes = r["nodes"] as? ByteArray ?: byteArrayOf()
                                    (0..nodes.size - 26 step 26).mapNotNull { start ->
                                        val addr =
                                            compact(nodes.copyOfRange(start, start + 26), 26)
                                                .firstOrNull() ?: return@mapNotNull null
                                        val distance =
                                            ByteArray(20) {
                                                (nodes[start + it].toInt() xor target[it].toInt())
                                                    .toByte()
                                            }
                                        java.math.BigInteger(1, distance) to addr
                                    }
                                }
                                .getOrDefault(emptyList())
                        }
                    }
                    .awaitAll()
            queue =
                answers
                    .flatten()
                    .sortedBy { it.first }
                    .map { it.second }
                    .distinct()
                    .filterNot { it in seen }
        }
    }

    suspend fun open(): TorrentInfo {
        val trackers =
            sources
                .map { it.removePrefix("tracker:") }
                .filter { it.startsWith("udp://") || it.startsWith("https://") }
                .distinct()
                .take(10)
        trackers.forEach { url -> scope.launch { runCatching { tracker(url) } } }
        scope.launch { runCatching { dht() } }
        return resolve()
    }

    suspend fun local(seed: InetSocketAddress): TorrentInfo {
        require(seed.address.isLoopbackAddress)
        peers.add(seed)
        return resolve()
    }

    private suspend fun resolve(): TorrentInfo =
        withContext(Dispatchers.IO) {
            val tried = mutableSetOf<InetSocketAddress>()
            val start = System.nanoTime()
            while (!closed && System.nanoTime() - start < 28_000_000_000L) {
                ensureActive()
                val batch = peers.filterNot { it in tried }.take(4)
                if (batch.isEmpty()) {
                    delay(150)
                    continue
                }
                tried.addAll(batch)
                val success = CompletableDeferred<Pair<Wire, TorrentInfo>>()
                val jobs =
                    batch.map { address ->
                        scope.launch {
                            var p: Wire? = null
                            try {
                                p = connect(address)
                                val metadata = parseTorrent(p.metadata(), target)
                                if (success.complete(p to metadata)) p = null
                            } catch (_: Exception) {
                                peers.remove(address)
                            } finally {
                                p?.close()
                            }
                        }
                    }
                while (!success.isCompleted && jobs.any { it.isActive } && !closed) delay(50)
                if (success.isCompleted) {
                    val (peer, metadata) = success.await()
                    current = peer
                    info = metadata
                    return@withContext metadata
                }
            }
            throw IOException("No peers with metadata")
        }

    private fun connect(address: InetSocketAddress): Wire {
        val socket = watch(Socket())
        try {
            socket.connect(address, 2700)
            socket.soTimeout = 4500
            return Wire(socket)
        } catch (e: Exception) {
            socket.close()
            active.remove(socket)
            throw e
        }
    }

    private inner class Wire(val socket: Socket) : Closeable {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        var choked = true

        init {
            val header = byteArrayOf(19) + "BitTorrent protocol".encodeToByteArray()
            out.write(header + byteArrayOf(0, 0, 0, 0, 0, 16, 0, 0) + target + id)
            out.flush()
            val reply = ByteArray(68).also(input::readFully)
            require(
                reply.copyOfRange(0, 20).contentEquals(header) &&
                    reply.copyOfRange(28, 48).contentEquals(target)
            )
            send(byteArrayOf(20, 0) + encode(mapOf("m" to mapOf("ut_metadata" to 1))))
            send(byteArrayOf(2))
        }

        fun send(data: ByteArray) {
            out.writeInt(data.size)
            out.write(data)
            out.flush()
        }

        fun receive(): ByteArray {
            val n = input.readInt()
            require(n in 0..262144)
            val data = ByteArray(n).also(input::readFully)
            when (data.firstOrNull()?.toInt()) {
                0 -> choked = true
                1 -> choked = false
            }
            return data
        }

        fun metadata(): ByteArray {
            val deadline = System.nanoTime() + 9_000_000_000L
            var body = ByteArray(0)
            val received = mutableSetOf<Int>()
            while (System.nanoTime() < deadline) {
                val data = receive()
                if (data.size < 3 || data[0].toInt() != 20 || data[1].toInt() !in 0..1) continue
                val b = Bencode(data.copyOfRange(2, data.size))
                val fields = b.dict()
                if (data[1].toInt() == 0 && body.isEmpty()) {
                    val ext = ((fields["m"] as Map<*, *>)["ut_metadata"] as Long)
                    require(ext in 1..255)
                    val size = fields["metadata_size"] as Long
                    require(size in 1..4 * 1024 * 1024)
                    body = ByteArray(size.toInt())
                    for (n in 0..body.lastIndex / BLOCK) {
                        send(
                            byteArrayOf(20, ext.toByte()) +
                                encode(mapOf("msg_type" to 0, "piece" to n))
                        )
                    }
                } else if (data[1].toInt() == 1 && fields["msg_type"] == 1L) {
                    val n = Math.toIntExact(fields["piece"] as Long)
                    require(body.isNotEmpty() && n in 0..body.lastIndex / BLOCK)
                    require(b.data.size - b.position == minOf(BLOCK, body.size - n * BLOCK))
                    b.data.copyInto(body, n * BLOCK, b.position)
                    received.add(n)
                    if (received.size == 1 + body.lastIndex / BLOCK) return body
                }
            }
            throw IOException("Metadata timeout")
        }

        fun piece(index: Int, size: Int): ByteArray {
            val result = ByteArray(size)
            val pending = mutableSetOf<Int>()
            var next = 0
            val deadline = System.nanoTime() + 20_000_000_000L
            while (System.nanoTime() < deadline) {
                while (!choked && next < size && pending.size < 12) {
                    val count = minOf(BLOCK, size - next)
                    send(
                        ByteBuffer.allocate(13)
                            .put(6)
                            .putInt(index)
                            .putInt(next)
                            .putInt(count)
                            .array()
                    )
                    pending.add(next)
                    next += count
                }
                val data = receive()
                if (data.isEmpty()) continue
                if (data[0].toInt() == 0 && pending.isNotEmpty()) throw IOException("Choked")
                if (data[0].toInt() != 7) continue
                val header = ByteBuffer.wrap(data, 1, 8)
                require(header.int == index)
                val offset = header.int
                require(pending.remove(offset) && data.size == 9 + minOf(BLOCK, size - offset))
                data.copyInto(result, offset, 9)
                if (next == size && pending.isEmpty()) return result
            }
            throw IOException("Piece timeout")
        }

        override fun close() {
            socket.close()
            active.remove(socket)
        }
    }

    override fun fetch(piece: Int, length: Int): ByteArray {
        val token = generation.get()
        for (address in peers.shuffled().take(6)) {
            if (closed || token != generation.get()) throw InterruptedIOException()
            try {
                val p = current ?: connect(address).also { current = it }
                val bytes = p.piece(piece, length)
                if (info?.verify(piece, bytes) == true && token == generation.get()) return bytes
            } catch (_: Exception) {
                /* Drop the socket and try another peer. */
            }
            current?.close()
            current = null
        }
        throw IOException("No verified piece available")
    }

    override fun interrupt() {
        generation.incrementAndGet()
        current?.close()
        current = null
    }

    override fun close() {
        closed = true
        scope.cancel()
        client.dispatcher.cancelAll()
        active.forEach { runCatching { it.close() } }
        active.clear()
        client.connectionPool.evictAll()
    }
}
