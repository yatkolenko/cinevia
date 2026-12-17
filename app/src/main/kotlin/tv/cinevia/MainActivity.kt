package tv.cinevia

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import tv.cinevia.core.*

val Ink = Color(0xFF0A0C10)
val Grass = Color(0xFFC5F86F)
val Quiet = Color(0xFFBBBFCA)
val Panel = Color(0xFF24262D)
val White = Color.White
val Clear = Color.Transparent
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
    val color by
        animateColorAsState(if (focused) Grass else if (selected) White else Panel, label = "focus")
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
        keyboardActions = KeyboardActions(onDone = { done() }),
        decorationBox = { inner ->
            if (value.isEmpty()) Label(hint, 18, Quiet)
            inner()
        },
    )
}

@Composable
fun Cover(t: Title, hero: Boolean, modifier: Modifier) {
    val model =
        t.demo?.let { covers[it] }
            ?: if (hero) t.background ?: t.poster else t.poster ?: t.background
    AsyncImage(
        model,
        null,
        LocalCovers.current,
        modifier,
        fallback = painterResource(R.drawable.icon),
        error = painterResource(R.drawable.icon),
        contentScale = ContentScale.Crop,
    )
}

@Composable
fun Backdrop(t: Title, full: Boolean = false) {
    Box(Modifier.fillMaxWidth().height(if (full) 540.dp else 370.dp)) {
        Cover(t, true, Modifier.fillMaxHeight().fillMaxWidth(.77f).align(Alignment.TopEnd))
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0f to Ink,
                        .25f to Ink,
                        .48f to Ink.copy(alpha = .74f),
                        .76f to Clear,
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
        key(page) {
            when (page) {
                Page.HOME,
                Page.SEARCH,
                Page.SAVED -> state.SaveableStateProvider(page.name) { Browse(vm) }
                Page.DETAIL -> title?.let { Detail(vm, it) }
                Page.SETTINGS -> Settings(vm)
                Page.VERSIONS -> Versions(vm)
                Page.PLAYER -> play?.let { key(it.key) { Watch(vm, it) } }
                else -> Message(vm)
            }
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
                    tr("Настройки", "Settings"),
                )
            listOf(
                    Page.HOME to Icons.Default.Home,
                    Page.SEARCH to Icons.Default.Search,
                    Page.SAVED to Icons.Default.Favorite,
                    Page.SETTINGS to Icons.Default.Settings,
                )
                .forEachIndexed { i, (dest, icon) ->
                    if (i == 3) Spacer(Modifier.weight(1f))
                    var on by remember { mutableStateOf(false) }
                    val request = remember { FocusRequester() }
                    LaunchedEffect(Unit) {
                        if (focus == "saved" && dest == Page.SAVED) request.requestFocus()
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

@Composable
private fun Browse(vm: Cinema) =
    with(vm) {
        val continueWatching =
            history
                .filter { it.position > 0 }
                .distinctBy { it.titleId }
                .mapNotNull { h -> saved.find { it.id == h.titleId }?.let(::restore) }
        val fav = saved.filter { it.favorite }.map(::restore)
        val scroll = rememberScrollState()
        LaunchedEffect(focus) {
            if (focus in listOf("play", "more", "editions")) scroll.animateScrollTo(0)
        }
        val feature = picked ?: movies.firstOrNull() ?: shows.firstOrNull()
        if (page == Page.HOME && feature != null)
            Box(Modifier.graphicsLayer { alpha = (1f - scroll.value / 480f).coerceIn(0f, 1f) }) {
                Backdrop(feature)
            }
        Row(Modifier.fillMaxSize()) {
            Rail(vm)
            Column(
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(scroll)
                    .padding(start = 24.dp, top = 32.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(17.dp),
            ) {
                when (page) {
                    Page.HOME ->
                        if (feature != null) {
                            Column(
                                Modifier.heightIn(min = 250.dp).width(525.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Label("cinevia", 21, Grass, true)
                                    Label(
                                        if (feature.demo != null) tr("Короткий метр", "Short films")
                                        else "Cinemeta",
                                        14,
                                        Quiet,
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                Label(
                                    feature.name,
                                    if (feature.name.length > 21) 31 else 43,
                                    White,
                                    true,
                                    2,
                                )
                                Spacer(Modifier.height(6.dp))
                                Label(info(feature), 15, Quiet)
                                if (feature.description.isNotBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Label(
                                        feature.description,
                                        16,
                                        White,
                                        false,
                                        2,
                                        Modifier.width(435.dp),
                                    )
                                }
                                Spacer(Modifier.height(20.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Action(
                                        playText(feature),
                                        icon = Icons.Default.PlayArrow,
                                        first = focus == "play",
                                        onFocus = { focus = "play" },
                                    ) {
                                        details(feature, true)
                                    }
                                    Action(
                                        tr("Версии", "Versions"),
                                        first = focus == "editions",
                                        onFocus = { focus = "editions" },
                                    ) {
                                        details(feature, choose = true)
                                    }
                                    Action(
                                        tr("О фильме", "Details").takeUnless { feature.series }
                                            ?: tr("О сериале", "Details"),
                                        first = focus == "more",
                                        onFocus = { focus = "more" },
                                    ) {
                                        details(feature)
                                    }
                                }
                            }
                            Shelf(
                                vm,
                                "continue",
                                tr("Продолжить", "Continue watching"),
                                continueWatching,
                            )
                            Shelf(vm, "fav", tr("Избранное", "Favorites"), fav)
                        } else if (loading) Label(tr("Загрузка…", "Loading…"), 22)
                    Page.SEARCH -> Search(vm)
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
                if (page != Page.SAVED) {
                    if (warning.isNotBlank()) {
                        Label(warning, 16, Grass)
                        Action(
                            tr("Повторить", "Retry"),
                            first = feature == null && page == Page.HOME,
                        ) {
                            reload()
                        }
                    }
                    if (page == Page.SEARCH && !loading && feature == null && warning.isEmpty())
                        Label(tr("Ничего не найдено", "No matches"), 20, Quiet)
                    Shelf(vm, "movie", tr("Фильмы", "Movies"), movies)
                    Shelf(vm, "series", tr("Сериалы", "Series"), shows)
                }
            }
        }
    }

private fun Cinema.playText(t: Title) =
    if (last(t) != null) tr("Продолжить", "Resume") else tr("Смотреть", "Play")

private fun info(t: Title) =
    listOf(
            t.year,
            t.duration,
            t.genre,
            t.rating.takeIf { it.isNotBlank() }?.let { "IMDb " + it }.orEmpty(),
        )
        .filter { it.isNotBlank() }
        .joinToString("   ·   ")

@Composable
private fun Search(vm: Cinema) =
    with(vm) {
        val value by query.collectAsState()
        val intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tr("ru-RU", "en-US"))
                .putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
        val voice =
            rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                result ->
                result.data
                    ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                    ?.firstOrNull()
                    ?.let { query.value = it }
            }
        Label(tr("Поиск", "Search"), 32, White, true)
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Field(
                value,
                tr("Фильм или сериал", "Movie or series"),
                focus == "query",
                Modifier.width(480.dp),
                { query.value = it.take(180) },
            ) {}
            if (intent.resolveActivity(LocalContext.current.packageManager) != null)
                Action(tr("Голосом", "Voice")) { voice.launch(intent) }
            if (loading) Label(tr("Ищем…", "Searching…"), 15, Quiet)
        }
    }

@Composable
private fun Shelf(vm: Cinema, row: String, name: String, items: List<Title>) =
    with(vm) {
        if (items.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (name.isNotEmpty()) Label(name, 20, White, true)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items.take(40).forEach { t ->
                        key(t.id) {
                            val id = row + "_" + t.id
                            val request = remember { FocusRequester() }
                            var on by remember { mutableStateOf(false) }
                            LaunchedEffect(Unit) { if (focus == id) request.requestFocus() }
                            Column(
                                Modifier.width(195.dp)
                                    .focusRequester(request)
                                    .onFocusChanged {
                                        on = it.isFocused
                                        if (on) {
                                            focus = id
                                            picked = t
                                        }
                                    }
                                    .clickable { details(t) },
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(107.dp)
                                        .clip(Soft)
                                        .background(Panel)
                                        .border(3.dp, if (on) Grass else Clear, Soft)
                                ) {
                                    Cover(
                                        t,
                                        t.demo != null || t.background != null,
                                        Modifier.fillMaxSize(),
                                    )
                                    if (row == "continue")
                                        last(t)?.let { p ->
                                            Box(
                                                Modifier.align(Alignment.BottomStart)
                                                    .fillMaxWidth(
                                                        (p.position.toFloat() / p.duration)
                                                            .coerceIn(0f, 1f)
                                                    )
                                                    .height(4.dp)
                                                    .background(Grass)
                                            )
                                        }
                                }
                                Label(
                                    t.name + if (t.demo == null) "  ·  " + t.year else "",
                                    15,
                                    if (on) Grass else White,
                                    true,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
