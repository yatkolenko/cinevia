package tv.cinevia.core

import java.security.MessageDigest

enum class Cut {
    DIRECTOR,
    EXTENDED,
    TV,
    THEATRICAL,
    FAN,
    UNKNOWN,
}

enum class Audio {
    RU,
    HINT,
    UNKNOWN,
    OTHER,
}

data class Variant(
    val stream: Stream,
    val label: String,
    val cut: Cut,
    val height: Int?,
    val hdr: String?,
    val codec: String?,
    val audio: Audio,
    val dub: Boolean,
    val seeds: Int?,
    val conflict: Boolean,
    val bytes: Long?,
    val sound: String? = null,
) {
    val key: String by lazy {
        val value =
            if (stream is Stream.Torrent) stream.hash + ":" + stream.index else stream.toString()
        MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).hex()
    }
}

private val pixels =
    Regex("""(?i)(?<![a-z0-9])(2160p|1440p|1080p|720p|576p|480p|360p|4k)(?![a-z0-9])""")
private val count = Regex("""👤\s*(\d+)""")
private val size = Regex("""(?i)(\d+(?:[.,]\d+)?)\s*(GB|MB|ГБ|МБ|GiB|MiB)\b""")

fun assess(
    label: String,
    name: String = "",
    stream: Stream = Stream.Demo(0),
    bytes: Long? = null,
): Variant {
    val raw = (name + " " + label).trim()
    val text = raw.lowercase().replace(Regex("""[._-]+"""), " ")
    fun has(pattern: String) = Regex(pattern).containsMatchIn(text)
    val heights =
        pixels
            .findAll(raw)
            .map { if (it.value.equals("4k", true)) 2160 else it.value.dropLast(1).toInt() }
            .toSet()
    val director = has("""режисс[её]рск|director['’]?s? +cut""")
    val extended = has("""расширенн|\bextended\b""")
    val theatrical = has("""\btheatrical\b|театральн|прокатн""")
    val cut =
        when {
            has("""fan *edit|фанатск|любительск\p{L}* +монтаж""") -> Cut.FAN
            listOf(director, extended, theatrical).count { it } != 1 -> Cut.UNKNOWN
            director -> Cut.DIRECTOR
            theatrical -> Cut.THEATRICAL
            has("""\btv +extended|extended +tv\b|расширенн\p{L}* +(тв|телевизи)""") -> Cut.TV
            else -> Cut.EXTENDED
        }
    val dub = has("""\bdub(?:bed)?\b|дубляж|\|\s*d\b""")
    val lang =
        text.replace(
            Regex(
                """(?:(?:russian|rus|ru|рус\p{L}*)\s*sub\p{L}*|(?:sub\p{L}*|суб\p{L}*)\s*[:/]?\s*(?:russian|rus|ru|рус\p{L}*|🇷🇺))"""
            ),
            "",
        )
    val russian = Regex("""🇷🇺|\b(rus|ru|russian|русский|русская|рус)\b""").containsMatchIn(lang)
    val hdr =
        when {
            has("""dolby vision|\bdv\b|dovi""") -> "DV"
            has("hdr10") -> "HDR10"
            has("hdr") -> "HDR"
            else -> null
        }
    val codec =
        when {
            has("hevc|[xh] ?265") -> "HEVC"
            has("av1") -> "AV1"
            has("avc|[xh] ?264") -> "AVC"
            has("vp9") -> "VP9"
            else -> null
        }
    val sound =
        when {
            has("truehd") -> "TrueHD"
            has("dts") -> "DTS"
            has("e ?ac ?3|dd\\+") -> "EAC3"
            has("ac ?3") -> "AC3"
            else -> null
        }
    val length =
        bytes
            ?: size.find(raw)?.let { m ->
                val unit =
                    if (
                        m.groupValues[2].lowercase().startsWith("m") ||
                            m.groupValues[2].lowercase().startsWith("м")
                    )
                        1048576L
                    else 1073741824L
                m.groupValues[1].replace(',', '.').toDoubleOrNull()?.times(unit)?.toLong()
            }
    return Variant(
        stream,
        raw,
        cut,
        heights.minOrNull(),
        hdr,
        codec,
        if (russian) Audio.HINT else Audio.UNKNOWN,
        dub,
        count.find(raw)?.groupValues?.get(1)?.toIntOrNull(),
        heights.size > 1,
        length,
        sound,
    )
}

data class Ability(
    val maxHeight: Int = 2160,
    val codecs: Set<String> = setOf("HEVC", "AVC", "AV1", "VP9"),
    val hdr: Set<String> = setOf("HDR", "HDR10", "DV"),
    val sound: Set<String> = setOf("AC3", "EAC3", "DTS", "TrueHD"),
    val slow: Boolean = false,
) {
    fun supports(v: Variant): Boolean {
        val file = (v.stream as? Stream.Direct)?.url?.substringBefore('?')?.lowercase()
        return v.stream !is Stream.External &&
            v.seeds != 0 &&
            (v.height ?: 0) <= maxHeight &&
            (v.hdr == null || v.hdr in hdr) &&
            (v.codec == null || v.codec in codecs) &&
            (v.sound == null || v.sound in sound) &&
            file?.substringAfterLast('.') !in setOf("iso", "rar", "zip", "wmv", "avi", "vob")
    }
}

fun List<Variant>.rank(device: Ability, ru: Boolean, manual: String? = null): List<Variant> =
    sortedWith(
        compareByDescending<Variant> { it.key == manual }
            .thenByDescending { device.supports(it) }
            .thenByDescending { ru && it.audio == Audio.RU }
            .thenBy { it.cut == Cut.FAN }
            .thenBy { it.conflict }
            .thenBy {
                device.slow &&
                    ((it.height ?: 0) > 1080 || (it.bytes ?: 0) > 8L * 1024 * 1024 * 1024)
            }
            .thenByDescending { ru && it.audio == Audio.HINT }
            .thenBy { it.audio == Audio.OTHER && ru }
            .thenByDescending { (it.height ?: 0) >= 1080 }
            .thenByDescending { it.cut in setOf(Cut.DIRECTOR, Cut.EXTENDED, Cut.TV) }
            .thenByDescending { it.height ?: 0 }
            .thenByDescending { it.hdr != null }
            .thenByDescending { it.dub }
            .thenByDescending { it.seeds ?: -1 }
    )

fun language(code: String?) =
    when (val value = code?.lowercase()?.substringBefore('-')?.substringBefore('_')) {
        "ru",
        "rus" -> "ru"
        "en",
        "eng" -> "en"
        else -> value
    }

fun resumeAt(position: Long, oldDuration: Long, newDuration: Long): Long {
    if (oldDuration <= 0 || newDuration <= 0 || position !in 1 until newDuration) return 0
    return if (kotlin.math.abs(oldDuration - newDuration) <= minOf(30000L, oldDuration / 50))
        position
    else 0
}

fun progressKey(t: Title, e: Episode?, cut: Cut) = t.key(e) + "/" + cut.name
