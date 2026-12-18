package tv.cinevia

import tv.cinevia.core.ChartPeriod

const val PREVIEW_SIZE = 10

enum class HomeFeed(val key: String, val period: ChartPeriod? = null) {
    MONTH("month", ChartPeriod.MONTH),
    DAY("day", ChartPeriod.DAY),
    YEAR("year", ChartPeriod.YEAR),
    BEST("best"),
    RECENT("recent"),
    SERIES("series"),
}

fun Cinema.heading(feed: HomeFeed, preview: Boolean): String {
    val top = if (preview) tr("Топ-10 за ", "Top 10 · ") else tr("Топ за ", "Top movies · ")
    return when (feed) {
        HomeFeed.MONTH -> top + tr("месяц", "Last 30 days")
        HomeFeed.DAY -> top + tr("сутки", "Last 24 hours")
        HomeFeed.YEAR -> top + tr("год", "Last 12 months")
        HomeFeed.BEST -> tr("Лучшие оценки", "Top rated")
        HomeFeed.RECENT -> tr("Новинки", "New releases")
        HomeFeed.SERIES -> tr("Сериалы", "Series")
    }
}

fun Cinema.sourceLabel(feed: HomeFeed): String =
    when (feed) {
        HomeFeed.MONTH,
        HomeFeed.DAY -> tr("JustWatch · США", "JustWatch · US")
        HomeFeed.YEAR -> tr("Просмотры · MDBList", "Most watched · MDBList")
        HomeFeed.BEST -> tr("Кинопоиск · выборка Cinevia", "KinoPoisk · Cinevia selection")
        HomeFeed.RECENT -> tr("По дате премьеры · Cinemeta", "By release date · Cinemeta")
        HomeFeed.SERIES -> "Cinemeta"
    }
