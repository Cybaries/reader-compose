package reader

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

private data class Reading(val manga: String, val chapters: List<Chapter>, val index: Int)

// "last:<series>" holds the last chapter opened; "<chapter>" holds the page reached.
private fun progress(context: Context) = context.getSharedPreferences("progress", Context.MODE_PRIVATE)

@Composable
fun App() {
    val context = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(context) else darkColorScheme()
    var series by remember { mutableStateOf<Manga?>(null) }
    var reading by remember { mutableStateOf<Reading?>(null) }
    MaterialTheme(colorScheme = colors) {
        // Screens stack, so lists keep their scroll position when you go back.
        Box {
            Home { series = it }
            series?.let { manga ->
                BackHandler { series = null }
                key(manga.id) {
                    Series(manga, reading != null, { series = null }) { list, i -> reading = Reading(manga.id, list, i) }
                }
            }
            reading?.let { open ->
                BackHandler { reading = null }
                key(open.chapters[open.index].id) { Reader(open) { reading = open.copy(index = it) } }
            }
        }
    }
}

/** Runs a request and shows a spinner, the result, or a retry button. */
@Composable
private fun <T> Load(key: Any, request: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(key) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(key, attempt) {
        result = null
        result = try {
            Result.success(request())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    val current = result
    when {
        current == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        current.isSuccess -> content(current.getOrThrow())
        else -> Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("Couldn’t load. Check your connection.")
            Button({ attempt++ }) { Text("Retry") }
        }
    }
}

private fun follows(context: Context) = context.getSharedPreferences("follows", Context.MODE_PRIVATE)

private fun saved(context: Context) = follows(context).all.map { (id, value) ->
    val o = JSONObject(value as String)
    Manga(id, o.getString("title"), o.optString("cover").ifEmpty { null }, o.optString("about"), o.optString("info"))
}

@Composable
private fun Home(open: (Manga) -> Unit) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(2) }
    var query by remember { mutableStateOf("") }
    val tabs = listOf("Library" to Icons.Default.Favorite, "Updates" to Icons.Default.Refresh,
        "Browse" to Icons.Default.Search)
    Scaffold(bottomBar = {
        NavigationBar {
            tabs.forEachIndexed { i, (label, icon) ->
                NavigationBarItem(tab == i, { tab = i; query = "" }, { Icon(icon, null) }, label = { Text(label) })
            }
        }
    }) { padding ->
        Column(Modifier.padding(padding)) {
            Text(tabs[tab].first, Modifier.padding(16.dp), style = MaterialTheme.typography.headlineMedium)
            if (tab == 2) OutlinedTextField(query, { query = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                placeholder = { Text("Search titles") }, shape = RoundedCornerShape(28.dp))
            val library = saved(context)
            when {
                tab == 0 && library.isEmpty() -> Text("Add series from their page.", Modifier.padding(16.dp))
                tab == 0 -> Grid(library, open)
                tab == 1 && library.isEmpty() -> Text("Updates appear for series in your library.", Modifier.padding(16.dp))
                else -> {
                    val filter = when {
                        tab == 1 -> "limit=100&order[latestUploadedChapter]=desc" +
                            library.take(100).joinToString("") { "&ids[]=" + it.id }
                        query.isBlank() -> "limit=30&order[latestUploadedChapter]=desc"
                        else -> "limit=30&order[relevance]=desc&title=" + Uri.encode(query.trim())
                    }
                    Load(filter, { delay(400); Api.manga(filter) }) { Grid(it, open) }
                }
            }
        }
    }
}

@Composable
private fun Grid(list: List<Manga>, open: (Manga) -> Unit) {
    if (list.isEmpty()) Text("No matches.", Modifier.padding(16.dp))
    LazyVerticalGrid(GridCells.Adaptive(110.dp), contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(list, key = { it.id }) { manga ->
            Box(Modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).clickable { open(manga) }) {
                AsyncImage(manga.cover, manga.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Text(manga.title, Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .85f))))
                    .padding(start = 6.dp, end = 6.dp, top = 24.dp, bottom = 6.dp),
                    color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun Series(manga: Manga, isReading: Boolean, back: () -> Unit, read: (List<Chapter>, Int) -> Unit) {
    val context = LocalContext.current
    var followed by remember { mutableStateOf(follows(context).contains(manga.id)) }
    var expanded by remember { mutableStateOf(false) }
    // Read again each time the reader opens or closes.
    val seen = remember(isReading) { progress(context).all.keys.toSet() }
    val last = remember(isReading) { progress(context).getString("last:" + manga.id, null) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.systemBarsPadding()) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Load(manga.id, { Api.chapters(manga.id) }) { chapters ->
                LazyColumn {
                    item {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                AsyncImage(manga.cover, null, Modifier.width(120.dp).aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                                Column {
                                    Text(manga.title, style = MaterialTheme.typography.titleLarge)
                                    Text(manga.info, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            FilledTonalButton({
                                val editor = follows(context).edit()
                                if (followed) editor.remove(manga.id)
                                else editor.putString(manga.id, JSONObject().put("title", manga.title)
                                    .put("cover", manga.cover).put("about", manga.about)
                                    .put("info", manga.info).toString())
                                editor.apply()
                                followed = !followed
                            }) { Text(if (followed) "In library" else "Add to library") }
                            Text(manga.about, Modifier.clickable { expanded = !expanded },
                                maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                            if (chapters.isNotEmpty()) {
                                val resume = chapters.indexOfFirst { it.id == last }
                                Button({ read(chapters, if (resume < 0) chapters.lastIndex else resume) },
                                    Modifier.fillMaxWidth()) {
                                    Text(if (resume < 0) "Start reading" else "Continue " + chapters[resume].name)
                                }
                            }
                            Text("${chapters.size} chapters", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    items(chapters, key = { it.id }) {
                        ListItem({
                            Text(it.name, color = if (it.id in seen) Color.Gray else Color.Unspecified)
                        }, Modifier.clickable { read(chapters, chapters.indexOf(it)) },
                            supportingContent = { Text(it.detail) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Reader(reading: Reading, open: (Int) -> Unit) {
    val chapter = reading.chapters[reading.index]
    val progress = progress(LocalContext.current)
    val list = rememberLazyListState(progress.getInt(chapter.id, 0))
    LaunchedEffect(Unit) { progress.edit().putString("last:" + reading.manga, chapter.id).apply() }
    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        Load(chapter.id, { Api.pages(chapter.id) }) { pages ->
            LaunchedEffect(list) {
                snapshotFlow { list.firstVisibleItemIndex }
                    .collect { progress.edit().putInt(chapter.id, it).apply() }
            }
            LazyColumn(Modifier.fillMaxSize(), list) {
                items(pages) { Page(it) }
                // The list is newest first, so the next chapter is one index lower.
                if (reading.index > 0) item {
                    Button({ open(reading.index - 1) }, Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Next chapter")
                    }
                }
            }
        }
    }
}

@Composable
private fun Page(url: String) {
    var attempt by remember { mutableIntStateOf(0) }
    key(attempt) {
        SubcomposeAsyncImage(url, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth,
            loading = { Box(Modifier.fillMaxWidth().height(500.dp), Alignment.Center) { CircularProgressIndicator() } },
            error = {
                Box(Modifier.fillMaxWidth().height(300.dp), Alignment.Center) {
                    Button({ attempt++ }) { Text("Retry page") }
                }
            })
    }
}
