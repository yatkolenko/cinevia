package tv.cinevia.core

import java.io.ByteArrayOutputStream

/** Byte string values stay binary. Hash the exact original info bytes, never a re-encoding. */
internal class Bencode(val data: ByteArray) {
    var position = 0
        private set

    private var nodes = 0

    private fun until(c: Char): Long {
        val start = position
        while (position < data.size && data[position].toInt() != c.code) position++
        require(position < data.size && position - start in 1..19)
        return String(data, start, position++ - start, Charsets.US_ASCII).toLong()
    }

    fun read(depth: Int = 0): Any {
        require(depth <= 20 && ++nodes <= 120000 && position < data.size)
        when (data[position].toInt().toChar()) {
            'i' -> {
                position++
                return until('e')
            }
            'd' -> {
                position++
                val values = mutableMapOf<String, Any>()
                while (data[position].toInt() != 101) {
                    val k = (read(depth + 1) as ByteArray).decodeToString()
                    require(values.put(k, read(depth + 1)) == null)
                }
                position++
                return values
            }
            'l' -> {
                position++
                val list = mutableListOf<Any>()
                while (data[position].toInt() != 101) list.add(read(depth + 1))
                position++
                return list
            }
            else -> {
                val n = until(':')
                require(n in 0..(data.size - position).toLong())
                return data.copyOfRange(position, position + n.toInt()).also {
                    position += n.toInt()
                }
            }
        }
    }

    fun dict() = read() as Map<*, *>
}

internal fun encode(value: Any): ByteArray {
    val out = ByteArrayOutputStream()
    fun put(v: Any) {
        when (v) {
            is Map<*, *> -> {
                out.write(100)
                v.entries
                    .sortedBy { it.key.toString() }
                    .forEach {
                        put(it.key!!)
                        put(it.value!!)
                    }
                out.write(101)
            }
            is List<*> -> {
                out.write(108)
                v.forEach { put(it!!) }
                out.write(101)
            }
            is Number -> out.write(("i" + v.toString() + "e").encodeToByteArray())
            is String -> put(v.encodeToByteArray())
            is ByteArray -> {
                out.write((v.size.toString() + ":").encodeToByteArray())
                out.write(v)
            }
            else -> error("Invalid bencode")
        }
    }
    put(value)
    return out.toByteArray()
}

internal fun parseTorrent(data: ByteArray, hash: ByteArray): TorrentInfo {
    require(data.sha1().contentEquals(hash))
    val codec = Bencode(data)
    val map = codec.dict()
    require(codec.position == data.size)
    fun segment(raw: Any?): String {
        val s = (raw as ByteArray).decodeToString()
        require(
            s.isNotBlank() &&
                s != "." &&
                s != ".." &&
                s.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }
        )
        return s
    }
    val raw = map["files"] as? List<*> ?: listOf(map)
    var base = 0L
    val files =
        raw.mapIndexed { i, item ->
            val entry = item as Map<*, *>
            val name =
                (entry["path"] as? List<*>)?.joinToString("/") { segment(it) }
                    ?: segment(entry["name"])
            val size = entry["length"] as Long
            require(size >= 0)
            MediaFile(i, name, base, size).also { base = Math.addExact(base, size) }
        }
    return TorrentInfo(
        Math.toIntExact(map["piece length"] as Long),
        map["pieces"] as ByteArray,
        files,
    )
}
