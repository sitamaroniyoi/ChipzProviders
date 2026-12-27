package com.chipzstream

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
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
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * JavAsia adalah aplikasi Next.js: halaman HTML-nya tidak berisi daftar
 * video, semuanya dimuat dari API JSON /api/movies. Provider generik yang
 * mengikis HTML karena itu selalu kosong di situs ini.
 */
class JavAsiaProvider : MainAPI() {
    override var mainUrl = "https://javasia.cc"
    override var name = "JavAsia"
    override val supportedTypes = setOf(TvType.NSFW)
    override var lang = "id"
    override val hasMainPage = true

    override val mainPage = mainPageOf(
        "all" to "Terbaru",
        "censored" to "Censored",
        "uncensored" to "Uncensored",
        "english-subtitle" to "English Subtitle",
        "amateur" to "Amateur",
        "chinese-av" to "Chinese AV",
        "korea" to "Korea",
        "bocoran-indo" to "Bocoran Indo",
        "melayu-hd" to "Melayu HD",
    )

    private val mapper = jacksonObjectMapper()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private suspend fun fetchMovies(params: String): List<SearchResponse> {
        val text = app.get("$mainUrl/api/movies?$params").text
        val root = mapper.readTree(text)
        val data = root.path("data")
        if (!data.isArray) return emptyList()
        return data.mapNotNull { item -> item.toSearchResponse() }
    }

    private fun JsonNode.textOrNull(field: String): String? =
        path(field).takeIf { it.isTextual && it.asText().isNotBlank() }?.asText()

    private fun JsonNode.toSearchResponse(): SearchResponse? {
        val slug = textOrNull("slug") ?: return null
        val title = textOrNull("title") ?: textOrNull("code") ?: return null
        val stream = textOrNull("stream_url")
        val embed = textOrNull("embed_url")
        // Tautan stream/embed hanya ada di data API ini, jadi dititipkan
        // di URL agar loadLinks bisa memakainya tanpa menebak endpoint detail.
        val query = listOfNotNull(
            stream?.let { "stream=" + enc(it) },
            embed?.let { "embed=" + enc(it) }
        ).joinToString("&")
        val url = "$mainUrl/post/$slug" + if (query.isEmpty()) "" else "?$query"
        return newMovieSearchResponse(title, url, TvType.NSFW) {
            posterUrl = textOrNull("poster")
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = fetchMovies(
            "status=published&limit=24&page=$page&category=${enc(request.data)}"
        )
        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext = items.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        for (param in listOf("search", "q", "keyword")) {
            try {
                val results = fetchMovies(
                    "status=published&limit=24&page=1&$param=${enc(query)}"
                )
                if (results.isNotEmpty()) return results
            } catch (_: Throwable) {
            }
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse {
        var title = name
        var poster: String? = null
        var plot: String? = null
        try {
            val doc = app.get(url.substringBefore("?")).document
            title = doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?: doc.selectFirst("h1")?.text() ?: name
            poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
        } catch (_: Throwable) {
        }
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
        var found = false
        val params = data.substringAfter("?", "")
            .split("&")
            .mapNotNull {
                val parts = it.split("=", limit = 2)
                if (parts.size == 2) parts[0] to URLDecoder.decode(parts[1], "UTF-8") else null
            }
            .toMap()
        for (key in listOf("stream", "embed")) {
            val url = params[key] ?: continue
            try {
                if (loadExtractor(url, data, subtitleCallback, callback)) found = true
            } catch (_: Throwable) {
            }
        }
        if (!found) {
            try {
                val doc = app.get(data.substringBefore("?")).document
                val embedRegex = Regex("""https?://[A-Za-z0-9.-]+/(?:e|embed|v|d)/[A-Za-z0-9_-]+""")
                for (url in embedRegex.findAll(doc.html().replace("\\/", "/"))
                    .map { it.value }.distinct()) {
                    try {
                        if (loadExtractor(url, data, subtitleCallback, callback)) found = true
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return found
    }
}
