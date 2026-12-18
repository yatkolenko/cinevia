package tv.cinevia

import tv.cinevia.core.Episode

/** Transport IDs and saved progress keys stay independent of the interface language. */
internal fun Episode.label(ru: Boolean, includeSeason: Boolean = true): String =
    when {
        season == 0 -> if (ru) "Спецвыпуск $number" else "Special $number"
        !includeSeason -> if (ru) "Серия $number" else "Episode $number"
        ru -> "Сезон $season, серия $number"
        else -> "Season $season, episode $number"
    }

internal fun Episode.jumpLabel(current: Episode?, ru: Boolean, previous: Boolean): String {
    val destination = label(ru, season != current?.season)
    return if (previous) "←  $destination" else "$destination  →"
}

private val savedEpisode = Regex("""S(\d+)E(\d+)""")

internal fun nextEpisodeLabel(value: String, ru: Boolean): String {
    val match = savedEpisode.matchEntire(value)
    val season = match?.groupValues?.get(1)?.toIntOrNull()
    val number = match?.groupValues?.get(2)?.toIntOrNull()
    if (season == null || number == null || number < 1)
        return if (ru) "Следующая серия" else "Next episode"
    return (if (ru) "Далее · " else "Next · ") + Episode(season, number).label(ru)
}
