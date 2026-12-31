package cat.sona.fp

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/** Segona font: els webs Faircamp del webring. Només es visita un web quan l'obres. */
object Webring {
    private const val DIRECTORY = "https://faircamp.webr.ing/directory.json"
    private suspend fun get(url: String, xml: Boolean = false) = withContext(Dispatchers.IO) {
        val c = Jsoup.connect(url).userAgent("SonaFP/0.1 (personal)").timeout(15_000).maxBodySize(0)
        if (xml) c.ignoreContentType(true).parser(Parser.xmlParser())
        c.get()
    }

    /** directory.json: { "domini/camí": { title, description, artists: [] } } */
    suspend fun sites(): List<Release> {
        val body = withContext(Dispatchers.IO) {
            Jsoup.connect(DIRECTORY).userAgent("SonaFP/0.1 (personal)").timeout(15_000)
                .ignoreContentType(true).maxBodySize(0).execute().body()
        }
        val json = JSONObject(body)
        fun plain(html: String) = Jsoup.parse(html).text()
        return json.keys().asSequence().map { site ->
            val data = json.getJSONObject(site)
            val artists = data.optJSONArray("artists")
            val names = (0 until (artists?.length() ?: 0)).joinToString(", ") { plain(artists!!.getString(it)) }
            Release("W:https://${site.trimEnd('/')}/", plain(data.optString("title")).ifBlank { site }, names, "")
        }.toList().sortedBy { it.title.lowercase() }
    }

    suspend fun releases(site: String): List<Release> {
        val home = get(site)
        // Adreça final, per si el web redirigeix (per exemple cap a www)
        val base = home.location().removeSuffix("index.html").trimEnd('/') + "/"
        fun child(url: String): String? {
            val clean = url.substringBefore('#').substringBefore('?').removeSuffix("index.html")
            val rest = clean.removePrefix(base).trimEnd('/')
            return if (clean.startsWith(base) && rest.isNotEmpty() && '/' !in rest && '.' !in rest)
                "$base$rest/" else null
        }
        val links = home.select("a[href]").groupBy { child(it.absUrl("href")) }
        val feed = runCatching { get("${base}feed.rss", true).select("item > link").mapNotNull { child(it.text()) } }
            .getOrDefault(emptyList())
        val urls = links.filter { (_, a) -> a.any { it.selectFirst("img") != null } }.keys.filterNotNull() + feed
        return urls.distinct().map { url ->
            val a = links[url].orEmpty()
            val title = a.map { it.text() }.firstOrNull { it.isNotBlank() }
            val cover = a.firstNotNullOfOrNull { it.selectFirst("img") }?.absUrl("src").orEmpty()
            Release(url, title ?: Uri.decode(url.trimEnd('/').substringAfterLast('/')),
                Uri.parse(base).host.orEmpty(), cover)
        }
    }

    suspend fun tracks(url: String): List<Track> {
        val page = get(url)
        val cover = page.selectFirst("meta[property=og:image]")?.absUrl("content")
            ?: page.selectFirst("img")?.absUrl("src").orEmpty()
        val titles = page.select("a.title")
        return page.select("audio").mapIndexedNotNull { i, audio ->
            val sources = audio.select("source[src]")
            val best = sources.firstOrNull { ".opus" in it.attr("src") } ?: sources.firstOrNull()
            best?.let {
                Track(titles.getOrNull(i)?.text() ?: "Pista ${i + 1}", Uri.parse(url).host.orEmpty(),
                    it.absUrl("src"), cover)
            }
        }
    }
}
