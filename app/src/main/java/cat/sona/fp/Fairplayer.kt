package cat.sona.fp

import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

data class Release(val id: String, val title: String, val artist: String, val cover: String)
data class Track(val title: String, val artist: String, val url: String, val cover: String)

/** L'única font de dades. Si fairplayer.band canvia l'HTML, només cal tocar aquest fitxer. */
object Fairplayer {
    private const val ROOT = "https://fairplayer.band"

    private suspend fun get(url: String) = withContext(Dispatchers.IO) {
        Jsoup.connect(url).userAgent("SonaFP/0.1").timeout(15_000).maxBodySize(0).get()
    }

    private fun domain(host: String?) = host.orEmpty().lowercase().removePrefix("www.")

    /** Catàlegs Faircamp verificats: domini -> adreça base */
    private suspend fun catalogs(): Map<String, String> =
        get("$ROOT/hub/").select("a[href]")
            .filter { a ->
                a.text().contains("faircamp", true) &&
                    a.select(".bg-success, [title^=verif], [title^=Verif]").isNotEmpty()
            }
            .associate { domain(Uri.parse(it.absUrl("href")).host) to it.absUrl("href") }

    suspend fun releases(): List<Release> {
        val verified = catalogs()
        val list = get("$ROOT/player/all/releases").select("a[hx-get*=/player/release/]").mapNotNull { a ->
            val id = Uri.decode(a.attr("hx-get").substringAfter("/player/release/").substringBefore('?').trim('/'))
            if (domain(id.substringAfter('@').substringBefore(':')) !in verified) return@mapNotNull null
            val p = a.select("p")
            val title = p.firstOrNull { it.hasAttr("title") }?.attr("title") ?: p.firstOrNull()?.text()
            Release(id, title ?: return@mapNotNull null, p.getOrNull(1)?.text().orEmpty(),
                a.selectFirst("img")?.absUrl("src").orEmpty())
        }.distinctBy { it.id }
        Log.i("Fairplayer", "${verified.size} catàlegs, ${list.size} llançaments")
        check(list.isNotEmpty()) { "Cap llançament: potser ha canviat el format de la pàgina" }
        return list
    }

    suspend fun tracks(releaseId: String): List<Track> {
        val songs = get("$ROOT/player/release/${Uri.encode(releaseId, "@:")}").select("div.song")
        // La pàgina original del disc sol tenir les adreces d'àudio més actualitzades
        val fresh = runCatching { pageAudio(releaseId) }.getOrDefault(emptyMap())
        return songs.map {
            val title = it.attr("data-title")
            Track(title, it.attr("data-artist"),
                fresh[title.trim().lowercase()] ?: it.absUrl("data-url"), it.absUrl("data-image"))
        }.filter { it.url.startsWith("https://") }
    }

    private suspend fun pageAudio(releaseId: String): Map<String, String> {
        val slug = releaseId.substringBefore('@')
        val site = releaseId.substringAfter('@')
        var base = catalogs()[domain(site.substringBefore(':'))]?.trimEnd('/') ?: return emptyMap()
        val sub = site.substringAfter(':', "").trim('/')
        if (sub.isNotEmpty() && !base.endsWith("/$sub")) base += "/$sub"
        val page = get("$base/${Uri.encode(slug)}/")
        return page.select("a.title").zip(page.select("audio")).mapNotNull { (a, audio) ->
            val sources = audio.select("source[src]")
            val best = sources.firstOrNull { ".opus" in it.attr("src") } ?: sources.firstOrNull()
            best?.let { a.text().trim().lowercase() to it.absUrl("src") }
        }.toMap()
    }
}
