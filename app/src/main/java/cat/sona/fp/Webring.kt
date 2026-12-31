package cat.sona.fp

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/** Segona font: els webs Faircamp del webring. Només es visita un web quan l'obres. */
object Webring {
    private const val DIRECTORY = "https://faircamp.webr.ing/directory.html"
    private val notMembers = listOf("webr.ing", "codeberg.org", "mint.lgbt", "picocss.com",
        "mastodon.online", "pixabay.com", "simonrepp.com", "faircamp.org", "key13.uk/faery")

    private suspend fun get(url: String, xml: Boolean = false) = withContext(Dispatchers.IO) {
        val c = Jsoup.connect(url).userAgent("SonaFP/0.1 (personal)").timeout(15_000).maxBodySize(0)
        if (xml) c.ignoreContentType(true).parser(Parser.xmlParser())
        c.get()
    }

    suspend fun sites(): List<Release> {
        val links = get(DIRECTORY).select("a[href^=https://]")
            .filter { a -> notMembers.none { it in a.attr("href") } }
            .groupBy { it.attr("href").substringBefore('#').trimEnd('/') }
        // Descarta els enllaços a pàgines de dins d'un web que ja és a la llista
        return links.filterKeys { url -> links.keys.none { url.startsWith("$it/") } }
            .map { (url, a) ->
                val host = url.removePrefix("https://")
                val name = a.map { it.text() }.firstOrNull { it.isNotBlank() && !it.startsWith("http") }
                Release("W:$url/", name ?: host, host, "")
            }.also { check(it.isNotEmpty()) { "No s'han trobat webs al directori" } }
    }

    suspend fun releases(base: String): List<Release> {
        fun child(url: String): String? {
            val clean = url.substringBefore('#').substringBefore('?').removeSuffix("index.html")
            val rest = clean.removePrefix(base).trimEnd('/')
            return if (clean.startsWith(base) && rest.isNotEmpty() && '/' !in rest && '.' !in rest)
                "$base$rest/" else null
        }
        val links = get(base).select("a[href]").groupBy { child(it.absUrl("href")) }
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
