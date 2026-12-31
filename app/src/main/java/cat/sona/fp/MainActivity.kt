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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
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
    var folder by remember { mutableStateOf("root") }
    var list by remember { mutableStateOf(emptyList<MediaItem>()) }
    var message by remember { mutableStateOf("Carregant…") }
    var playing by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { browser = future.await() }
    DisposableEffect(browser) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing = player.mediaMetadata.title?.toString().orEmpty()
                isPlaying = player.isPlaying
            }
            override fun onPlayerError(error: PlaybackException) {
                message = "Error de reproducció: ${error.errorCodeName}"
            }
        }
        browser?.addListener(listener)
        onDispose { browser?.removeListener(listener) }
    }
    LaunchedEffect(browser, folder, retry) {
        val b = browser ?: return@LaunchedEffect
        list = emptyList()
        message = "Carregant…"
        val result = b.getChildren(folder, 0, 500, null).await()
        list = result.value.orEmpty()
        message = if (result.resultCode != LibraryResult.RESULT_SUCCESS) "No s'ha pogut carregar"
            else if (list.isEmpty()) "No hi ha res" else ""
    }
    BackHandler(folder != "root") { folder = "root" }

    Scaffold(bottomBar = {
        if (playing.isNotEmpty()) BottomAppBar {
            Text(playing, Modifier.weight(1f).padding(start = 8.dp), maxLines = 1)
            TextButton({ browser?.let { if (it.isPlaying) it.pause() else it.play() } }) {
                Text(if (isPlaying) "Pausa" else "Reprodueix")
            }
        }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (message.isNotEmpty()) TextButton({ retry++ }) { Text(message) }
            LazyColumn {
                items(list, key = { it.mediaId }) { item ->
                    ListItem(
                        headlineContent = { Text(item.mediaMetadata.title.toString()) },
                        supportingContent = { Text(item.mediaMetadata.artist?.toString().orEmpty()) },
                        modifier = Modifier.clickable {
                            if (item.mediaMetadata.isBrowsable == true) folder = item.mediaId
                            else browser?.run { setMediaItem(item); prepare(); play() }
                        }
                    )
                }
            }
        }
    }
}
