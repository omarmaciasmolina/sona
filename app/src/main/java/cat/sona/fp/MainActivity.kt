package cat.sona.fp

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.delay
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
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

@Composable
private fun App(future: ListenableFuture<MediaBrowser>) {
    var browser by remember { mutableStateOf<MediaBrowser?>(null) }
    var artists by remember { mutableStateOf(emptyList<MediaItem>()) }
    var albums by remember { mutableStateOf(emptyList<MediaItem>()) }
    var children by remember { mutableStateOf(emptyList<MediaItem>()) }
    var artist by remember { mutableStateOf<MediaItem?>(null) }
    var album by remember { mutableStateOf<MediaItem?>(null) }
    var query by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("Carregant…") }
    var retry by remember { mutableIntStateOf(0) }
    val mainList = rememberLazyListState()

    LaunchedEffect(Unit) { browser = future.await() }

    val folder = (album ?: artist)?.mediaId
    LaunchedEffect(browser, folder, retry) {
        val b = browser ?: return@LaunchedEffect
        children = emptyList()
        message = "Carregant…"
        suspend fun load(id: String): List<MediaItem> {
            val result = b.getChildren(id, 0, Int.MAX_VALUE, null).await()
            message = if (result.resultCode == LibraryResult.RESULT_SUCCESS) ""
                else "No s'ha pogut carregar. Toca per tornar-ho a provar."
            return result.value.orEmpty()
        }
        if (folder != null) children = load(folder)
        else {
            artists = load("artists")
            albums = load("albums")
        }
    }

    fun back() {
        if (album != null) album = null
        else if (artist != null) artist = null
        else query = null
    }
    BackHandler(album != null || artist != null || query != null) { back() }

    Scaffold(bottomBar = { browser?.let { PlayerBar(it) } }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (folder != null || query != null) TextButton({ back() }) { Text("Enrere") }
                val q = query
                if (q != null && folder == null) OutlinedTextField(q, { query = it }, Modifier.weight(1f),
                    singleLine = true, placeholder = { Text("Artista o disc") })
                else Text((album ?: artist)?.mediaMetadata?.title?.toString() ?: "Artistes",
                    Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                if (q == null && folder == null) IconButton({ query = "" }) {
                    Icon(painterResource(android.R.drawable.ic_menu_search), "Cerca")
                }
            }
            if (message.isNotEmpty()) TextButton({ retry++ }) { Text(message) }

            val open: (MediaItem) -> Unit = { item ->
                when {
                    item.mediaId.startsWith("A:") -> artist = item
                    item.mediaMetadata.isBrowsable == true -> album = item
                    else -> browser?.run { setMediaItem(item); prepare(); play() }
                }
            }
            val text = query?.trim().orEmpty()
            fun matches(item: MediaItem) = item.mediaMetadata.title.toString().contains(text, true)
            if (folder != null) key(folder) {
                LazyColumn { items(children, key = { it.mediaId }) { Entry(it, open) } }
            } else if (query != null) LazyColumn {
                if (text.length >= 2) {
                    items(artists.filter(::matches), key = { it.mediaId }) { Entry(it, open) }
                    items(albums.filter(::matches), key = { it.mediaId }) { Entry(it, open) }
                }
            } else LazyColumn(state = mainList) {
                items(artists, key = { it.mediaId }) { Entry(it, open) }
            }
        }
    }
}

@Composable
private fun Entry(item: MediaItem, open: (MediaItem) -> Unit) {
    ListItem(
        headlineContent = { Text(item.mediaMetadata.title.toString()) },
        supportingContent = { Text(item.mediaMetadata.artist?.toString().orEmpty()) },
        modifier = Modifier.clickable { open(item) }
    )
}

@Composable
private fun PlayerBar(player: Player) {
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf("") }

    // Consulta l'estat dos cops per segon
    LaunchedEffect(player) {
        while (true) {
            title = player.mediaMetadata.title?.toString().orEmpty()
            artist = player.mediaMetadata.artist?.toString().orEmpty()
            playing = player.isPlaying
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0L)
            error = player.playerError?.errorCodeName.orEmpty()
            delay(500)
        }
    }

    Surface(tonalElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title.ifEmpty { "Res en reproducció" }, maxLines = 1)
            Text(error.ifEmpty { artist }, maxLines = 1, style = MaterialTheme.typography.bodySmall)
            Slider(
                value = drag ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { player.seekTo((it * duration).toLong()) }; drag = null },
                enabled = duration > 0
            )
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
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
