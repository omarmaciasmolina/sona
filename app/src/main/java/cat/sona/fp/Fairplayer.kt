package cat.sona.fp

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

data class Release(val id: String, val title: String, val artist: String, val cover: String)
data class Track(val title: String, val artist: String, val url: String, val cover: String)

/** L'única font de dades. Si fairplayer.band canvia l'HTML, només cal tocar aquest fitxer. */
object Fairplayer {
    private const val ROOT = "https://fairplayer.band"

    private suspend fun get(url: String) = withContext(Dispatchers.IO) {
        Jsoup.connect(url).userAgent("SonaFP/0.1").timeout(15_000).maxBodySize(0).get()
    }

    private fun domain(host: String?) = host.orEmpty().lowercase().removePrefix("www.")

    private var hub: Map<String, String>? = null

    /** Adreces dels Faircamp del hub (només per refrescar l'àudio, no filtren res) */
    private suspend fun catalogs(): Map<String, String> = hub ?: get("$ROOT/hub/").select("a[href]")
        .filter { it.text().contains("faircamp", true) }
        .associate { domain(Uri.parse(it.absUrl("href")).host) to it.absUrl("href") }
        .also { hub = it }

    private fun releaseId(url: String) =
        Uri.decode(url.substringAfter("/player/release/", "").substringBefore('?').trim('/'))

    private fun cards(doc: Document) = doc.select("a[hx-get*=/player/release/]").mapNotNull { a ->
        val p = a.select("p")
        val title = p.firstOrNull { it.hasAttr("title") }?.attr("title") ?: p.firstOrNull()?.text()
        title?.let {
            Release(releaseId(a.attr("hx-get")), it, p.getOrNull(1)?.text().orEmpty(),
                a.selectFirst("img")?.absUrl("src").orEmpty())
        }
    }

    /** El llistat general, seguint les pàgines següents si n'hi ha */
    suspend fun releases(): List<Release> {
        val pending = mutableListOf("$ROOT/player/all/releases")
        val seen = mutableSetOf<String>()
        val found = mutableListOf<Release>()
        while (pending.isNotEmpty() && seen.size < 60) {
            val url = pending.removeAt(0)
            if (!seen.add(url)) continue
            val doc = get(url)
            found += cards(doc)
            pending += doc.select("[hx-get*=/player/all/]").map { it.absUrl("hx-get") }
                .filter { "/player/all/releases" in it }
        }
        check(found.isNotEmpty()) { "Cap llançament: potser ha canviat el format de la pàgina" }
        return found.distinctBy { it.id }
    }

    /** La cerca de Fairplayer pot trobar discos que no surten al llistat general */
    suspend fun search(query: String): List<Release> {
        val body = withContext(Dispatchers.IO) {
            Jsoup.connect("$ROOT/search/").data("q", query).header("Accept", "application/json")
                .userAgent("SonaFP/0.1").ignoreContentType(true).maxBodySize(0).execute().body()
        }
        val items = JSONObject(body).getJSONArray("items")
        val found = mutableListOf<Release>()
        var artistPages = 0
        for (i in 0 until items.length()) {
            val o = items.getJSONObject(i)
            val id = releaseId(o.optString("url"))
            if (o.optString("type") == "album" && id.isNotEmpty()) {
                val cover = o.optJSONObject("images")?.optJSONObject("default")?.optString("src").orEmpty()
                found += Release(id, o.optString("name"), o.optString("artist"),
                    if (cover.startsWith("/")) ROOT + cover else cover)
            } else if (o.optString("type") == "artist" && o.optString("uid").isNotEmpty() && artistPages++ < 5) {
                runCatching { found += cards(get("$ROOT/player/artist/${Uri.encode(o.optString("uid"), "@:")}")) }
            }
        }
        return found.distinctBy { it.id }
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
        var base = catalogs()[domain(site.substringBefore(':'))]?.trimEnd('/') ?: "https://${site.substringBefore(':')}"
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
