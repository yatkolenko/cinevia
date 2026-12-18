package tv.cinevia.core

import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request

private val random = SecureRandom()

/** Outbound BitTorrent v1 reader. No incoming listener, file creation or background seeding. */
class Swarm(hash: String, private val sources: List<String>) : PieceProvider {
    private val id = ByteArray(20).also(random::nextBytes)
    private val target = hash.unhex().also { require(it.size == 20) }
    private val discovered = ConcurrentHashMap.newKeySet<InetSocketAddress>()
    private val responses = AtomicInteger()
    private val handshakes = AtomicInteger()
    val discoveryReplies
        get() = responses.get()

    val connectedCount
        get() = handshakes.get()

    private fun found(list: List<InetSocketAddress>) {
        responses.incrementAndGet()
        discovered.addAll(list)
        peers.addAll(list)
    }

    private val peers = ConcurrentHashMap.newKeySet<InetSocketAddress>()
    val peerCount: Int
        get() = discovered.size

    private val active = ConcurrentHashMap.newKeySet<Closeable>()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val generation = AtomicInteger()
    @Volatile private var closed = false
    private val busy = ConcurrentHashMap.newKeySet<InetSocketAddress>()
    private val ready = ConcurrentHashMap<InetSocketAddress, Wire>()
    @Volatile private var transfer: PieceTransfer? = null
    private val payload = AtomicLong()
    override val downloadedBytes
        get() = payload.get()

    val receivedBytes
        get() = transfer?.received ?: 0

    val expectedBytes
        get() = transfer?.size ?: 0

    @Volatile
    var corruptPieces = 0
        private set

    private val permitted = AtomicInteger()
    val unchokedCount
        get() = permitted.get()

    @Volatile private var info: TorrentInfo? = null
    val hasMetadata
        get() = info != null

    private val client =
        OkHttpClient.Builder()
            .callTimeout(6, TimeUnit.SECONDS)
            .dns(
                object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        InetAddress.getAllByName(hostname)
                            .filter { it.publicV4() }
                            .ifEmpty { throw UnknownHostException() }
                }
            )
            .followRedirects(false)
            .build()

    private fun <T : Closeable> watch(c: T): T {
        active.add(c)
        if (closed) {
            c.close()
            throw IOException("Stopped")
        }
        return c
    }

    private fun <T> udp(remote: InetSocketAddress, work: DatagramSocket.() -> T): T {
        val socket = watch(DatagramSocket())
        try {
            socket.soTimeout = 1700
            socket.connect(remote)
            return socket.work()
        } finally {
            socket.close()
            active.remove(socket)
        }
    }

    private fun tracker(raw: String) {
        val uri = URI(raw)
        if (uri.host == null || uri.userInfo != null || uri.fragment != null) return
        when (uri.scheme) {
            "udp" -> {
                val ip = InetAddress.getAllByName(uri.host).firstOrNull { it.publicV4() } ?: return
                found(udp(InetSocketAddress(ip, uri.port)) { announce(target, id, random) })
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
                    if (it.isSuccessful) found(trackerPeers(data))
                }
            }
        }
    }

    private suspend fun dht() {
        val routers =
            listOf("router.bittorrent.com", "router.utorrent.com", "dht.transmissionbt.com")
        val seeds = routers.map { host -> InetSocketAddress.createUnresolved(host, 6881) }
        lookupDht(seeds, { closed || peers.size >= 48 }) { remote ->
            val dest =
                if (remote.isUnresolved) {
                    val ip = InetAddress.getAllByName(remote.hostString).first { it.publicV4() }
                    InetSocketAddress(ip, remote.port)
                } else remote
            val t = ByteArray(4).also(random::nextBytes)
            val packet =
                encode(
                    mapOf(
                        "t" to t,
                        "y" to "q",
                        "q" to "get_peers",
                        "ro" to 1,
                        "a" to mapOf("id" to id, "info_hash" to target),
                    )
                )
            val response = Bencode(udp(dest) { exchange(packet) }).dict()
            require((response["t"] as ByteArray).contentEquals(t))
            val r = response["r"] as Map<*, *>
            found(
                (r["values"] as? List<*>)
                    ?.filterIsInstance<ByteArray>()
                    ?.filter { it.size == 6 }
                    ?.flatMap { compact(it) }
                    .orEmpty()
            )
            val nodes = r["nodes"] as? ByteArray ?: byteArrayOf()
            (0..nodes.size - 26 step 26).take(32).mapNotNull { start ->
                val addr =
                    compact(nodes.copyOfRange(start, start + 26), 26).firstOrNull()
                        ?: return@mapNotNull null
                val distance =
                    ByteArray(20) { (nodes[start + it].toInt() xor target[it].toInt()).toByte() }
                Contact(java.math.BigInteger(1, distance), addr)
            }
        }
    }

    suspend fun open(): TorrentInfo {
        val trackers =
            sources
                .map { it.removePrefix("tracker:") }
                .filter { it.startsWith("udp://") || it.startsWith("https://") }
                .distinct()
                .sortedByDescending { it.startsWith("https://") }
                .take(20)
        trackers.forEach { url -> scope.launch { runCatching { tracker(url) } } }
        scope.launch { runCatching { dht() } }
        return resolve()
    }

    private var localOnly = false

    suspend fun local(seed: InetSocketAddress, vararg others: InetSocketAddress): TorrentInfo {
        val local = listOf(seed, *others)
        require(local.all { it.address?.isLoopbackAddress == true })
        localOnly = true
        found(local)
        return resolve()
    }

    private suspend fun resolve(): TorrentInfo =
        withContext(Dispatchers.IO) {
            val tried = mutableSetOf<InetSocketAddress>()
            val start = System.nanoTime()
            val success = CompletableDeferred<TorrentInfo>()
            val jobs = mutableListOf<Job>()
            // Keep the connection slots occupied while discovery adds peers. One stalled
            // socket must not block a working peer discovered after the first batch.
            while (!closed && System.nanoTime() - start < 14_000_000_000L) {
                ensureActive()
                if (success.isCompleted) {
                    val metadata = success.await()
                    info = metadata
                    return@withContext metadata
                }
                jobs.removeAll { it.isCompleted }
                val batch = peers.filterNot { it in tried }.take((6 - jobs.size).coerceAtLeast(0))
                if (batch.isEmpty()) {
                    delay(150)
                    continue
                }
                tried.addAll(batch)
                jobs +=
                    batch.map { address ->
                        scope.launch {
                            if (!busy.add(address)) return@launch
                            val token = generation.get()
                            var p: Wire? = null
                            try {
                                p = connect(address)
                                val metadata =
                                    if (p.extensions) parseTorrent(p.metadata(), target) else null
                                park(p, token)
                                p = null
                                if (metadata != null) success.complete(metadata)
                            } catch (_: Exception) {
                                if (p == null) peers.remove(address)
                            } finally {
                                p?.close()
                                busy.remove(address)
                            }
                        }
                    }
                delay(45)
            }
            throw IOException("No peers with metadata")
        }

    // Keep an established connection for data instead of making a second handshake.
    private fun park(peer: Wire, token: Int) {
        if (closed || token != generation.get() || ready.size >= 8) {
            peer.close()
            return
        }
        ready.put(peer.address, peer)?.close()
        if (closed || token != generation.get()) {
            ready.remove(peer.address, peer)
            peer.close()
        }
    }

    private fun connect(address: InetSocketAddress): Wire {
        val socket = watch(Socket())
        try {
            socket.tcpNoDelay = true
            socket.connect(address, 2300)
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
        val extensions: Boolean
        private var bits: ByteArray? = null
        private var maxRequests = 16
        val address = socket.remoteSocketAddress as InetSocketAddress

        init {
            val header = byteArrayOf(19) + "BitTorrent protocol".encodeToByteArray()
            out.write(header + byteArrayOf(0, 0, 0, 0, 0, 16, 0, 0) + target + id)
            out.flush()
            val reply = ByteArray(68).also(input::readFully)
            require(
                reply.copyOfRange(0, 20).contentEquals(header) &&
                    reply.copyOfRange(28, 48).contentEquals(target)
            )
            handshakes.incrementAndGet()
            extensions = (reply[25].toInt() and 16) != 0
            if (extensions)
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
                1 -> {
                    if (choked) permitted.incrementAndGet()
                    choked = false
                }
                5 -> bits = data.copyOfRange(1, data.size)
                4 ->
                    if (data.size == 5) {
                        val n = ByteBuffer.wrap(data, 1, 4).int
                        bits?.let { b ->
                            if (n >= 0 && n / 8 < b.size)
                                b[n / 8] = (b[n / 8].toInt() or (128 ushr (n % 8))).toByte()
                        }
                    }
            }
            return data
        }

        fun metadata(): ByteArray {
            if (!extensions) throw IOException("No extended handshake")
            val deadline = System.nanoTime() + 9_000_000_000L
            var body = ByteArray(0)
            val outstanding = mutableSetOf<Int>()
            var ext = 0.toByte()
            var next = 0
            fun requestMore() {
                while (outstanding.size < minOf(4, maxRequests) && next <= body.lastIndex / BLOCK) {
                    val n = next++
                    outstanding.add(n)
                    send(byteArrayOf(20, ext) + encode(mapOf("msg_type" to 0, "piece" to n)))
                }
            }
            while (System.nanoTime() < deadline) {
                val data = receive()
                if (data.size < 3 || data[0].toInt() != 20 || data[1].toInt() !in 0..1) continue
                val b = Bencode(data.copyOfRange(2, data.size))
                val fields = b.dict()
                if (data[1].toInt() == 0 && body.isEmpty()) {
                    val extension =
                        (fields["m"] as? Map<*, *>)?.get("ut_metadata") as? Long ?: continue
                    require(extension in 1..255)
                    ext = extension.toByte()
                    val size = fields["metadata_size"] as? Long ?: continue
                    require(size in 1..4 * 1024 * 1024)
                    maxRequests = (fields["reqq"] as? Long)?.coerceIn(1, 16)?.toInt() ?: 16
                    body = ByteArray(size.toInt())
                    requestMore()
                } else if (data[1].toInt() == 1 && fields["msg_type"] == 2L) {
                    throw IOException("Metadata rejected")
                } else if (data[1].toInt() == 1 && fields["msg_type"] == 1L) {
                    val n = Math.toIntExact(fields["piece"] as Long)
                    require(body.isNotEmpty() && n in 0..body.lastIndex / BLOCK)
                    require(b.data.size - b.position == minOf(BLOCK, body.size - n * BLOCK))
                    b.data.copyInto(body, n * BLOCK, b.position)
                    require(outstanding.remove(n))
                    requestMore()
                    if (outstanding.isEmpty()) return body
                }
            }
            throw IOException("Metadata timeout")
        }

        // A single outstanding queue per TCP connection. Coalesce each request batch.
        fun download(part: PieceTransfer): Boolean {
            val pending = mutableSetOf<Int>()
            try {
                while (!part.finished && !part.expired) {
                    bits?.let { b ->
                        val index = part.index
                        if (
                            index / 8 >= b.size ||
                                (b[index / 8].toInt() and (128 ushr (index % 8))) == 0
                        )
                            throw IOException("Peer lacks piece")
                    }
                    if (!choked) {
                        while (pending.size < maxRequests) {
                            val offset = part.reserve(address, pending) ?: break
                            pending.add(offset)
                            out.writeInt(13)
                            out.writeByte(6)
                            out.writeInt(part.index)
                            out.writeInt(offset)
                            out.writeInt(part.length(offset))
                        }
                        out.flush()
                        if (pending.isEmpty()) {
                            part.awaitData()
                            continue
                        }
                    }
                    // Metadata can arrive seconds before permission to read data.
                    socket.soTimeout = if (choked) 12000 else 6500
                    val packet = receive()
                    if (packet.isEmpty()) continue
                    if (packet[0].toInt() == 0 && pending.isNotEmpty()) throw IOException("Choked")
                    if (packet[0].toInt() != 7) continue
                    val header = ByteBuffer.wrap(packet, 1, 8)
                    require(header.int == part.index)
                    val offset = header.int
                    require(pending.remove(offset) && packet.size == 9 + part.length(offset))
                    // Count each incoming block, even before a large piece is complete.
                    payload.addAndGet((packet.size - 9).toLong())
                    part.accept(address, offset, packet)
                }
                // A late duplicate response must never be parsed as part of the next piece.
                return pending.isEmpty() && !choked
            } finally {
                part.release(address)
            }
        }

        override fun close() {
            socket.close()
            active.remove(socket)
        }
    }

    private fun collect(
        part: PieceTransfer,
        token: Int,
        excluded: Set<InetSocketAddress>,
        isolated: Boolean,
    ): ByteArray {
        val attempted = mutableSetOf<InetSocketAddress>()
        val jobs = mutableListOf<Job>()
        val width = if (isolated) 1 else 5
        var bytes: ByteArray?
        try {
            while (!part.finished && !part.expired) {
                if (closed || generation.get() != token) throw InterruptedIOException()
                jobs.removeAll { it.isCompleted }
                if (isolated && jobs.isEmpty() && part.received > 0) break
                if (jobs.size < width && attempted.size < 24) {
                    val options = (ready.keys.toMutableList() + peers.shuffled()).distinct()
                    for (address in options) {
                        if (jobs.size >= width || attempted.size >= 24 || part.finished) break
                        if (busy.size >= 10 && !ready.containsKey(address)) continue
                        if (address in attempted || address in excluded || !busy.add(address))
                            continue
                        attempted.add(address)
                        jobs +=
                            scope.launch {
                                var wire: Wire? = null
                                try {
                                    if (part.finished || token != generation.get()) return@launch
                                    wire = ready.remove(address) ?: connect(address)
                                    if (token == generation.get() && wire.download(part)) {
                                        park(wire, token)
                                        wire = null
                                    }
                                } catch (_: Exception) {
                                    // The unfilled requests on this connection are available to
                                    // others.
                                } finally {
                                    wire?.close()
                                    busy.remove(address)
                                }
                            }
                    }
                    if (
                        jobs.isEmpty() &&
                            (attempted.size >= 24 ||
                                localOnly && peers.all { it in attempted || it in excluded })
                    )
                        break
                }
                part.awaitData()
            }
        } finally {
            bytes = part.finish()
        }
        if (closed || token != generation.get()) throw InterruptedIOException()
        return bytes ?: throw IOException("Incomplete video piece")
    }

    override fun fetch(piece: Int, length: Int, cancelled: () -> Boolean): ByteArray {
        val metadata = info ?: throw IOException("Missing metadata")
        require(length == metadata.pieceSize(piece))
        val token = generation.get()
        if (cancelled()) throw InterruptedIOException()
        val excluded = mutableSetOf<InetSocketAddress>()
        repeat(3) { attempt ->
            val part = PieceTransfer(piece, length)
            transfer = part
            val bytes =
                try {
                    collect(part, token, excluded, attempt > 0)
                } catch (e: IOException) {
                    if (attempt == 1 && part.received > 0 && !closed && token == generation.get()) {
                        part.onlyContributor()?.let { excluded.add(it) }
                        return@repeat
                    }
                    throw e
                }
            if (metadata.verify(piece, bytes)) return bytes
            corruptPieces++
            // Mixed data cannot identify a faulty sender. Retry the whole piece
            // from one peer at a time and never retain bytes after a hash mismatch.
            part.onlyContributor()?.let { address ->
                excluded.add(address)
                ready.remove(address)?.close()
            }
        }
        throw IOException("No verified piece available")
    }

    override fun interrupt() {
        generation.incrementAndGet()
        ready.clear()
        active.filterIsInstance<Socket>().forEach { runCatching { it.close() } }
    }

    override fun close() {
        closed = true
        ready.clear()
        scope.cancel()
        client.dispatcher.cancelAll()
        active.forEach { runCatching { it.close() } }
        active.clear()
        client.connectionPool.evictAll()
    }
}
