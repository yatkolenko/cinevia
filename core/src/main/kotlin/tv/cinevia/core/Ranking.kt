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

enum class Voice {
    DUB,
    MULTI,
    DUO,
    SOLO,
    ORIGINAL,
}

// These are labels from the source. Only Media3 knows which tracks actually exist.
fun voiceTags(label: String): Set<Voice> {
    val text = label.lowercase().replace(fixed("""[._-]+"""), " ")
    fun has(pattern: String) = fixed(pattern).containsMatchIn(text)
    return buildSet {
        if (has("""\bdub(?:bed)?\b|дубляж|дублирован|\|\s*d\b""")) add(Voice.DUB)
        if (has("""\bmvo\b|многоголос""")) add(Voice.MULTI)
        if (has("""\bdvo\b|двухголос""")) add(Voice.DUO)
        if (has("""\b(?:avo|svo)\b|одноголос|авторский перевод""")) add(Voice.SOLO)
        if (has("""\boriginal(?: audio)?\b|оригинальная дорожка""")) add(Voice.ORIGINAL)
    }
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
    val voices by lazy { voiceTags(label) }
    val discovery by lazy {
        when (stream) {
            is Stream.Direct -> if (stream.url.isBlank()) 2 else 4
            is Stream.Torrent -> {
                val hasTrackers =
                    stream.sources.any {
                        it.startsWith("tracker:udp://") ||
                            it.startsWith("tracker:https://") ||
                            it.startsWith("udp://") ||
                            it.startsWith("https://")
                    }
                when {
                    (seeds ?: 0) >= 12 && hasTrackers -> 3
                    (seeds ?: 0) >= 5 || (hasTrackers && (seeds ?: 0) >= 2) -> 2
                    else -> 1
                }
            }
            else -> 0
        }
    }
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

// Only fixed patterns from assess() are ever put in this cache.
private val compiled = java.util.concurrent.ConcurrentHashMap<String, Regex>()

private fun fixed(pattern: String) = compiled.computeIfAbsent(pattern) { Regex(it) }

fun assess(
    label: String,
    name: String = "",
    stream: Stream = Stream.Direct(""),
    bytes: Long? = null,
): Variant {
    val raw = (name + " " + label).trim()
    val text = raw.lowercase().replace(fixed("""[._-]+"""), " ")
    fun has(pattern: String) = fixed(pattern).containsMatchIn(text)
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
            fixed(
                """(?:(?:russian|rus|ru|рус\p{L}*)\s*sub\p{L}*|(?:sub\p{L}*|суб\p{L}*)\s*[:/]?\s*(?:russian|rus|ru|рус\p{L}*|🇷🇺))"""
            ),
            "",
        )
    val russian = fixed("""🇷🇺|\b(rus|ru|russian|русский|русская|рус)\b""").containsMatchIn(lang)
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
            .thenByDescending { it.discovery }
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

/** Group the source's claims. Media3 still has to identify the actual tracks. */
data class Edition(val cut: Cut, val voice: Voice?, val russian: Boolean)

data class PlaybackOption(val edition: Edition, val first: Variant)

fun List<Variant>.editions(
    device: Ability,
    height: Int?,
    preferRussian: Boolean,
): List<PlaybackOption> {
    val result = linkedMapOf<Edition, Variant>()
    for (v in this) {
        if (!device.supports(v) || v.conflict || (height != null && v.height != height)) continue
        val ru = v.audio == Audio.HINT || v.audio == Audio.RU
        val voices: List<Voice?> = if (v.voices.isEmpty()) listOf(null) else v.voices.toList()
        for (voice in voices) {
            val edition = Edition(v.cut, voice, ru && voice != Voice.ORIGINAL)
            result.putIfAbsent(edition, v)
        }
    }
    val choices = result.map { PlaybackOption(it.key, it.value) }
    val hasRussian = choices.any { it.edition.russian }
    return choices
        .filter {
            !preferRussian ||
                !hasRussian ||
                it.edition.russian ||
                it.edition.voice == Voice.ORIGINAL
        }
        .sortedWith(
            compareBy<PlaybackOption> { it.edition.voice?.ordinal ?: Int.MAX_VALUE }
                .thenBy { it.edition.cut == Cut.FAN }
                .thenBy { it.edition.cut != Cut.UNKNOWN }
        )
}

private fun Variant.matchesPlayback(first: Variant, ability: Ability, voice: Voice?): Boolean {
    if (
        stream !is Stream.Torrent ||
            first.stream !is Stream.Torrent ||
            stream.hash.equals(first.stream.hash, true) ||
            conflict ||
            !ability.supports(this) ||
            cut != first.cut
    )
        return false
    val compatibleAudio = audio == first.audio || (first.audio == Audio.RU && audio == Audio.HINT)
    return compatibleAudio && (if (voice == null) !first.dub || dub else voice in voices)
}

/** A file-backed movie has one video track. Other resolutions need a compatible file. */
fun List<Variant>.qualityChoices(
    first: Variant,
    ability: Ability,
    voice: Voice?,
): Map<Int, Variant> {
    val result = sortedMapOf<Int, Variant>(reverseOrder())
    for (option in this) {
        val height = option.height ?: continue
        if (height != first.height && option.matchesPlayback(first, ability, voice))
            result.putIfAbsent(height, option)
    }
    return result
}

/** A selected audio option or resolution is a constraint, not a particular server. */
fun List<Variant>.startupChoices(
    first: Variant,
    ability: Ability,
    pinned: Boolean,
    voice: Voice? = null,
    height: Int? = null,
): List<Variant> {
    if (pinned || first.stream !is Stream.Torrent) return listOf(first)
    val others =
        asSequence()
            .filter {
                it.matchesPlayback(first, ability, voice) && (height == null || it.height == height)
            }
            .sortedWith(
                compareByDescending<Variant> { it.discovery }
                    .thenByDescending { (it.height ?: 0) >= minOf(first.height ?: 720, 1080) }
                    .thenByDescending { (it.seeds ?: 0) >= 20 }
                    .thenByDescending { !ability.slow || (it.height ?: 0) <= 1080 }
                    .thenByDescending { it.seeds ?: -1 }
            )
    return listOfNotNull(first, others.firstOrNull())
}
