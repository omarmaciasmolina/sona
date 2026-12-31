package cat.sona.fp

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await

class MainActivity : ComponentActivity() {
    private lateinit var future: ListenableFuture<MediaBrowser>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        future = MediaBrowser.Builder(this, token).buildAsync()
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { App(future) } }
    }

    override fun onDestroy() {
        MediaBrowser.releaseFuture(future)
        super.onDestroy()
    }
}

private val MediaItem.title get() = mediaMetadata.title?.toString().orEmpty()
private val MediaItem.subtitle get() = mediaMetadata.artist?.toString().orEmpty()

@Composable
private fun App(future: ListenableFuture<MediaBrowser>) {
    var browser by remember { mutableStateOf<MediaBrowser?>(null) }
    var artists by remember { mutableStateOf(emptyList<MediaItem>()) }
    var albums by remember { mutableStateOf(emptyList<MediaItem>()) }
    var children by remember { mutableStateOf(emptyList<MediaItem>()) }
    var artist by remember { mutableStateOf<MediaItem?>(null) }
    var album by remember { mutableStateOf<MediaItem?>(null) }
    var query by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Carregant…") }
    var retry by remember { mutableIntStateOf(0) }
    val grid = rememberLazyGridState()

    suspend fun load(id: String): List<MediaItem> {
        val result = browser!!.getChildren(id, 0, Int.MAX_VALUE, null).await()
        message = if (result.resultCode == LibraryResult.RESULT_SUCCESS) ""
            else "No s'ha pogut carregar. Toca per tornar-ho a provar."
        return result.value.orEmpty()
    }

    LaunchedEffect(Unit) { browser = future.await() }
    val folder = (album ?: artist)?.mediaId
    LaunchedEffect(browser, folder, retry, web) {
        if (browser == null) return@LaunchedEffect
        children = emptyList()
        message = "Carregant…"
        if (folder != null) children = load(folder)
        else {
            artists = load(if (web) "webring" else "artists")
            albums = if (web) emptyList() else load("albums")
        }
    }
    // Cerca també a Fairplayer, un cop s'ha deixat d'escriure
    LaunchedEffect(query) {
        val q = query?.trim().orEmpty()
        if (web || q.length < 2 || browser == null) return@LaunchedEffect
        delay(600)
        load("S:$q")
        artists = load("artists"); albums = load("albums")
    }

    fun back() {
        if (queue) queue = false
        else if (album != null) album = null
        else if (artist != null) artist = null
        else query = null
    }
    val canBack = queue || album != null || artist != null || query != null
    BackHandler(canBack) { back() }

    fun play(item: MediaItem) { browser?.run { setMediaItem(item); prepare(); play() } }
    fun add(item: MediaItem, next: Boolean) {
        browser?.run {
            if (next && mediaItemCount > 0) addMediaItem(currentMediaItemIndex + 1, item) else addMediaItem(item)
            prepare()
        }
    }
    val open: (MediaItem) -> Unit = { if (it.mediaId.startsWith("A:") || it.mediaId.startsWith("W:")) artist = it else album = it }

    Scaffold(bottomBar = { browser?.let { PlayerBar(it) { queue = !queue } } }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (canBack) TextButton({ back() }) { Text("Enrere") }
                val q = query
                val top = folder == null && !queue
                if (q != null && top) OutlinedTextField(q, { query = it }, Modifier.weight(1f),
                    singleLine = true, placeholder = { Text("Artista o disc") })
                else Text(if (queue) "Cua" else (album ?: artist)?.title ?: "${if (web) "Webs" else "Artistes"} (${artists.size})",
                    Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                if (q == null && top) IconButton({ query = "" }) {
                    Icon(painterResource(android.R.drawable.ic_menu_search), "Cerca")
                }
            }
            if (folder == null && !queue && query == null) Row(Modifier.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to "Fairplayer", true to "Webring").forEach { (value, label) ->
                    FilterChip(web == value, { if (web != value) { artists = emptyList(); albums = emptyList(); web = value } },
                        { Text(label) })
                }
            }
            val current = album
            if (queue) browser?.let { Queue(it) }
            else {
                if (message.isNotEmpty()) TextButton({ retry++ }) { Text(message) }
                if (current != null) LazyColumn {
                    item {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Cover(current, Modifier.size(220.dp))
                            Text(current.subtitle)
                            Row {
                                TextButton({ children.firstOrNull()?.let(::play) }) { Text("Reprodueix") }
                                TextButton({ add(current, false) }) { Text("Afegeix a la cua") }
                            }
                        }
                    }
                    items(children.size) { i -> Track(children[i], ::play, ::add) }
                } else {
                    val text = query?.trim().orEmpty()
                    val shown = when {
                        artist != null -> children
                        query == null -> artists
                        text.length < 2 -> emptyList()
                        else -> (artists + albums).filter { it.title.contains(text, true) || it.subtitle.contains(text, true) }
                    }
                    LazyVerticalGrid(GridCells.Adaptive(140.dp),
                        state = if (folder == null && query == null) grid else rememberLazyGridState(),
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(shown, key = { it.mediaId }) { item ->
                            Column(Modifier.clickable { open(item) }) {
                                Cover(item, Modifier.fillMaxWidth().aspectRatio(1f))
                                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(item.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Cover(item: MediaItem, modifier: Modifier) {
    AsyncImage(item.mediaMetadata.artworkUri, null, modifier.clip(MaterialTheme.shapes.medium),
        contentScale = ContentScale.Crop,
        placeholder = painterResource(android.R.drawable.ic_media_play),
        error = painterResource(android.R.drawable.ic_media_play))
}

@Composable
private fun Track(item: MediaItem, play: (MediaItem) -> Unit, add: (MediaItem, Boolean) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(item.title) },
        supportingContent = { Text(item.subtitle) },
        modifier = Modifier.clickable { play(item) },
        trailingContent = {
            Box {
                TextButton({ menu = true }) { Text("⋮") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Reprodueix a continuació") }, { add(item, true); menu = false })
                    DropdownMenuItem({ Text("Afegeix a la cua") }, { add(item, false); menu = false })
                }
            }
        }
    )
}

@Composable
private fun Queue(player: Player) {
    var items by remember { mutableStateOf(emptyList<MediaItem>()) }
    var current by remember { mutableIntStateOf(0) }
    LaunchedEffect(player) {
        while (true) {
            items = List(player.mediaItemCount) { player.getMediaItemAt(it) }
            current = player.currentMediaItemIndex
            delay(300)
        }
    }
    TextButton({ player.clearMediaItems() }) { Text("Buida la cua") }
    LazyColumn {
        items(items.size) { i ->
            ListItem(
                headlineContent = { Text((if (i == current) "▶ " else "") + items[i].title) },
                supportingContent = { Text(items[i].subtitle) },
                modifier = Modifier.clickable { player.seekToDefaultPosition(i); player.prepare(); player.play() },
                trailingContent = {
                    Row {
                        TextButton({ player.moveMediaItem(i, i - 1) }, enabled = i > 0) { Text("▲") }
                        TextButton({ player.moveMediaItem(i, i + 1) }, enabled = i < items.lastIndex) { Text("▼") }
                        TextButton({ player.removeMediaItem(i) }) { Text("✕") }
                    }
                }
            )
        }
    }
}

@Composable
private fun PlayerBar(player: Player, toggleQueue: () -> Unit) {
    var item by remember { mutableStateOf<MediaItem?>(null) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) {
        while (true) {
            item = player.currentMediaItem
            playing = player.isPlaying
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            delay(500)
        }
    }
    Surface(tonalElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                item?.let { Cover(it, Modifier.size(48.dp)) }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(item?.title ?: "Res en reproducció", maxLines = 1)
                    Text(player.playerError?.errorCodeName ?: item?.subtitle.orEmpty(), maxLines = 1,
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(toggleQueue) { Text("Cua") }
            }
            Slider(
                value = drag ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { player.seekTo((it * duration).toLong()) }; drag = null },
                enabled = duration > 0
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton({ player.seekToPrevious() }) {
                    Icon(painterResource(android.R.drawable.ic_media_previous), "Anterior")
                }
                IconButton({ if (player.isPlaying) player.pause() else { player.prepare(); player.play() } }) {
                    Icon(painterResource(if (playing) android.R.drawable.ic_media_pause
                        else android.R.drawable.ic_media_play), "Reprodueix o pausa")
                }
                IconButton({ player.seekToNext() }) {
                    Icon(painterResource(android.R.drawable.ic_media_next), "Següent")
                }
            }
        }
    }
}
