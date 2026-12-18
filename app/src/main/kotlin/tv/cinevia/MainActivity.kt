package tv.cinevia

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import kotlinx.coroutines.delay
import tv.cinevia.core.*

val Ink = Color(0xFF0A0C10)
val Grass = Color(0xFFC5F86F)
val Quiet = Color(0xFFBBBFCA)
val Panel = Color(0xFF24262D)
val White = Color.White
val Clear = Color.Transparent
private val TileText =
    TextStyle(fontSize = 15.sp, lineHeight = 18.75.sp, fontWeight = FontWeight.Bold)
private val Soft = RoundedCornerShape(10.dp)
private val LocalCovers = staticCompositionLocalOf<ImageLoader> { error("No loader") }

private object TvScroll : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val margin = containerSize * .06f
        return when {
            offset < 0 -> offset - containerSize * .25f
            offset + size > containerSize -> offset + size - containerSize + margin
            else -> 0f
        }
    }
}

class MainActivity : ComponentActivity() {
    private val vm by viewModels<Cinema>()

    override fun onStop() {
        vm.background()
        super.onStop()
    }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val loader =
            ImageLoader.Builder(applicationContext)
                .bitmapFactoryMaxParallelism(2)
                .memoryCache {
                    MemoryCache.Builder(applicationContext).maxSizeBytes(40 * 1024 * 1024).build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(cacheDir.resolve("covers"))
                        .maxSizeBytes(64L * 1024 * 1024)
                        .build()
                }
                .build()
        setContent {
            CompositionLocalProvider(
                LocalCovers provides loader,
                LocalBringIntoViewSpec provides TvScroll,
            ) {
                MaterialTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) { if (vm.ready) App(vm) }
                }
            }
        }
    }
}

@Composable
fun Label(
    value: String,
    size: Int = 16,
    color: Color = White,
    bold: Boolean = false,
    lines: Int = 1,
    modifier: Modifier = Modifier,
) {
    Text(
        value,
        modifier,
        color = color,
        fontSize = size.sp,
        lineHeight = (size * 1.25).sp,
        maxLines = lines,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Action(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    first: Boolean = false,
    selected: Boolean = false,
    onFocus: () -> Unit = {},
    click: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val request = remember { FocusRequester() }
    LaunchedEffect(first) { if (first) request.requestFocus() }
    val color = if (focused) Grass else if (selected) White else Panel
    val fg = if (focused || selected) Ink else White
    Row(
        modifier
            .focusRequester(request)
            .onFocusChanged {
                focused = it.isFocused
                if (focused) onFocus()
            }
            .clip(Soft)
            .background(color)
            .clickable(onClick = click)
            .heightIn(min = 41.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(21.dp), tint = fg)
        Label(label, 15, fg, true, 2)
    }
}

@Composable
fun Field(
    value: String,
    hint: String,
    first: Boolean,
    modifier: Modifier,
    edit: (String) -> Unit,
    done: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(first) { if (first) focus.requestFocus() }
    val keyboard = LocalSoftwareKeyboardController.current
    BasicTextField(
        value,
        edit,
        modifier
            .focusRequester(focus)
            .onFocusChanged { on = it.isFocused }
            .background(Panel, Soft)
            .border(2.dp, if (on) Grass else Clear, Soft)
            .padding(14.dp),
        singleLine = true,
        textStyle = TextStyle(color = White, fontSize = 18.sp),
        cursorBrush = SolidColor(Grass),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions =
            KeyboardActions(
                onDone = {
                    keyboard?.hide()
                    done()
                }
            ),
        decorationBox = { inner ->
            if (value.isEmpty()) Label(hint, 18, Quiet)
            inner()
        },
    )
}

@Composable
fun Cover(t: Title, hero: Boolean, modifier: Modifier, large: Boolean = false) {
    val model = if (hero) t.background ?: t.poster else t.poster ?: t.background
    val context = LocalContext.current
    val request =
        remember(model, hero, large, context) {
            val width =
                when {
                    large -> 960
                    hero -> 256
                    else -> 208
                }
            val height = if (hero) width * 9 / 16 else width * 3 / 2
            ImageRequest.Builder(context)
                .data(model)
                // The same artwork is used for tiles and details. Keep the two
                // decoded sizes in separate cache entries even on a fast focus change.
                .memoryCacheKey(model?.let { "$width:$height:$it" })
                .size(width, height)
                .precision(Precision.EXACT)
                .allowRgb565(!large)
                .crossfade(false)
                .build()
        }
    AsyncImage(
        request,
        null,
        LocalCovers.current,
        modifier,
        fallback = painterResource(R.drawable.icon),
        error = painterResource(R.drawable.icon),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun Backdrop(t: Title) {
    Box(Modifier.fillMaxWidth().height(540.dp)) {
        Cover(
            t,
            true,
            Modifier.fillMaxHeight().fillMaxWidth(.77f).align(Alignment.TopEnd),
            large = true,
        )
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Ink,
                        .25f to Ink,
                        .55f to Ink.copy(alpha = .82f),
                        .94f to Clear,
                    )
                )
        )
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.verticalGradient(0f to Ink.copy(alpha = .18f), .51f to Clear, 1f to Ink)
                )
        )
    }
}

@Composable
private fun App(vm: Cinema) =
    with(vm) {
        BackHandler(enabled = page != Page.HOME) { back() }
        val state = rememberSaveableStateHolder()
        // Keep only the browsing path under a detail. Release artwork during playback.
        val browsing = page == root || page == Page.DETAIL || (page == Page.WAIT && openingDetails)
        if (browsing && (root == Page.HOME || root == Page.CHART)) {
            state.SaveableStateProvider(Page.HOME.name) {
                BrowseLayer(page == Page.HOME) { Home(vm, page == Page.HOME) }
            }
        }
        if (browsing && root != Page.HOME) {
            state.SaveableStateProvider(root.name) { BrowseLayer(page == root) { Browse(vm) } }
        }
        if (page == Page.HOME) LaunchedEffect(Unit) { state.removeState(Page.CHART.name) }
        key(page) {
            when (page) {
                Page.HOME,
                Page.SEARCH,
                Page.HISTORY,
                Page.CHART,
                Page.SAVED -> Unit
                // Back between two films stays on DETAIL. Give each film its own
                // scroll state so a restored part can start beyond the first viewport.
                Page.DETAIL -> title?.let { film -> key(film.id) { Detail(vm, film) } }
                Page.SETTINGS -> Settings(vm)
                Page.VERSIONS -> Versions(vm)
                Page.PLAYER -> play?.let { key(it.key) { Watch(vm, it) } }
                else -> Message(vm)
            }
        }
    }

// Hide at placement time so covered rows do not draw, consume input or take focus.
@Composable
private fun BrowseLayer(visible: Boolean, content: @Composable () -> Unit) {
    val placed by rememberUpdatedState(visible)
    Box(
        Modifier.fillMaxSize().layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            layout(child.width, child.height) { if (placed) child.place(0, 0) }
        }
    ) {
        content()
    }
}

@Composable
private fun Rail(vm: Cinema) =
    with(vm) {
        Column(
            Modifier.width(75.dp).fillMaxHeight().background(Ink).padding(vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painterResource(R.drawable.icon),
                "cinevia",
                Modifier.size(47.dp).clip(RoundedCornerShape(14.dp)),
            )
            Spacer(Modifier.weight(1f))
            val names =
                listOf(
                    tr("Главная", "Home"),
                    tr("Поиск", "Search"),
                    tr("Избранное", "Favorites"),
                    tr("История", "History"),
                    tr("Настройки", "Settings"),
                )
            listOf(
                    Page.HOME to Icons.Default.Home,
                    Page.SEARCH to Icons.Default.Search,
                    Page.SAVED to Icons.Default.Favorite,
                    Page.HISTORY to Icons.Default.DateRange,
                    Page.SETTINGS to Icons.Default.Settings,
                )
                .forEachIndexed { i, (dest, icon) ->
                    if (i == 4) Spacer(Modifier.weight(1f))
                    var on by remember { mutableStateOf(false) }
                    val request = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        if (
                            (focus == "saved" && dest == Page.SAVED) ||
                                (focus == "history" && dest == Page.HISTORY) ||
                                (dest == Page.HOME &&
                                    page == Page.HOME &&
                                    loading &&
                                    focus.isEmpty())
                        )
                            request.requestFocus()
                    }
                    Box(
                        Modifier.padding(vertical = 5.dp)
                            .size(43.dp)
                            .focusRequester(request)
                            .onFocusChanged { on = it.isFocused }
                            .clip(Soft)
                            .background(if (on) Grass else if (page == dest) Panel else Clear)
                            .clickable { go(dest) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            icon,
                            names[i],
                            Modifier.size(23.dp),
                            tint = if (on) Ink else if (page == dest) Grass else Quiet,
                        )
                    }
                }
        }
    }

/** Request focus only after the destination has been placed, including after a Back press. */
internal class HomeFocus {
    private val targets = mutableMapOf<String, FocusRequester>()

    @Composable
    fun target(id: String): FocusRequester {
        val requester = remember { FocusRequester() }
        DisposableEffect(id, requester) {
            targets[id] = requester
            onDispose { targets.remove(id, requester) }
        }
        return requester
    }

    fun restore(id: String, first: String) {
        val fallback = targets.entries.firstOrNull { !it.key.startsWith("more_") }
        (targets[id] ?: targets[first] ?: fallback?.value)?.requestFocus()
    }
}

@Composable
private fun Home(vm: Cinema, visible: Boolean) =
    with(vm) {
        val targets = remember { HomeFocus() }
        val recent =
            remember(history, libraryTitles, prefs) {
                history
                    .distinctBy { it.titleId }
                    .filter(::onHome)
                    .mapNotNull { libraryTitles[it.titleId] }
                    .take(PREVIEW_SIZE)
            }
        val rows = remember(feeds) { feeds.filterValues { it.isNotEmpty() } }
        val first =
            recent.firstOrNull()?.let { "continue_" + it.id }
                ?: if (loading) null
                else rows.entries.firstOrNull()?.let { it.key.key + "_" + it.value.first().id }
        LaunchedEffect(visible, first) {
            if (visible && first != null) targets.restore(focus, first)
        }
        Row(Modifier.fillMaxSize()) {
            Rail(vm)
            Column(
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, top = 18.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Shelf(
                    vm,
                    "continue",
                    tr("История просмотров", "Viewing history"),
                    recent,
                    targets = targets,
                )
                if (loading) Label(tr("Загружаем подборки…", "Loading charts…"), 18, Quiet)
                for ((feed, films) in rows) key(feed) {
                    Shelf(
                        vm,
                        feed.key,
                        heading(feed, true),
                        remember(films) { films.take(PREVIEW_SIZE) },
                        targets = targets,
                        feed = feed,
                        more = films.size > PREVIEW_SIZE,
                    )
                }
                if (warning.isNotBlank()) {
                    Label(warning, 16, Grass, lines = 3)
                    Action(tr("Повторить", "Retry")) { reload() }
                }
            }
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Browse(vm: Cinema) =
    with(vm) {
        if (root == Page.HISTORY || root == Page.CHART) {
            Row(Modifier.fillMaxSize()) {
                Rail(vm)
                if (root == Page.HISTORY) History(vm) else Chart(vm)
            }
            return@with
        }
        val fav =
            remember(root, saved, libraryTitles) {
                if (root != Page.SEARCH) saved.filter { it.favorite }.map(::restore)
                else emptyList()
            }
        val scroll = rememberScrollState()
        val resultsFocus = remember { FocusRequester() }
        Row(Modifier.fillMaxSize()) {
            Rail(vm)
            Column(
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(scroll)
                    .padding(start = 24.dp, top = 32.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(17.dp),
            ) {
                when (root) {
                    Page.SEARCH -> Search(vm, resultsFocus)
                    Page.SAVED -> {
                        Label(tr("Избранное", "Favorites"), 32, White, true)
                        if (fav.isEmpty())
                            Label(
                                tr(
                                    "Добавляйте фильмы и сериалы из карточки",
                                    "Add a favorite from the details screen",
                                ),
                                18,
                                Quiet,
                            )
                        Shelf(vm, "fav", "", fav)
                    }
                    else -> Unit
                }
                if (root == Page.SEARCH) {
                    if (searchError.isNotEmpty()) {
                        Label(searchError, 16, Grass)
                        Action(tr("Повторить", "Retry")) { reload() }
                    }
                    if (
                        !searching &&
                            searchMovies.isEmpty() &&
                            searchSeries.isEmpty() &&
                            searchError.isEmpty()
                    )
                        Label(
                            if (query.isBlank())
                                tr("Начните вводить название", "Start typing a title")
                            else
                                tr(
                                    "Совпадений нет. Попробуйте другое название.",
                                    "No matches. Try another title.",
                                ),
                            17,
                            Quiet,
                        )
                    // Some TV IMEs leave the visibility inset set after dismissing the keyboard.
                    // Keep the actual focusable result rows mounted independently of that inset.
                    Shelf(vm, "querymovie", tr("Фильмы", "Movies"), searchMovies, resultsFocus)
                    Shelf(
                        vm,
                        "queryseries",
                        tr("Сериалы", "Series"),
                        searchSeries,
                        if (searchMovies.isEmpty()) resultsFocus else null,
                    )
                }
            }
        }
    }

@Composable
private fun History(vm: Cinema) =
    with(vm) {
        val rows =
            remember(history, libraryTitles) {
                history.mapNotNull { m -> libraryTitles[m.titleId]?.let { it to m } }
            }
        Column(
            Modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(tr("История просмотров", "Viewing history"), 30, White, true)
            if (rows.isEmpty())
                Label(
                    tr(
                        "Здесь появятся просмотренные фильмы и серии",
                        "Watched movies and episodes will appear here",
                    ),
                    17,
                    Quiet,
                )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                itemsIndexed(rows, key = { _, entry -> entry.second.key }) { i, (t, m) ->
                    val key = "history_" + m.key
                    val ep =
                        if (m.season != null && m.number != null)
                            Episode(m.season, m.number).label(ru)
                        else t.year
                    val time =
                        if (m.position == 0L) tr("Просмотрено", "Watched")
                        else clock(m.position) + " / " + clock(m.duration)
                    val date =
                        java.time.Instant.ofEpochMilli(m.time)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toLocalDate()
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(t, false, Modifier.size(50.dp, 72.dp).clip(Soft))
                        Action(
                            t.name +
                                "   ·   " +
                                ep +
                                "   ·   " +
                                cutName(Cut.valueOf(m.cut)) +
                                "   ·   " +
                                time +
                                "   ·   " +
                                date,
                            Modifier.weight(1f),
                            first =
                                page == Page.HISTORY &&
                                    (focus == key || focus == "history" && i == 0),
                            onFocus = { focus = key },
                        ) {
                            details(t, mark = m)
                        }
                    }
                }
            }
        }
    }

@Composable
private fun Chart(vm: Cinema) =
    with(vm) {
        val data = feeds[chartFeed].orEmpty()
        Column(
            Modifier.fillMaxSize().padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Label(heading(chartFeed, false), 27, White, true)
            Label(sourceLabel(chartFeed), 16, Quiet)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                itemsIndexed(data, key = { _, t -> t.id }) { index, t ->
                    val id = "chart" + index
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label(
                            (index + 1).toString(),
                            22,
                            Grass,
                            true,
                            modifier = Modifier.width(38.dp),
                        )
                        Cover(t, false, Modifier.size(50.dp, 72.dp).clip(Soft))
                        Action(
                            t.name +
                                "   ·   " +
                                if (chartFeed == HomeFeed.RECENT) t.released
                                else
                                    t.year +
                                        if (chartFeed == HomeFeed.BEST) "   ·   " + t.kpLabel(ru)
                                        else "",
                            Modifier.weight(1f),
                            first = page == Page.CHART && focus == id,
                            onFocus = { focus = id },
                        ) {
                            details(t)
                        }
                    }
                }
            }
        }
    }

fun Title.kpLabel(ru: Boolean) =
    kp?.let {
            (if (ru) "Кинопоиск\u00A0" else "KinoPoisk\u00A0") +
                String.format(java.util.Locale.US, "%.1f", it)
        }
        .orEmpty()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Search(vm: Cinema, resultsFocus: FocusRequester) =
    with(vm) {
        val value = query
        val controller = LocalSoftwareKeyboardController.current
        var enterResults by remember { mutableStateOf(false) }
        val hasMatches = searchMovies.isNotEmpty() || searchSeries.isNotEmpty()
        LaunchedEffect(enterResults, hasMatches, searching) {
            if (enterResults && !searching) {
                if (hasMatches) {
                    withFrameNanos {}
                    resultsFocus.requestFocus()
                }
                enterResults = false
            }
        }
        fun selectResults() {
            controller?.hide()
            enterResults = true
        }
        val context = LocalContext.current
        val intent =
            remember(ru) {
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tr("ru-RU", "en-US"))
                    .putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
            }
        val hasVoice =
            remember(context, intent) { intent.resolveActivity(context.packageManager) != null }
        val voice =
            rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                result ->
                result.data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                    ?.let { query = it.take(180) }
            }
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(tr("Поиск", "Search"), 32, White, true)
            Label(
                if (searching) tr("Ищем…", "Searching…")
                else if (value.isBlank()) tr("Кино и сериалы", "Movies and series")
                else tr("Найдено ", "Results ") + (searchMovies.size + searchSeries.size),
                15,
                Quiet,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Field(
                value,
                tr("Фильм или сериал", "Movie or series"),
                focus == "query",
                Modifier.width(400.dp)
                    .onFocusChanged { if (it.hasFocus) focus = "query" }
                    .onPreviewKeyEvent {
                        if (it.type != KeyEventType.KeyDown || it.key != Key.DirectionDown) false
                        else if (hasMatches || searching) {
                            selectResults()
                            true
                        } else false
                    },
                {
                    enterResults = false
                    query = it.take(180)
                },
            ) {
                selectResults()
            }
            if (hasMatches || searching)
                Action(tr("К результатам ↓", "Results ↓")) { selectResults() }
            if (hasVoice) Action(tr("Голосом", "Voice")) { voice.launch(intent) }
        }
    }

@Composable
internal fun Shelf(
    vm: Cinema,
    row: String,
    name: String,
    items: List<Title>,
    resultsFocus: FocusRequester? = null,
    more: Boolean = false,
    targets: HomeFocus? = null,
    feed: HomeFeed? = null,
) =
    with(vm) {
        if (items.isNotEmpty()) {
            val home = targets != null
            val parts = row == "parts"
            val moreId = "more_" + row
            val moreTarget = if (more || row == "continue") targets?.target(moreId) else null
            val window = LocalView.current
            // The renderer can move a whole row without redrawing its covers and text.
            // Avoid retaining row-sized textures on surfaces larger than Full HD.
            val layer =
                if (home && window.width in 1..1920) CompositingStrategy.Offscreen
                else CompositingStrategy.Auto
            Column(
                Modifier.graphicsLayer(compositingStrategy = layer),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (name.isNotEmpty())
                    Row(
                        Modifier.fillMaxWidth().padding(end = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label(name, 20, White, true)
                        if (feed != null)
                            Label(
                                sourceLabel(feed),
                                14,
                                Quiet,
                                modifier = Modifier.padding(start = 14.dp),
                            )
                        Spacer(Modifier.weight(1f))
                        if (moreTarget != null && feed != null)
                            Action(
                                tr("Больше  ›", "More  ›"),
                                modifier = Modifier.focusRequester(moreTarget),
                                onFocus = { focus = moreId },
                            ) {
                                chart(feed)
                            }
                        else if (moreTarget != null && row == "continue")
                            Action(
                                tr("Вся история  ›", "Full history  ›"),
                                Modifier.focusRequester(moreTarget),
                                onFocus = { focus = moreId },
                            ) {
                                go(Page.HISTORY)
                            }
                    }
                val posters = row == "querymovie" || row == "queryseries"
                val lead = with(LocalDensity.current) { 190.dp.toPx() }
                val listState =
                    rememberLazyListState(
                        initialFirstVisibleItemIndex =
                            if (parts) items.indexOfFirst { it.id == partFocus }.coerceAtLeast(0)
                            else 0
                    )
                var reachedViewport by remember { mutableStateOf(false) }
                var drawCovers by remember { mutableStateOf(!posters) }
                LaunchedEffect(items, posters) {
                    if (posters) {
                        drawCovers = false
                        delay(210)
                        drawCovers = true
                    }
                }
                val leading by
                    remember(listState, items) {
                        derivedStateOf { items.getOrNull(listState.firstVisibleItemIndex)?.id }
                    }
                LazyRow(
                    Modifier.fillMaxWidth()
                        .then(
                            if (reachedViewport) Modifier
                            else
                                Modifier.onGloballyPositioned { position ->
                                    // Start one shelf ahead, without decoding the entire catalog.
                                    val near =
                                        if (home) {
                                            val y = position.positionInWindow().y
                                            y < window.height + lead &&
                                                y + position.size.height > -lead
                                        } else position.boundsInWindow().height > 0f
                                    if (near) reachedViewport = true
                                }
                        ),
                    state = listState,
                    contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(items, key = { index, t -> if (posters) index else t.id }) {
                        index,
                        t ->
                        val id = row + "_" + t.id
                        val request = targets?.target(id) ?: remember { FocusRequester() }
                        var on by remember { mutableStateOf(false) }
                        if (!home)
                            LaunchedEffect(id, page) {
                                if (
                                    (parts && t.id == partFocus) ||
                                        (!parts && page == root && focus == id)
                                )
                                    request.requestFocus()
                            }
                        Column(
                            Modifier.width(if (posters) 146.dp else 195.dp)
                                .then(
                                    if (posters && resultsFocus != null && t.id == leading)
                                        Modifier.focusRequester(resultsFocus)
                                    else Modifier
                                )
                                .focusRequester(request)
                                .focusProperties {
                                    if (index == items.lastIndex && moreTarget != null)
                                        right = moreTarget
                                }
                                .onFocusChanged {
                                    on = it.isFocused
                                    if (on && !parts) focus = id
                                }
                                .clickable(interactionSource = null, indication = null) {
                                    if (parts) openPart(t) else details(t)
                                },
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .height(if (posters) 202.dp else 107.dp)
                                    .clip(Soft)
                                    .background(Panel)
                                    .drawWithContent {
                                        drawContent()
                                        if (on)
                                            drawRoundRect(
                                                Grass,
                                                cornerRadius = CornerRadius(10.dp.toPx()),
                                                style = Stroke(6.dp.toPx()),
                                            )
                                    }
                            ) {
                                if (drawCovers && reachedViewport)
                                    Cover(
                                        t,
                                        !posters && t.background != null,
                                        Modifier.fillMaxSize(),
                                    )
                                else if (!home)
                                    Label(t.name, 15, Quiet, true, 4, Modifier.padding(12.dp))
                                if (row == "best")
                                    Label(
                                        remember(t.kp) {
                                            String.format(java.util.Locale.US, "%.1f", t.kp)
                                        },
                                        15,
                                        Ink,
                                        true,
                                        modifier =
                                            Modifier.padding(7.dp)
                                                .background(Grass, Soft)
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                if (feed?.period != null || feed == HomeFeed.RECENT)
                                    Label(
                                        (index + 1).toString(),
                                        16,
                                        Grass,
                                        true,
                                        modifier =
                                            Modifier.padding(6.dp)
                                                .background(Ink.copy(alpha = .9f), Soft)
                                                .padding(horizontal = 9.dp, vertical = 4.dp),
                                    )
                                if (row == "continue")
                                    last(t)?.let { p ->
                                        Box(
                                            Modifier.align(Alignment.BottomStart)
                                                .fillMaxWidth(
                                                    (p.position.toFloat() / p.duration).coerceIn(
                                                        0f,
                                                        1f,
                                                    )
                                                )
                                                .height(4.dp)
                                                .background(Grass)
                                        )
                                    }
                            }
                            // Read focus in the draw phase. Navigation does not recompose the
                            // tile, restart an image request or remeasure its title.
                            BasicText(
                                t.name +
                                    if (!posters && row != "continue")
                                        "  ·  " + (if (row == "recent") t.released else t.year)
                                    else "",
                                if (home) Modifier.height(38.dp) else Modifier,
                                style = TileText,
                                color = { if (on) Grass else White },
                                maxLines = if (posters) 3 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (posters) Label(t.year, 14, Quiet)
                            if (row == "continue")
                                history.latestFor(t)?.let { m ->
                                    val episodeLine =
                                        if (m.season != null && m.number != null)
                                            Episode(m.season, m.number).label(ru) + "\n"
                                        else ""
                                    Label(
                                        if (m.position == 0L) {
                                            val next = get("upnext_" + t.id)
                                            if (next.isEmpty()) tr("Просмотрено", "Watched")
                                            else nextEpisodeLabel(next, ru)
                                        } else
                                            episodeLine +
                                                tr("Продолжить · ", "Resume · ") +
                                                clock(m.position),
                                        13,
                                        Quiet,
                                        lines = 2,
                                    )
                                }
                        }
                    }
                }
            }
        }
    }
