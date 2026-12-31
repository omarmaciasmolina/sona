package cat.sona.fp

import android.net.Uri
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** El mateix servei alimenta el mòbil i Android Auto */
class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val cache = mutableMapOf<String, List<MediaItem>>()
    private lateinit var session: MediaLibrarySession

    override fun onCreate() {
        super.onCreate()
        val audio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(audio, true).setHandleAudioBecomingNoisy(true).build()
        session = MediaLibrarySession.Builder(this, player, callback).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session.player.release()
        session.release()
        scope.cancel()
        super.onDestroy()
    }

    private fun item(id: String, title: String, artist: String, cover: String,
                     folder: Boolean, url: String? = null): MediaItem {
        val meta = MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setIsBrowsable(folder).setIsPlayable(!folder)
        if (cover.startsWith("https://")) meta.setArtworkUri(Uri.parse(cover))
        return MediaItem.Builder().setMediaId(id).setMediaMetadata(meta.build()).setUri(url).build()
    }

    private val root by lazy { item("root", "Sona FP", "", "", true) }
    private val known = linkedMapOf<String, Release>()
    private var loaded = false
    private val collator = Collator.getInstance(Locale("ca"))

    private fun merge(list: List<Release>) = list.forEach { known.putIfAbsent(it.id, it) }

    private val lock = Mutex()
    private val searched = mutableSetOf<String>()

    // El llistat es desa al mòbil i només es torna a demanar un cop al dia
    private suspend fun ensureLoaded(): Unit = lock.withLock {
        if (loaded) return@withLock
        val file = File(filesDir, "releases.tsv")
        if (System.currentTimeMillis() - file.lastModified() < 24 * 60 * 60 * 1000L) {
            merge(file.readLines().map { it.split('\t') }.filter { it.size == 4 }
                .map { Release(it[0], it[1], it[2], it[3]) })
        }
        if (known.isEmpty()) {
            merge(Fairplayer.releases())
            file.writeText(known.values.joinToString("\n") { r ->
                listOf(r.id, r.title, r.artist, r.cover).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
            })
        }
        loaded = true
    }

    private suspend fun all(): List<Release> {
        ensureLoaded()
        return known.values.sortedWith(compareBy(collator) { it.title })
    }

    private fun album(r: Release) = item(r.id, r.title, r.artist, r.cover, true)

    private fun name(r: Release) = r.artist.trim().ifEmpty { "Artista desconegut" }

    private suspend fun artists(): List<MediaItem> =
        all().groupBy { name(it).lowercase() }.map { (key, list) ->
            val count = if (list.size == 1) "1 disc" else "${list.size} discos"
            item("A:$key", name(list.first()), count, list.first().cover, true)
        }.sortedWith(compareBy(collator) { it.mediaMetadata.title.toString() })

    private fun letter(item: MediaItem): String {
        val c = Normalizer.normalize(item.mediaMetadata.title.toString(), Normalizer.Form.NFD)
            .first().uppercaseChar()
        return if (c in 'A'..'Z') c.toString() else "#"
    }

    // El cotxe navega per lletres (llistes curtes); el mòbil demana "artists" sencer
    private suspend fun children(id: String): List<MediaItem> = when {
        id == "root" -> artists().map { letter(it) }.distinct().sorted()
            .map { item("L:$it", it, "", "", true) } +
            item("webring", "Webring Faircamp", "", "", true)
        id == "webring" -> Webring.sites().map { album(it) }
        id.startsWith("W:") -> Webring.releases(id.removePrefix("W:")).map { album(it) }
        id == "artists" -> artists()
        id == "albums" -> all().map { album(it) }
        id.startsWith("L:") -> artists().filter { letter(it) == id.removePrefix("L:") }
        id.startsWith("A:") -> {
            val key = id.removePrefix("A:")
            fun own() = known.values.filter { name(it).lowercase() == key }
            ensureLoaded()
            // Completa la discografia amb la cerca i la pàgina de l'artista
            own().firstOrNull()?.takeIf { searched.add(key) }?.let { runCatching { merge(Fairplayer.search(name(it))) } }
            own().map { album(it) }
        }
        id.startsWith("S:") -> {
            all()
            merge(Fairplayer.search(id.removePrefix("S:")))
            emptyList<MediaItem>()
        }
        else -> cache[id] ?: (if (id.startsWith("https://")) Webring.tracks(id)
            else Fairplayer.tracks(id)).mapIndexed { i, t ->
            item("$id|$i", t.title, t.artist, t.cover, false, t.url)
        }.also { if (it.isNotEmpty()) cache[id] = it }
    }

    private val callback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                      params: LibraryParams?) =
            scope.future { LibraryResult.ofItem(root, params) }

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                   parentId: String, page: Int, pageSize: Int,
                                   params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            scope.future {
                try {
                    val list = children(parentId).drop(page * pageSize).take(pageSize)
                    LibraryResult.ofItemList(list, params)
                } catch (e: Exception) {
                    Log.e("Fairplayer", "No s'ha pogut carregar $parentId", e)
                    LibraryResult.ofError(SessionError.ERROR_IO)
                }
            }

        private suspend fun expand(id: String): List<MediaItem> =
            if ('|' in id) children(id.substringBeforeLast('|')).filter { it.mediaId == id }
            else children(id)

        // Afegir a la cua: una cançó o un disc sencer
        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: List<MediaItem>) =
            scope.future { mediaItems.flatMap { expand(it.mediaId) }.toMutableList() }

        // En triar una cançó, es posa a la cua tot el disc
        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) =
            scope.future {
                val id = mediaItems.first().mediaId
                val album = children(id.substringBeforeLast('|'))
                val index = album.indexOfFirst { it.mediaId == id }.coerceAtLeast(0)
                MediaSession.MediaItemsWithStartPosition(album, index, 0L)
            }
    }
}
