package com.chipzstream

import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.JsUnpacker
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Element

class MissAVProvider : MainAPI() {
    override var mainUrl = "https://missav.ws"
    override var name = "MissAV"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.NSFW)
    override val hasMainPage = true
    private val cfKiller = CloudflareKiller()

    // Path kategori MissAV memakai awalan /dm<angka> yang berganti-ganti;
    // angka di bawah mengikuti struktur situs saat ini.
    override val mainPage = mainPageOf(
        "/dm514/en/new" to "Terbaru",
        "/dm169/en/weekly-hot" to "Populer",
        "/dm620/en/uncensored-leak" to "Uncensored",
        "/en/english-subtitle" to "English Sub",
        "/en/genres/Anal" to "Anal",
        "/en/genres/Big%20Ass" to "Big Ass",
        "/en/genres/Big%20Breasts" to "Big Tits"
    )

    private fun resolveUrl(url: String?): String? {
        val u = url?.trim().orEmpty()
        if (u.isEmpty() || u.startsWith("data:")) return null
        return when {
            u.startsWith("http://") || u.startsWith("https://") -> u
            u.startsWith("//") -> "https:$u"
            u.startsWith("/") -> mainUrl + u
            else -> "$mainUrl/$u"
        }
    }

    private fun Element.toSearchResponse(): SearchResponse? {
        val link = selectFirst("a.text-secondary") ?: selectFirst("a[href]") ?: return null
        val href = resolveUrl(link.attr("href")) ?: return null
        val img = selectFirst("img")
        val badge = selectFirst(".bg-blue-800")?.text()?.takeIf { it.isNotBlank() }
        val baseTitle = link.text().takeIf { it.isNotBlank() }
            ?: img?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: return null
        val title = if (badge != null) "[$badge] $baseTitle" else baseTitle
        // Poster MissAV lazy-load: alamat aslinya di data-src, src hanya placeholder.
        val poster = img?.let {
            resolveUrl(it.attr("data-src"))
                ?: resolveUrl(it.attr("data-original"))
                ?: resolveUrl(it.attr("src"))
        }
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = poster
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(
            "$mainUrl${request.data}?page=$page",
            interceptor = cfKiller
        ).document
        val items = doc.select(".thumbnail").mapNotNull { it.toSearchResponse() }
            .distinctBy { it.url }
        return newHomePageResponse(
            listOf(HomePageList(request.name, items, isHorizontalImages = true)),
            hasNext = items.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val q = java.net.URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        val results = mutableListOf<SearchResponse>()
        // Dibatasi 2 halaman agar pencarian responsif dan mengurangi risiko HTTP 429.
        for (page in 1..2) {
            val doc = try {
                app.get("$mainUrl/en/search/$q?page=$page", interceptor = cfKiller).document
            } catch (_: Throwable) {
                break
            }
            val pageResults = doc.select(".thumbnail").mapNotNull { it.toSearchResponse() }
            if (pageResults.isEmpty()) break
            results += pageResults
        }
        val tokens = trimmed.lowercase()
            .split(Regex("""[\s\-_+]+"""))
            .filter { it.length >= 2 }
        return results.distinctBy { it.url }.sortedByDescending { item ->
            val t = item.name.lowercase()
            val u = item.url.lowercase()
            tokens.sumOf { tok -> if (t.contains(tok)) 2L else if (u.contains(tok)) 1L else 0L }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, interceptor = cfKiller).document
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()
            ?: name
        val poster = resolveUrl(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
        ) ?: resolveUrl(doc.selectFirst("video")?.attr("poster"))
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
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
        val response = app.get(data, referer = "$mainUrl/", interceptor = cfKiller)
        val html = response.text

        // Sumber player disembunyikan dalam script ter-pack
        // eval(function(p,a,c,k,e,d)...). Halaman bisa memuat lebih dari
        // satu blok pack (blok kedua biasanya cek host anti-hotlink),
        // jadi bongkar semuanya, bukan hanya yang pertama.
        val unpacked = Regex("""eval\(function\(p,a,c,k,e,[rd]\)[\s\S]*?\.split\('\|'\)[^)]*\)\)""")
            .findAll(html)
            .mapNotNull { runCatching { JsUnpacker(it.value).unpack() }.getOrNull() }
            .joinToString(";")
            .ifBlank { runCatching { getAndUnpack(html) }.getOrDefault("") }

        // Hasil unpack masih membawa escape JS: source=\'https://...m3u8\'
        // Playlist master ("source=") didahulukan dari varian kualitas.
        val candidates = linkedSetOf<String>()
        Regex("""source(\w*)\s*=\s*\\?['"](https?://[^'"\\]+\.m3u8[^'"\\]*)\\?['"]""")
            .findAll(unpacked)
            .sortedBy { it.groupValues[1].isNotEmpty() }
            .forEach { candidates.add(it.groupValues[2]) }
        // Cadangan: m3u8 apa pun yang terlihat di halaman/unpack.
        Regex("""https?://[^\s"'\\]+\.m3u8[^\s"'\\]*""")
            .findAll(unpacked + html)
            .forEach { candidates.add(it.value) }

        // Host CDN bergilir (surrit.com, b.surrit.com, c.surrit.com);
        // utamakan host dari halaman, sisanya tebakan dari uuid yang sama.
        val uuid = Regex(
            """surrit\.com\\?/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"""
        ).find(unpacked + html)?.groupValues?.get(1)
        val ordered = buildList {
            addAll(candidates)
            if (uuid != null) {
                for (host in listOf("c.surrit.com", "b.surrit.com", "surrit.com")) {
                    add("https://$host/$uuid/playlist.m3u8")
                }
            }
        }.distinct()
        if (ordered.isEmpty()) return false

        val headers = mapOf(
            "Origin" to mainUrl,
            "Referer" to "$mainUrl/",
            "User-Agent" to USER_AGENT
        )
        // Pilih playlist pertama yang benar-benar menjawab sebagai m3u8;
        // kalau semua gagal dicek, tetap kirim kandidat pertama.
        val playable = ordered.firstOrNull { url ->
            runCatching {
                val r = app.get(url, headers = headers, timeout = 15)
                r.isSuccessful && r.text.trimStart().startsWith("#EXTM3U")
            }.getOrDefault(false)
        } ?: ordered.first()

        callback(
            newExtractorLink(
                source = name,
                name = name,
                url = playable,
                type = ExtractorLinkType.M3U8
            ) {
                this.referer = "$mainUrl/"
                this.headers = headers
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }
}
