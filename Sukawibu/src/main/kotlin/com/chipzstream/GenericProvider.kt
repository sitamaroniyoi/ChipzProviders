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

open class GenericProvider(
    override var name: String,
    override var mainUrl: String,
    override var lang: String = "en"
) : MainAPI() {
    override val supportedTypes = setOf(TvType.NSFW)
    override val hasMainPage = true
    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        mainUrl to "Terbaru",
    )

    private suspend fun getDoc(url: String): Document =
        app.get(url, interceptor = cfKiller).document

    private fun Element.toSearchResponse(): SearchResponse? {
        val link = selectFirst("a[href]") ?: return null
        val href = link.absUrl("href").ifEmpty { link.attr("href") }
        if (href.isEmpty() || href == mainUrl || href == "$mainUrl/") return null
        if (listOf("/category/", "/tag/", "/genre/", "/page/").any { href.contains(it) }) return null
        val img = selectFirst("img")
        val title = img?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: link.attr("title").takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, .title")?.text()?.takeIf { it.isNotBlank() }
            ?: return null
        val poster = img?.let {
            it.absUrl("data-original").ifEmpty { it.absUrl("data-src") }
                .ifEmpty { it.absUrl("src") }
        }?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = poster
        }
    }

    private fun Document.toSearchResponses(): List<SearchResponse> {
        val items = select(
            "div.post, article.post, article, div.item, div.video-item, " +
                "div.thumb, div.card, li.post, div.movie-item, div.entry"
        )
        val results = items.mapNotNull { it.toSearchResponse() }
        if (results.size >= 3) return results.distinctBy { it.url }
        return select("a[href] img").mapNotNull { img ->
            img.parent()?.toSearchResponse()
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}/page/$page"
        val doc = getDoc(url)
        val items = doc.toSearchResponses()
        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext = items.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.replace(" ", "+")
        for (url in listOf("$mainUrl/?s=$q", "$mainUrl/search?q=$q", "$mainUrl/search/$q")) {
            try {
                val results = getDoc(url).toSearchResponses()
                if (results.isNotEmpty()) return results
            } catch (_: Throwable) {
            }
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = getDoc(url)
        val title = doc.selectFirst("h1")?.text()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: name
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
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
        for (el in doc.select("iframe[src], embed[src], video source[src]")) {
            val src = el.absUrl("src").ifEmpty { el.attr("src") }
            if (src.isBlank()) continue
            try {
                if (loadExtractor(src, data, subtitleCallback, callback)) found = true
            } catch (_: Throwable) {
            }
        }
        // Server yang disembunyikan di JSON script (Roshy: kamehaus.net/e/...)
        // atau ditaruh sebagai tautan biasa (JavHey, JavSubIndo).
        val embedRegex = Regex("""https?://[A-Za-z0-9.-]+/(?:e|embed|v|d)/[A-Za-z0-9_-]+""")
        val embedUrls = embedRegex.findAll(doc.html().replace("\\/", "/"))
            .map { it.value }.distinct().filter { !it.startsWith(mainUrl) }
        for (url in embedUrls) {
            try {
                if (loadExtractor(url, data, subtitleCallback, callback)) found = true
            } catch (_: Throwable) {
            }
        }
        if (!found) {
            // Player sendiri di domain yang sama (mis. LtxJav /embed/...) dan
            // konfigurasi JWPlayer (file: "...") tidak tertangkap iframe biasa.
            val pages = mutableListOf(doc)
            for (el in doc.select("iframe[src]")) {
                val src = el.absUrl("src").ifEmpty { el.attr("src") }
                if (src.startsWith(mainUrl)) {
                    try { pages.add(getDoc(src)) } catch (_: Throwable) {}
                }
            }
            val regex = Regex("""https?://[^\s"'\\]+\.(?:m3u8|mp4)[^\s"'\\]*""")
            val fileRegex = Regex("""file\s*:\s*["'](https?://[^"']+)["']""")
            for (page in pages) {
                val urls = regex.findAll(page.html()).map { it.value } +
                    fileRegex.findAll(page.html()).map { it.groupValues[1] }
                for (url in urls) {
                    try {
                        if (loadExtractor(url, data, subtitleCallback, callback)) found = true
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        return found
    }
}
