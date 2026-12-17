package tv.cinevia

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import tv.cinevia.core.*

@Composable
fun Detail(vm: Cinema, t: Title) =
    with(vm) {
        Backdrop(t, true)
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 52.dp, vertical = 47.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(
                if (t.demo != null) tr("КОРОТКИЙ МЕТР", "SHORT FILM")
                else if (t.id == Commons.id) "WIKIMEDIA COMMONS" else "CINEMETA  /  " + t.id,
                14,
                Grass,
                true,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (t.demo == null && t.poster != null)
                    Cover(t, false, Modifier.size(116.dp, 176.dp).clip(RoundedCornerShape(10.dp)))
                Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Label(t.name, 35, White, true, 2)
                    Label(
                        listOf(
                                t.year,
                                t.genre,
                                t.duration,
                                if (t.rating.isEmpty()) "" else "IMDb " + t.rating,
                            )
                            .filter { it.isNotBlank() }
                            .joinToString("   ·   "),
                        15,
                        Quiet,
                        false,
                        2,
                    )
                    Label(t.description, 16, White, false, 5)
                }
            }
            val mark =
                last(t)?.takeIf { it.number == episode?.number && it.season == episode?.season }
            if (mark != null)
                Label(
                    cutName(Cut.valueOf(mark.cut)) +
                        "   ·   " +
                        clock(mark.position) +
                        " / " +
                        clock(mark.duration),
                    14,
                    Grass,
                )
            Row(horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                Action(
                    if (mark == null) tr("Смотреть", "Play") else tr("Продолжить", "Resume"),
                    icon = Icons.Default.PlayArrow,
                    first = true,
                ) {
                    versions(true)
                }
                Action(tr("Версии", "Versions")) { versions(false) }
                Action(
                    if (favorite(t)) tr("В избранном", "Saved") else tr("В избранное", "Favorite"),
                    icon = Icons.Default.Favorite,
                    selected = favorite(t),
                ) {
                    toggle(t)
                }
            }
            if (t.series) {
                val seasons = t.episodes.map { it.season }.distinct()
                if (seasons.isEmpty())
                    Label(tr("Нет данных о сериях", "No episode data"), 16, Quiet)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (s in seasons) Action(
                        if (s == 0) tr("Спецвыпуски", "Specials") else tr("Сезон ", "Season ") + s,
                        selected = episode?.season == s,
                    ) {
                        episode = t.episodes.first { it.season == s }
                    }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    t.episodes
                        .filter { it.season == episode?.season }
                        .forEach { e ->
                            Action(
                                e.code + "  " + e.title,
                                Modifier.widthIn(max = 270.dp),
                                selected = episode == e,
                            ) {
                                episode = e
                                versions(false)
                            }
                        }
                }
            }
        }
    }

fun Cinema.cutName(c: Cut) =
    when (c) {
        Cut.TV -> tr("Расширенная ТВ-версия", "TV extended")
        Cut.EXTENDED -> tr("Расширенная", "Extended")
        Cut.DIRECTOR -> tr("Режиссёрская", "Director’s cut")
        Cut.THEATRICAL -> tr("Прокатная", "Theatrical")
        Cut.FAN -> tr("Фанатский монтаж", "Fan edit")
        Cut.UNKNOWN -> tr("Версия не указана", "Unspecified cut")
    }

fun Cinema.describe(v: Variant): String {
    val fields =
        listOfNotNull(
            if (v.stream is Stream.Demo && v.cut == Cut.UNKNOWN) tr("Оригинал", "Original")
            else cutName(v.cut),
            if (v.stream is Stream.Demo && v.cut != Cut.UNKNOWN)
                if (v.cut == Cut.EXTENDED) "0:36" else "0:20"
            else null,
            v.height?.let { if (it == 2160) "4K" else it.toString() + "p" },
            if (v.conflict) tr("разрешение спорное", "conflicting resolution") else null,
            v.hdr,
            v.codec,
            if (v.stream is Stream.Demo) tr("Тестовый звук RU / EN", "Test audio RU / EN")
            else
                when (v.audio) {
                    Audio.RU -> tr("Русский подтверждён", "Russian verified")
                    Audio.HINT ->
                        if (v.dub) tr("Дубляж RU заявлен", "RU dub claimed")
                        else tr("Есть метка RU", "RU label")
                    Audio.OTHER -> tr("Выбран другой язык", "Different audio selected")
                    Audio.UNKNOWN -> tr("Язык не проверен", "Audio unverified")
                },
            v.bytes?.let { "%.1f GiB".format(it / 1073741824.0) },
            v.seeds?.let { tr("Раздают ", "Seeds ") + it },
            when (v.stream) {
                is Stream.External -> tr("Внешняя ссылка", "External link")
                is Stream.Torrent -> "P2P"
                is Stream.Direct -> "HTTPS"
                else -> null
            },
        )
    return fields.joinToString("  ·  ")
}

@Composable
fun Versions(vm: Cinema) =
    with(vm) {
        var expanded by remember { mutableStateOf<String?>(null) }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label(title?.name.orEmpty() + "   " + episode?.code.orEmpty(), 26, White, true)
            Label(tr("Версии", "Versions") + "   /   " + variants.size, 18, Grass, true)
            if (issue.isNotBlank()) Label(issue, 15, Grass, false, 2)
            if (variants.isEmpty())
                Label(
                    tr("Источник не вернул вариантов", "This source returned no streams"),
                    17,
                    Quiet,
                )
            else if (title?.demo != null)
                Label(
                    tr(
                        "В ролике две тональные дорожки с метками RU и EN. Позиция сохраняется для каждого монтажа.",
                        "Two test tones are labelled RU and EN. Each cut has its own resume point.",
                    ),
                    15,
                    Quiet,
                    false,
                    2,
                )
            else
                Label(
                    tr(
                        "Монтаж и перевод указаны источником. Плеер проверит дорожки.",
                        "Cut and translation come from the source. Playback verifies the tracks.",
                    ),
                    15,
                    Quiet,
                )
            if (title?.demo == null && title?.id != Commons.id)
                Action(tr("Сменить источник", "Change source"), first = variants.isEmpty()) {
                    go(Page.SETTINGS)
                }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(variants, key = { _, v -> v.key }) { i, v ->
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val prefix =
                                when {
                                    v.key == pinned -> "★  "
                                    !ability.supports(v) -> "!  "
                                    i == 0 && !v.conflict && v.cut != Cut.FAN -> "▶  "
                                    else -> ""
                                }
                            Action(prefix + describe(v), Modifier.weight(1f), first = i == 0) {
                                choose(v, true)
                            }
                            Action(tr("Ещё", "Info")) {
                                expanded = if (expanded == v.key) null else v.key
                            }
                        }
                        if (expanded == v.key) {
                            Label(v.label, 15, Quiet, false, 6)
                            Label(
                                when {
                                    v.key == pinned -> tr("Ваш выбор", "Pinned by you")
                                    !ability.supports(v) ->
                                        tr(
                                            "Возможна несовместимость или нет раздающих",
                                            "May not be supported or has no seeds",
                                        )
                                    v.stream is Stream.Demo ->
                                        tr(
                                            "Локальная анимация. Две тональные дорожки RU и EN.",
                                            "Local animation. Two test tones labelled RU and EN.",
                                        )
                                    v.conflict ->
                                        tr(
                                            "Разрешения в названии и описании не совпадают.",
                                            "The title and description disagree on resolution.",
                                        )
                                    v.audio == Audio.RU && audio == "ru" ->
                                        tr(
                                            "При прошлом просмотре плеер выбрал русскую дорожку.",
                                            "Russian audio was selected on the last play.",
                                        )
                                    ability.slow ->
                                        tr(
                                            "При слабой сети предпочтительнее файлы до 1080p и 8 ГиБ.",
                                            "Slow network. Preference for up to 1080p and 8 GiB.",
                                        )
                                    v.cut in listOf(Cut.DIRECTOR, Cut.EXTENDED, Cut.TV) &&
                                        (v.height ?: 0) >= 1080 ->
                                        tr(
                                            "Источник указал особый монтаж в Full HD или выше.",
                                            "The source reports an alternate cut in Full HD or higher.",
                                        )
                                    else ->
                                        tr(
                                            "Заявленные параметры совместимы с устройством.",
                                            "No known conflict with device capabilities.",
                                        )
                                },
                                15,
                                Grass,
                                false,
                                2,
                            )
                        }
                    }
                }
            }
        }
    }

@Composable
fun Settings(vm: Cinema) =
    with(vm) {
        var url by remember { mutableStateOf(address) }
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 52.dp, vertical = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(tr("Настройки", "Settings"), 31, White, true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(tr("Интерфейс  ·  Русский", "Interface  ·  English"), first = true) {
                    set("ui", tr("en", "ru"))
                    reload()
                }
                Action(tr("Звук  ·  ", "Audio  ·  ") + audio.uppercase()) {
                    set("audio", if (audio == "ru") "en" else "ru")
                }
                Action(
                    if (slow) tr("Слабая сеть", "Slow network")
                    else tr("Сеть  ·  Авто", "Network  ·  Auto")
                ) {
                    set("slow", if (slow) "0" else "1")
                }
            }
            Label(tr("Каталог", "Catalog"), 19, White, true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(tr("Встроенные ролики", "Offline shorts"), selected = !online) {
                    set("online", "0")
                    reload()
                }
                Action("Cinemeta", selected = online) {
                    set("online", "1")
                    reload()
                }
            }
            Action(
                tr(
                    "Смотреть онлайн  ·  Ночь перед Рождеством  ·  Wikimedia Commons",
                    "Play online  ·  The Night Before Christmas  ·  Wikimedia Commons",
                )
            ) {
                details(Commons.title(ru), choose = true)
            }
            Label(tr("Источник видео", "Video source"), 19, White, true)
            Label(
                tr(
                    "Укажите HTTPS-адрес дополнения Stremio. Поиск передаёт запрос в Cinemeta, выбор версии отправляет ID источнику.",
                    "Use a Stremio add-on HTTPS address. Cinemeta receives search terms. The source receives the selected ID.",
                ),
                15,
                Quiet,
                false,
                2,
            )
            Field(
                url,
                "https://…/manifest.json",
                false,
                Modifier.fillMaxWidth(),
                { url = it.take(2048) },
            ) {
                source(url)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(tr("Сохранить и включить", "Save and enable")) { source(url) }
                if (address.isNotEmpty())
                    Action(tr("Удалить источники", "Clear sources")) {
                        set("source", "")
                        set("others", "")
                        set("online", "0")
                        url = ""
                        reload()
                    }
                if (get("p2p") == "yes")
                    Action(tr("Сбросить согласие P2P", "Reset P2P consent")) { set("p2p", "") }
            }
            if (warning.isNotBlank()) Label(warning, 15, Grass, false, 2)
            sources.forEachIndexed { i, s ->
                Action((i + 1).toString() + "  ·  " + s.toUri().host, selected = s == address) {
                    source(s)
                }
            }
        }
    }

@Composable
fun Message(vm: Cinema) =
    with(vm) {
        Column(
            Modifier.fillMaxSize().padding(60.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(15.dp, Alignment.CenterVertically),
        ) {
            when (page) {
                Page.CONSENT -> {
                    Label(tr("Обмен данными P2P", "Peer-to-peer transfer"), 28, White, true)
                    Label(
                        tr(
                            "Пиры и узлы поиска увидят ваш IP-адрес и идентификатор раздачи. Плеер запрашивает части файла у других участников. Раздача после остановки не ведётся. Используйте только разрешённые материалы.",
                            "Peers and discovery services see your IP address and torrent ID. The player requests file pieces from other peers. There is no background seeding. Use only authorized media.",
                        ),
                        18,
                        Quiet,
                        false,
                        6,
                    )
                    Action(tr("Отмена", "Cancel"), first = true) { back() }
                    Action(tr("Разрешить P2P и смотреть", "Allow P2P and play")) { consent() }
                }
                Page.FILES -> {
                    Label(tr("Выберите видео", "Choose video"), 25, White, true)
                    files.forEachIndexed { i, f -> Action(f.path, first = i == 0) { file(f) } }
                }
                Page.ERROR -> {
                    Label(issue, 23, White, true, 4)
                    val old = selected
                    val backup =
                        variants.firstOrNull {
                            old != null &&
                                it.key != old.key &&
                                old.cut == it.cut &&
                                it.audio == old.audio &&
                                ability.supports(it)
                        }
                    Action(tr("Повторить", "Retry"), first = true) {
                        if (old != null) choose(old, false)
                        else title?.let { details(it, choose = true) }
                    }
                    if (backup != null)
                        Action(tr("Резерв  ·  ", "Fallback  ·  ") + describe(backup)) {
                            choose(backup, true)
                        }
                    if (variants.isNotEmpty())
                        Action(tr("Все версии", "All versions")) { page = Page.VERSIONS }
                    Action(tr("Настройки источника", "Source settings")) { go(Page.SETTINGS) }
                }
                else -> {
                    Label(tr("Подключаемся…", "Connecting…"), 24, White, true)
                    Action(tr("Отмена", "Cancel"), first = true) { back() }
                }
            }
        }
    }
