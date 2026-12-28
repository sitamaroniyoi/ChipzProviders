package com.chipzstream

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class SupJavProvider : MainAPI() {
    override var mainUrl = "https://supjav.com"
    override var name = "SupJav"
    override val supportedTypes = setOf(TvType.NSFW)
    override var lang = "en"
    override val hasMainPage = true

    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        "$mainUrl/category/censored-jav" to "Terbaru",
        "$mainUrl/category/uncensored-jav" to "Uncensored",
        "$mainUrl/category/reducing-mosaic" to "Reducing Mosaic",
        "$mainUrl/category/english-subtitles" to "English Sub"
    )

    private suspend fun getDoc(url: String): Document =
        app.get(url, interceptor = cfKiller).document

    private fun Element.toSearchResponse(): SearchResponse? {
        val link = selectFirst("a[href]") ?: return null
        val href = link.absUrl("href").ifEmpty { link.attr("href") }
        if (href.isEmpty() || href.contains("/category/") || href.contains("/tag/")) return null
        val img = selectFirst("img")
        val title = img?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: link.attr("title").takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, .title")?.text()?.takeIf { it.isNotBlank() }
            ?: return null
        val poster = img?.let {
            it.absUrl("data-original").ifEmpty { it.absUrl("data-src") }
                .ifEmpty { it.absUrl("src") }
        }?.takeIf { !it.startsWith("data:") }
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = poster?.takeIf { it.isNotBlank() }
        }
    }

    private fun Document.toSearchResponses(): List<SearchResponse> {
        val items = select(
            "div.post, article.post, div.item, div.video-item, div.thumb, " +
                "div.posts article, div.content article, li.post"
        )
        val results = items.mapNotNull { it.toSearchResponse() }
        if (results.isNotEmpty()) return results.distinctBy { it.url }
        // Fallback: any link wrapping an image that looks like a video page
        return select("a[href] img").mapNotNull { img ->
            img.parent()?.toSearchResponse()
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}/page/$page"
        val doc = getDoc(url)
        return newHomePageResponse(
            listOf(HomePageList(request.name, doc.toSearchResponses())),
            hasNext = doc.selectFirst("a.next, .pagination a:contains(Next)") != null
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val q = java.net.URLEncoder.encode(trimmed, "UTF-8")
        val doc = getDoc("$mainUrl/?s=$q").clone()
        doc.select(
            "aside, #sidebar, .sidebar, .widget-area, header, footer, nav, .related"
        ).remove()
        val text = doc.text().lowercase()
        if (text.contains("nothing found") || text.contains("no results")) {
            return emptyList()
        }
        val tokens = trimmed.lowercase()
            .split(Regex("""[\s\-_+]+"""))
            .filter { it.length >= 2 }
        return doc.toSearchResponses().sortedByDescending { item ->
            val t = item.name.lowercase()
            val u = item.url.lowercase()
            tokens.sumOf { tok -> if (t.contains(tok)) 2L else if (u.contains(tok)) 1L else 0L }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = getDoc(url)
        val title = doc.selectFirst("h1")?.text()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: "SupJav"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=twitter:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("article img, .entry-content img, main img")
                ?.let { img ->
                    listOf("data-src", "data-original", "src")
                        .firstNotNullOfOrNull { attr ->
                            img.absUrl(attr).takeIf {
                                it.isNotBlank() && !it.startsWith("data:") &&
                                    !it.contains("placeholder", ignoreCase = true)
                            }
                        }
                }
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
            ?: doc.select(".entry-content p, article p, main p")
                .map { it.text().trim() }.firstOrNull { it.length >= 40 }
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = getDoc(data)
        var found = false
        // Server buttons carry an encrypted data-link resolved via the supremejav gateway
        for (btn in doc.select("a.btn-server")) {
            val rawLink = btn.attr("data-link")
            if (rawLink.isBlank()) continue
            try {
                val gateway = "https://lk1.supremejav.com/supjav.php?l=$rawLink"
                val gateBody = app.get(gateway, referer = "$mainUrl/").text
                val olid = Regex("""OLID\s*=\s*['"]([^'"]+)['"]""").find(gateBody)?.groupValues?.get(1)
                if (olid != null) {
                    val fetchUrl = "https://lk1.supremejav.com/supjav.php?c=${olid.reversed()}"
                    val resp = app.get(fetchUrl, referer = gateway, allowRedirects = false)
                    val location = resp.headers["location"] ?: resp.headers["Location"]
                    if (!location.isNullOrBlank() &&
                        loadExtractor(location, "$mainUrl/", subtitleCallback, callback)
                    ) found = true
                }
            } catch (_: Throwable) {
            }
        }
        val embeds = doc.select("iframe[src], embed[src], video source[src]")
            .map { it.absUrl("src").ifEmpty { it.attr("src") } }
            .filter { it.isNotBlank() }
        for (embed in embeds) {
            if (loadExtractor(embed, data, subtitleCallback, callback)) found = true
        }
        // Some pages hide the player URL in scripts
        if (!found) {
            val html = doc.html()
            val regex = Regex("""https?://[^\s"'\\]+\.(?:m3u8|mp4)[^\s"'\\]*""")
            for (match in regex.findAll(html)) {
                if (loadExtractor(match.value, data, subtitleCallback, callback)) found = true
            }
        }
        return found
    }
}

class WatchAdsOnTape : com.lagradost.cloudstream3.extractors.StreamTape() {
    override var mainUrl = "https://watchadsontape.com"
    override var name = "StreamTape"
}

class Luminscdn : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://luminscdn.xyz"
    override var name = "Luminscdn"
    override val requiresReferer = false
}

class Fc2Stream : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://fc2stream.tv"
    override val requiresReferer = false
}

class EmTurbovid : com.lagradost.cloudstream3.utils.ExtractorApi() {
    override var name = "Emturbovid"
    override var mainUrl = "https://emturbovid.com"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?
    ): List<com.lagradost.cloudstream3.utils.ExtractorLink>? {
        val hash = app.get(url, referer = referer ?: "$mainUrl/")
            .document.select("#video_player").attr("data-hash")
        if (hash.isBlank()) return null
        return listOf(
            com.lagradost.cloudstream3.utils.newExtractorLink(
                source = name,
                name = name,
                url = hash,
                com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
            ) {
                this.referer = "$mainUrl/"
                this.quality = com.lagradost.cloudstream3.utils.Qualities.Unknown.value
            }
        )
    }
}

class Bysebuho : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://bysebuho.com"
    override val requiresReferer = false
}

class My3cloud : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://my3cloud.com"
    override val requiresReferer = false
}

class Streamhx : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://streamhx.win"
    override val requiresReferer = false
}

class Kamehaus : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://kamehaus.net"
    override val requiresReferer = false
}

class Streamget : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://streamget.win"
    override val requiresReferer = false
}

class Streamvid : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://streamvid.dev"
    override val requiresReferer = false
}

class Morencius : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://morencius.com"
    override val requiresReferer = false
}

class Minochinos : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://minochinos.com"
    override val requiresReferer = false
}

class Dingtezuni : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://dingtezuni.com"
    override val requiresReferer = false
}

class D000d : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://d000d.com"
}

class StreamtapeXyz : com.lagradost.cloudstream3.extractors.StreamTape() {
    override var mainUrl = "https://streamtape.xyz"
}
