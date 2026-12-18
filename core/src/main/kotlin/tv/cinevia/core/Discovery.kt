package tv.cinevia.core

import java.math.BigInteger
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.PriorityQueue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal fun InetAddress.publicV4() =
    this is Inet4Address &&
        !isAnyLocalAddress &&
        !isSiteLocalAddress &&
        !isLinkLocalAddress &&
        !isLoopbackAddress &&
        !isMulticastAddress &&
        (address[0].toInt() and 255) in 1..223 &&
        !((address[0].toInt() and 255) == 100 && (address[1].toInt() and 255) in 64..127)

internal fun compact(raw: ByteArray, step: Int = 6): List<InetSocketAddress> {
    require(step in listOf(6, 26) && raw.size % step == 0)
    return (0 until raw.size step step).take(100).mapNotNull { i ->
        val p = i + step - 6
        val ip = InetAddress.getByAddress(raw.copyOfRange(p, p + 4))
        val port = ByteBuffer.wrap(raw, p + 4, 2).short.toInt() and 65535
        if (port < 1024 || !ip.publicV4()) null else InetSocketAddress(ip, port)
    }
}

internal fun trackerPeers(data: ByteArray): List<InetSocketAddress> {
    return when (val peers = Bencode(data).dict()["peers"]) {
        is ByteArray -> compact(peers)
        is List<*> ->
            peers.take(100).mapNotNull { row ->
                val m = row as? Map<*, *> ?: return@mapNotNull null
                val port = m["port"] as? Long ?: return@mapNotNull null
                val bytes = m["ip"] as? ByteArray ?: return@mapNotNull null
                val numbers = bytes.decodeToString().split('.').map { it.toIntOrNull() ?: -1 }
                if (numbers.size != 4 || numbers.any { it !in 0..255 } || port !in 1024..65535)
                    return@mapNotNull null
                val ip = InetAddress.getByAddress(ByteArray(4) { numbers[it].toByte() })
                if (ip.publicV4()) InetSocketAddress(ip, port.toInt()) else null
            }
        else -> throw java.io.IOException("No peer list")
    }
}

internal fun DatagramSocket.exchange(request: ByteArray): ByteArray {
    send(DatagramPacket(request, request.size))
    val p = DatagramPacket(ByteArray(16384), 16384)
    receive(p)
    return p.data.copyOf(p.length)
}

// Keep the same UDP source endpoint for both phases of the BEP 15 transaction.
internal fun DatagramSocket.announce(
    target: ByteArray,
    id: ByteArray,
    random: SecureRandom,
): List<InetSocketAddress> {
    val connectId = random.nextInt()
    val a =
        ByteBuffer.wrap(
            exchange(
                ByteBuffer.allocate(16).putLong(0x41727101980L).putInt(0).putInt(connectId).array()
            )
        )
    require(a.remaining() >= 16 && a.int == 0 && a.int == connectId)
    val tx = random.nextInt()
    val b =
        ByteBuffer.wrap(
            exchange(
                ByteBuffer.allocate(98)
                    .putLong(a.long)
                    .putInt(1)
                    .putInt(tx)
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
                    .array()
            )
        )
    require(b.remaining() >= 20 && b.int == 1 && b.int == tx)
    return compact(b.array().copyOfRange(20, b.limit()))
}

internal data class Contact(val distance: BigInteger, val address: InetSocketAddress)

// Only dispatched addresses become visited. A slow or empty response must not
// erase the frontier accumulated by other nodes or hold an entire round open.
internal suspend fun lookupDht(
    seeds: List<InetSocketAddress>,
    done: () -> Boolean,
    query: suspend (InetSocketAddress) -> List<Contact>,
) = coroutineScope {
    val frontier = PriorityQueue(compareBy<Contact> { it.distance })
    val queued = mutableSetOf<InetSocketAddress>()
    fun add(c: Contact) {
        if (queued.size < 1024 && queued.add(c.address)) frontier.add(c)
    }
    seeds.forEach { add(Contact(BigInteger.ZERO, it)) }
    val replies = Channel<List<Contact>>(Channel.UNLIMITED)
    var active = 0
    var sent = 0
    while (!done() && sent < 72) {
        while (active < 6 && frontier.isNotEmpty() && sent < 72) {
            val remote = frontier.remove().address
            sent++
            active++
            launch {
                val result =
                    try {
                        query(remote)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                replies.send(result)
            }
        }
        if (active == 0) break
        replies.receive().forEach(::add)
        active--
    }
}
