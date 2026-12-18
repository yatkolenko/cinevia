package tv.cinevia.core

import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Only public catalog descriptions are eligible. No query, add-on URL or history is sent. */
internal class Synopsis(private val client: JsonClient, private val endpoint: String) {
    private val translations = LinkedHashMap<String, String>()
    private val russian = Regex("[А-Яа-яЁё]")
    @Volatile private var retryAfter = 0L

    fun cached(t: Title): String? =
        if (russian.containsMatchIn(t.description)) t.description
        else synchronized(translations) { translations[t.id] }

    fun snapshot() = synchronized(translations) { translations.toMap() }

    fun save(id: String, value: String) {
        if (value.length !in 3..1800 || !russian.containsMatchIn(value)) return
        synchronized(translations) {
            translations[id] = value
            if (translations.size > 150) translations.remove(translations.keys.first())
        }
    }

    suspend fun translate(t: Title): String? {
        cached(t)?.let {
            return it
        }
        if (t.description.isBlank() || System.currentTimeMillis() < retryAfter) return null
        // Honor the 500-byte segment limit and avoid partial words.
        val raw = t.description.trim()
        var part = raw.take(500)
        while (part.toByteArray().size > 500) part = part.dropLast(1)
        if (part.length < raw.length)
            part = part.substringBeforeLast(". ", part.substringBeforeLast(" ")) + "…"
        if (part.toByteArray().size > 500) return null
        val translated =
            withTimeoutOrNull(4500) {
                try {
                    val json =
                        client.get(
                            endpoint + "?langpair=en%7Cru&q=" + URLEncoder.encode(part, "UTF-8")
                        )
                    if (json.optBoolean("quotaFinished") || json.optInt("responseStatus") == 429) {
                        retryAfter = System.currentTimeMillis() + 3600000
                        null
                    } else
                        json
                            .optJSONObject("responseData")
                            ?.optString("translatedText")
                            ?.trim()
                            ?.takeIf { it.length in 3..1800 && russian.containsMatchIn(it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } ?: return null
        save(t.id, translated)
        return translated
    }
}
