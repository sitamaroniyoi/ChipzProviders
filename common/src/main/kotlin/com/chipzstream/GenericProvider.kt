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
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

open class GenericProvider(
    override var name: String,
    override var mainUrl: String,
    override var lang: String = "en",
    private val categories: List<Pair<String, String>> = emptyList(),
    private val homePath: String = ""
) : MainAPI() {
    override val supportedTypes = setOf(TvType.NSFW)
    override val hasMainPage = true
    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        (mainUrl + homePath) to "Terbaru",
        *categories.map { (path, label) -> (mainUrl + path) to label }.toTypedArray()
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

    // UA desktop bawaan aplikasi kena challenge Cloudflare di
    // JavHana/LtxJav (403 Just a moment / shell tanpa iframe) dan
    // CloudflareKiller tidak bisa mengambil cf_clearance karena
    // WebView Android tidak di-challenge.
    // UA Android lolos bersih.
    private val androidUaHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0 Mobile Safari/537.36",
        "Accept-Language" to "id,en;q=0.8"
    )

    // JavHana: /play/ digerbangi cookie pk yang dihitung JS halaman
    // (hash bucket 6 jam). Tanpa cookie: 403 forbidden.
    private fun javHanaPk(): String {
        var h = 0x2f6b1d3L
        val b = System.currentTimeMillis() / 21600000L
        for (c in "v$b") {
            h = ((h xor c.code.toLong()) * 0x5bd1e995L) and 0xffffffffL
        }
        return h.toString(36)
    }

    // Poster JavHana: semua img.javhana.com dilewatkan proxy
    // Photon (i0.wp.com). Jalur katalog DMM via weserv terbukti
    // 404 untuk studio non-DMM / DVD mono (Prestige 118*,
    // h_1495bank*, MGS, uncensored), sedangkan Photon 196/196
    // poster lintas studio lolos audit. Poster yang tampil
    // persis sama dengan di situsnya.
    private fun javHanaPoster(url: String?): String? {
        if (url == null) return null
        if (url.contains("img.javhana.com/")) {
            val bare = url.removePrefix("https://").removePrefix("http://")
            return "https://i0.wp.com/$bare?ssl=1"
        }
        return url
    }

    private suspend fun getDoc(url: String): Document =
        if (name == "JavHana" || name == "LtxJav") app.get(
            url, headers = androidUaHeaders, interceptor = cfKiller
        ).document
        else app.get(url, interceptor = cfKiller).document

    // Poster dari <img>: alamat asli sering di data-src/data-original/
    // srcset, sedangkan src hanya placeholder lazy-load.
    private fun posterUrlOf(img: Element?): String? {
        if (img == null || img.className().contains("logo", ignoreCase = true)) return null
        val candidates = listOf(
            img.attr("data-front-lazy-src"),
            img.attr("data-src"),
            img.attr("data-original"),
            img.attr("data-lazy-src"),
            img.attr("srcset").substringBefore(" ").trim(),
            img.attr("data-srcset").substringBefore(" ").trim(),
            img.attr("src")
        )
        return candidates.firstNotNullOfOrNull { raw ->
            val url = resolveUrl(raw) ?: return@firstNotNullOfOrNull null
            url.takeIf {
                !it.contains("placeholder", ignoreCase = true) &&
                    !it.contains("blank.", ignoreCase = true) &&
                    !Regex("(?i)(?<![a-z])logo(?:final|[-_0-9.]|$)").containsMatchIn(it) &&
                    !it.contains("httpnull", ignoreCase = true) &&
                    !it.contains("histats", ignoreCase = true) &&
                    !it.contains("statcounter", ignoreCase = true) &&
                    !it.contains("loader", ignoreCase = true) &&
                    !it.contains("spinner", ignoreCase = true)
            }
        }
    }

    private fun Element.toSearchResponse(): SearchResponse? {
        val link = if (tagName() == "a") this else selectFirst("a[href]") ?: return null
        val href = link.absUrl("href").ifEmpty { link.attr("href") }
        if (href.isEmpty() || href == mainUrl || href == "$mainUrl/") return null
        if (listOf("/category/", "/tag/", "/genre/", "/page/").any { href.contains(it) }) return null
        val img = selectFirst("img")
        val title = selectFirst("p.clamp-2")?.text()?.takeIf { it.isNotBlank() }
            ?: img?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: link.attr("title").takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, .title")?.text()?.takeIf { it.isNotBlank() }
            ?: return null
        // data-original/data-src bukan atribut URL standar, jadi absUrl()
        // mengembalikan kosong untuk path relatif (poster PornHD8K hilang).
        var poster = posterUrlOf(img)
        if (poster == null && name == "JavMost") {
            val code = href.trimEnd('/').substringAfterLast('/')
            if (code.isNotBlank()) {
                poster = "https://img2.javmost.ws/file_image/$code.jpg"
            }
        }
        // PENTING: di dalam lambda builder, `name` adalah judul
        // video milik MovieSearchResponse, bukan nama provider.
        // Semua pengecekan provider dihitung di luar lambda.
        val isJavHana = this@GenericProvider.name == "JavHana"
        val resolvedPoster = if (isJavHana) javHanaPoster(poster) else poster
        val resolvedHeaders = when {
            !isJavHana -> mapOf("Referer" to "$mainUrl/")
            resolvedPoster?.contains("img.javhana.com") == true ->
                mapOf("User-Agent" to androidUaHeaders["User-Agent"]!!)
            else -> emptyMap()
        }
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = resolvedPoster
            posterHeaders = resolvedHeaders
        }
    }

    private fun Document.toSearchResponses(): List<SearchResponse> {
        val items = select(
            "div.post, article.post, article, div.item, div.video-item, " +
                "div.thumb, div.card, div.video-card, a.vid-card, div.group.relative, li.post, div.movie-item, div.entry"
        )
        val results = items.mapNotNull { it.toSearchResponse() }
        if (results.size >= 3) return results.distinctBy { it.url }
        return select("a[href] img").mapNotNull { img ->
            var node: Element? = img
            while (node != null && node.tagName() != "a") node = node.parent()
            (node ?: img.parent())?.toSearchResponse()
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = when {
            page <= 1 -> request.data
            name == "LtxJav" || name == "Javtiful" -> request.data +
                (if (request.data.contains("?")) "&page=$page" else "?page=$page")
            name == "JavHey" || name == "JavHana" -> "${request.data}?page=$page"
            name == "FreePornVideos" -> "${request.data}$page/"
            name == "PornHD8K" -> "${request.data.trimEnd('/')}/page-$page"
            request.data.contains("?") -> "${request.data}&paged=$page"
            else -> "${request.data.trimEnd('/')}/page/$page"
        }
        val doc = getDoc(url)
        val items = doc.toSearchResponses()
        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext = items.isNotEmpty()
        )
    }

    private fun Document.toSearchResultsOnly(): List<SearchResponse> {
        // Klon dokumen lalu buang area sidebar, widget, header, footer, dan
        // rekomendasi agar video acak tidak ikut terbaca sebagai hasil pencarian.
        val clean = this.clone()
        clean.select(
            "aside, #sidebar, .sidebar, .widget-area, header, footer, nav, " +
                ".related, .related-videos, .related-posts, .recommended, .popular-videos"
        ).remove()

        val scope: Element = clean.selectFirst(
            "#primary, main, #main, .content-area, #content"
        ) ?: clean.body() ?: clean

        val scopeText = scope.text().lowercase()
        val emptyMarkers = listOf(
            "nothing found",
            "no results found",
            "no results",
            "no videos found",
            "no video found",
            "sorry, but nothing matched",
            "tidak ditemukan",
            "tidak ada hasil",
            "0 videos found"
        )
        // Jika teks halaman utama menyatakan hasil kosong dan tidak ada kartu
        // di dalam kontainer utama, kembalikan list kosong secara tegas.
        val scopedDoc = org.jsoup.nodes.Document(baseUri()).also { it.appendChild(scope.clone()) }
        val items = scopedDoc.toSearchResponses()
        if (emptyMarkers.any { scopeText.contains(it) } &&
            (items.isEmpty() || scopeText.contains("nothing found") || scopeText.contains("sorry, but nothing matched"))
        ) {
            return emptyList()
        }
        return items
    }

    private fun List<SearchResponse>.rankByRelevance(query: String): List<SearchResponse> {
        val tokens = query.trim().lowercase()
            .split(Regex("""[\s\-_+]+"""))
            .filter { it.length >= 2 }
        if (tokens.isEmpty()) return this
        return this.sortedByDescending { item ->
            val title = item.name.lowercase()
            val url = item.url.lowercase()
            var score = 0
            for (token in tokens) {
                if (title.contains(token)) score += 2
                else if (url.contains(token)) score += 1
            }
            score
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val q = java.net.URLEncoder.encode(trimmed, "UTF-8")
        val qPath = q.replace("+", "%20")

        val searchUrls = when (name) {
            "FreePornVideos" -> listOf("$mainUrl/search/?q=$q")
            "FullPorner" -> listOf("$mainUrl/search?q=$q")
            "JavHana" -> listOf("$mainUrl/id/search?q=$q")
            "JavHey" -> listOf("$mainUrl/search?s=$q")
            "Javtiful" -> listOf("$mainUrl/search?q=$q")
            "LtxJav" -> listOf("$mainUrl/search?q=$q")
            "JavMost" -> listOf("$mainUrl/search/$qPath/")
            "PornHD8K" -> listOf("$mainUrl/search/$qPath")
            // Sisanya berbasis WordPress (HDPorn92, JavGG, JavGuru, JavSubId,
            // JavSubIndo, Roshy, SubindoJav, Sukawibu).
            else -> listOf("$mainUrl/?s=$q")
        }

        for (url in searchUrls) {
            try {
                val results = getDoc(url).toSearchResultsOnly()
                if (results.isNotEmpty()) {
                    return results.rankByRelevance(trimmed)
                }
            } catch (_: Throwable) {
            }
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = getDoc(url)
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?.takeIf { it.isNotBlank() && name != "JavMost" }
            ?: doc.select("h1").map { it.text().trim() }
                .firstOrNull { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
            ?: doc.title().substringBefore(" | ").takeIf { it.isNotBlank() }
            ?: name
        // Banyak situs tidak punya og:image: poster diambil dari
        // twitter:image, atribut poster video, gambar konten pertama,
        // atau dibangun dari id player (FullPorner).
        val poster = (if (name == "JavMost") {
            val code = url.trimEnd('/').substringAfterLast('/')
            code.takeIf { it.isNotBlank() }
                ?.let { "https://img2.javmost.ws/file_image/$it.jpg" }
        } else null)
            ?: resolveUrl(doc.selectFirst("meta[property=og:image]")?.attr("content"))
                ?.takeIf {
                    !Regex("(?i)(?<![a-z])logo(?:final|[-_0-9.]|$)").containsMatchIn(it) &&
                        !it.contains("httpnull", ignoreCase = true)
                }
            ?: resolveUrl(doc.selectFirst("meta[name=twitter:image]")?.attr("content"))
                ?.takeIf {
                    !Regex("(?i)(?<![a-z])logo(?:final|[-_0-9.]|$)").containsMatchIn(it) &&
                        !it.contains("httpnull", ignoreCase = true)
                }
            ?: resolveUrl(doc.selectFirst("video[poster]")?.attr("poster"))
            ?: Regex("""/player/([A-Za-z0-9]+)/\d+""").find(doc.html())
                ?.let {
                    "https://xiaoshenke.net/vid/" +
                        it.groupValues[1].reversed() + "/720/i"
                }
            ?: doc.selectFirst(".large-screenimg img, .large-screenshot img")
                ?.let { posterUrlOf(it) }
            ?: doc.select(
                "article img, .entry-content img, .post-content img, " +
                    ".video-player img, .player img, main img"
            ).firstNotNullOfOrNull { posterUrlOf(it) }
            ?: doc.select("img").firstNotNullOfOrNull { posterUrlOf(it) }
        // Plot: og:description sering kosong; lanjut ke meta description
        // lalu paragraf konten pertama yang cukup panjang.
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
            ?: doc.select(
                ".entry-content p, .post-content p, article p, " +
                    ".description p, .video-description p, main p"
            ).map { it.text().trim() }.firstOrNull { it.length >= 40 }
        // Sama seperti toSearchResponse: `name` di dalam lambda
        // builder adalah judul video, jadi hitung di luar lambda.
        val isJavHana = this@GenericProvider.name == "JavHana"
        val isPornHD8K = this@GenericProvider.name == "PornHD8K"
        val resolvedPoster = when {
            isJavHana -> javHanaPoster(poster)
            isPornHD8K -> poster?.replace(
                Regex("""https?://(?:[^/]*\.)?pornhd8k\.net"""),
                mainUrl
            )
            else -> poster
        }
        val resolvedHeaders = when {
            !isJavHana -> mapOf("Referer" to "$mainUrl/")
            resolvedPoster?.contains("img.javhana.com") == true ->
                mapOf("User-Agent" to androidUaHeaders["User-Agent"]!!)
            else -> emptyMap()
        }
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            posterUrl = resolvedPoster
            posterHeaders = resolvedHeaders
            this.plot = plot
        }
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? {
        if (name != "PornHD8K" ||
            extractorLink.type != com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
        ) {
            return null
        }
        return Interceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            val url = request.url.toString()
            val contentType = response.header("Content-Type").orEmpty()
            val rangeHeader = request.header("Range")
            if (!response.isSuccessful ||
                url.contains(".m3u8", ignoreCase = true) ||
                contentType.contains("mpegurl", ignoreCase = true) ||
                (rangeHeader != null && !rangeHeader.startsWith("bytes=0-"))
            ) {
                return@Interceptor response
            }
            val body = response.body ?: return@Interceptor response
            val bytes = body.bytes()
            // PornHD8K membungkus segmen MPEG-TS di dalam "sandwich" JPEG palsu:
            //   1. Header JPEG palsu di depan (597 byte, FF D8 FF E0..., ada 0x47 palsu di offset 284)
            //   2. Payload MPEG-TS asli (kelipatan 188 byte, tiap paket diawali 0x47)
            //   3. Trailer scan JPEG palsu di belakang (62–141 KB, pola a0 02 8a 28 ... FF D9)
            // Cari awal sinkronisasi TS sejati (3–4 paket 0x47 berjarak 188 byte),
            // lalu maju per 188 byte sampai tepat sebelum trailer JPEG di akhir segmen.
            var startOffset = -1
            val limit = minOf(bytes.size - 377, 65536)
            if (limit >= 0) {
                for (i in 0..limit) {
                    if (bytes[i] == 0x47.toByte() &&
                        bytes[i + 188] == 0x47.toByte() &&
                        bytes[i + 376] == 0x47.toByte() &&
                        (i + 564 >= bytes.size || bytes[i + 564] == 0x47.toByte())
                    ) {
                        startOffset = i
                        break
                    }
                }
            }
            if (startOffset >= 0) {
                var endOffset = startOffset
                while (endOffset + 188 <= bytes.size && bytes[endOffset] == 0x47.toByte()) {
                    endOffset += 188
                }
                if (startOffset > 0 || endOffset < bytes.size) {
                    val cleanBytes = bytes.copyOfRange(startOffset, endOffset)
                    val cleanBody = cleanBytes.toResponseBody("video/mp2t".toMediaType())
                    val builder = response.newBuilder()
                        .removeHeader("Content-Encoding")
                        .removeHeader("Content-Range")
                        .header("Content-Length", cleanBytes.size.toString())
                        .header("Content-Type", "video/mp2t")
                        .body(cleanBody)
                    if (response.code == 206) {
                        builder.code(200).message("OK")
                    }
                    return@Interceptor builder.build()
                }
            }
            response.newBuilder()
                .body(bytes.toResponseBody(body.contentType()))
                .build()
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Hitung link yang benar-benar ter-emit: boolean return
        // loadExtractor() tidak bisa dipercaya (bisa true tanpa
        // callback, atau sebaliknya), jadi semua jalur callback
        // di loadLinks lewat pembungkus ini.
        var emittedCount = 0
        val trackedCallback: (ExtractorLink) -> Unit = { link ->
            emittedCount++
            callback(link)
        }
        // Domain Dood lama (termasuk /d/) -> mirror playmogo.com.
        val doodRegex = Regex(
            """https?://(?:d0+d|doo+d|dood(?:stream|cdn|s)?|ds2play)\.[a-z]{2,4}/(?:e|d)/([A-Za-z0-9_-]+)"""
        )
        var doc = getDoc(data)
        if (name == "JavMost") {
            var attempts = 0
            while (attempts < 2 &&
                !(doc.html().contains("select_part('") &&
                    doc.html().contains("YWRzMQo"))
            ) {
                attempts++
                runCatching { getDoc(data) }.getOrNull()?.let { doc = it }
            }
        }
        if (name == "LtxJav" && doc.select("iframe[src]").isEmpty()) {
            // Detail kena shell challenge: tidak ada iframe player.
            repeat(2) {
                if (doc.select("iframe[src]").isNotEmpty()) return@repeat
                runCatching { getDoc(data) }.getOrNull()
                    ?.takeIf { it.select("iframe[src]").isNotEmpty() }
                    ?.let { doc = it }
            }
        }
        // Semua URL embed yang dicoba cabang mana pun, untuk fallback
        // generik + log ChipzNoLink di akhir kalau tidak ada link.
        val attemptedEmbeds = linkedSetOf<String>()

        // Javtiful: konfigurasi player di script#watch-config berisi
        // videoId + playback.ticket; POST ticket ke
        // /video/<videoId>/playback mengembalikan sources media
        // langsung. Kalau jalur ini menghasilkan link, selesai di
        // sini supaya tidak membuang waktu ke fallback generik.
        if (name == "Javtiful") {
            val watchConfig = doc.selectFirst("script#watch-config")?.data()
            if (!watchConfig.isNullOrBlank()) {
                val emittedBefore = emittedCount
                try {
                    val config = org.json.JSONObject(watchConfig)
                    val videoId = config.optString("videoId")
                    val ticket = config.optJSONObject("playback")
                        ?.optString("ticket").orEmpty()
                    if (videoId.isNotBlank() && ticket.isNotBlank()) {
                        val resp = app.post(
                            "$mainUrl/video/$videoId/playback",
                            headers = mapOf(
                                "X-Requested-With" to "XMLHttpRequest",
                                "Accept" to "application/json",
                                "Origin" to mainUrl
                            ),
                            referer = data,
                            data = mapOf("ticket" to ticket),
                            interceptor = cfKiller
                        ).text
                        val sources = org.json.JSONObject(resp)
                            .optJSONArray("sources")
                        if (sources != null) {
                            for (i in 0 until sources.length()) {
                                val item = sources.optJSONObject(i) ?: continue
                                val src = item.optString("src")
                                if (src.isBlank()) continue
                                val mediaUrl = when {
                                    src.startsWith("//") -> "https:$src"
                                    src.startsWith("/") -> "$mainUrl$src"
                                    else -> src
                                }
                                val linkType = if (
                                    item.optString("type")
                                        .contains("mpegurl", ignoreCase = true) ||
                                    src.contains(".m3u8", ignoreCase = true)
                                ) {
                                    com.lagradost.cloudstream3.utils
                                        .ExtractorLinkType.M3U8
                                } else {
                                    com.lagradost.cloudstream3.utils
                                        .ExtractorLinkType.VIDEO
                                }
                                val quality = item.optInt(
                                    "size",
                                    com.lagradost.cloudstream3.utils
                                        .Qualities.Unknown.value
                                )
                                val label = item.optString("label")
                                    .ifBlank { "${quality}p" }
                                trackedCallback(
                                    com.lagradost.cloudstream3.utils
                                        .newExtractorLink(
                                            source = name,
                                            name = "$name $label",
                                            url = mediaUrl,
                                            linkType
                                        ) {
                                            this.referer = data
                                            this.quality = quality
                                        }
                                )
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
                if (emittedCount > emittedBefore) return true
            }
        }

        // Media langsung di <video><source> (FreePornVideos/KVS): tidak ada
        // extractor terdaftar untuk domainnya, jadi callback langsung.
        // Hanya source di dalam <video>, preview terkait tidak ikut.
        for (el in doc.select("video source[src]")) {
            val src = resolveUrl(el.attr("src")) ?: continue
            if (!src.contains(".mp4") && !src.contains(".m3u8")) continue
            val quality = el.attr("label").filter { it.isDigit() }.toIntOrNull()
                ?: com.lagradost.cloudstream3.utils.Qualities.Unknown.value
            trackedCallback(
                com.lagradost.cloudstream3.utils.newExtractorLink(
                    source = name,
                    name = "$name ${quality}p",
                    url = src,
                    com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                ) {
                    this.referer = data
                    this.quality = quality
                }
            )
        }
        // JavHey: daftar embed disembunyikan base64 di input#links,
        // dipisah ",,,". Isinya player sendiri (domain berputar
        // jsubindo/javsubindo/avsubindo, halaman embed berisi m3u8)
        // plus host Vidhide bysebuho/my3cloud path /e/.
        val linksEncoded = doc.selectFirst("input#links")?.attr("value")
        if (!linksEncoded.isNullOrBlank()) {
            val decoded = runCatching {
                val padded = linksEncoded +
                    "=".repeat((4 - linksEncoded.length % 4) % 4)
                String(android.util.Base64.decode(padded, android.util.Base64.DEFAULT))
            }.getOrNull()
            for (embed in decoded.orEmpty().split(",,,").map { it.trim() }) {
                if (!embed.startsWith("http")) continue
                attemptedEmbeds.add(embed)
                try {
                    if (Regex("""(?:^|//|\.)[a-z]{1,4}subindo\.""", RegexOption.IGNORE_CASE)
                            .containsMatchIn(embed)
                    ) {
                        val rawPage = app.get(
                            embed,
                            referer = data,
                            interceptor = cfKiller
                        ).text
                        val unpackedPage = runCatching {
                            com.lagradost.cloudstream3.utils.getAndUnpack(rawPage)
                        }.getOrDefault("")
                        val page = (if (unpackedPage.isNotBlank()) "$unpackedPage\n$rawPage" else rawPage)
                            .replace("\\/", "/")
                        val origin = Regex("""https?://[^/]+""").find(embed)?.value.orEmpty()
                        for (match in Regex("""[^\s"'\\]+\.m3u8[^\s"'\\]*""").findAll(page)) {
                            val url = if (match.value.startsWith("http")) match.value
                                else origin + "/" + match.value.trimStart('/')
                            trackedCallback(
                                com.lagradost.cloudstream3.utils.newExtractorLink(
                                    source = name,
                                    name = name,
                                    url = url,
                                    com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
                                ) {
                                    this.referer = embed
                                    this.quality =
                                        com.lagradost.cloudstream3.utils.Qualities.Unknown.value
                                }
                            )
                        }
                    } else if (embed.contains("/e/")) {
                        loadExtractor(embed, data, subtitleCallback, trackedCallback)
                    }
                } catch (_: Throwable) {
                }
            }
        }
        for (el in doc.select("iframe[src], embed[src]")) {
            val src = el.absUrl("src").ifEmpty { el.attr("src") }
            if (src.isBlank()) continue
            // Embed Dood lama (d0000d.com, dood.yt, ds2play.com dll,
            // path /e/ maupun /d/) sekarang redirect ke playmogo.com
            // dan sering kena challenge/timeout di domain lama;
            // mirror-nya dimasukkan ke antrean fallback SEBELUM
            // domain lama supaya didahulukan.
            val doodId = doodRegex.find(src)?.groupValues?.get(1)
            if (doodId != null) {
                attemptedEmbeds.add("https://playmogo.com/e/$doodId")
            }
            attemptedEmbeds.add(src)
            try {
                loadExtractor(src, data, subtitleCallback, trackedCallback)
            } catch (_: Throwable) {
            }
        }
        val embedRegex = Regex("""https?://[A-Za-z0-9.-]+/(?:e|embed|v|d)/[A-Za-z0-9_-]+""")
        val embedUrls = embedRegex.findAll(doc.html().replace("\\/", "/"))
            .map { it.value }.distinct().filter { !it.startsWith(mainUrl) }
        for (embed in embedUrls) {
            val doodId = doodRegex.find(embed)?.groupValues?.get(1)
            if (doodId != null) {
                attemptedEmbeds.add("https://playmogo.com/e/$doodId")
            }
            attemptedEmbeds.add(embed)
        }
        // Streamhx (JavSubId/JavSubIndo): halaman download, URL MP4
        // disamarkan sebagai DL_URL = dec('<base64>') dengan XOR kunci K.
        for (embed in embedUrls.filter { it.contains("streamhx.win") }) {
            try {
                val page = app.get(embed, referer = data).text
                val key = Regex("""var K = '([^']+)'""").find(page)?.groupValues?.get(1)
                    ?: continue
                val encoded = Regex("""DL_URL\s*=\s*dec\('([^']+)'\)""")
                    .find(page)?.groupValues?.get(1) ?: continue
                val padded = encoded + "=".repeat((4 - encoded.length % 4) % 4)
                val bytes = android.util.Base64.decode(padded, android.util.Base64.DEFAULT)
                val url = bytes.mapIndexed { i, b ->
                    (b.toInt() xor key[i % key.length].code).toChar()
                }.joinToString("")
                if (url.startsWith("http")) {
                    trackedCallback(
                        com.lagradost.cloudstream3.utils.newExtractorLink(
                            source = name,
                            name = name,
                            url = url,
                            com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                        ) {
                            this.referer = embed
                            this.quality =
                                com.lagradost.cloudstream3.utils.Qualities.Unknown.value
                        }
                    )
                }
            } catch (_: Throwable) {
            }
        }
        // FullPorner: iframe /player/<id>/<bitmask kualitas>, videonya
        // MP4 langsung di xiaoshenke.net/vid/<id dibalik>/<kualitas>.
        for (match in Regex("""/player/([A-Za-z0-9]+)/(\d+)""")
            .findAll(doc.html()).distinctBy { it.groupValues[1] }) {
            val reversedId = match.groupValues[1].reversed()
            val bitmask = match.groupValues[2].toIntOrNull() ?: continue
            for ((bit, quality) in listOf(1 to 360, 2 to 480, 4 to 720, 8 to 1080)) {
                if (bitmask and bit == 0) continue
                try {
                    trackedCallback(
                        com.lagradost.cloudstream3.utils.newExtractorLink(
                            source = name,
                            name = "$name ${quality}p",
                            url = "https://xiaoshenke.net/vid/$reversedId/$quality",
                            com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                        ) {
                            this.referer = "$mainUrl/"
                            this.quality = quality
                        }
                    )
                } catch (_: Throwable) {
                }
            }
        }
        // PornHD8K: tombol server memanggil /ajax/get_sources/<id>/<md5>
        // dengan md5(id + random6 + salt) DAN mewajibkan cookie
        // 826avrbi6m49vd7shxkn985m<id>k06twz87wwxtp3dqiicks2df=<random6>.
        // Respons berisi playlist JWPlayer dengan tautan HLS/MP4 langsung.
        for (match in Regex("""loadEpisode\(\d+,\s*['"]?([A-Za-z0-9]+)['"]?\)""")
            .findAll(doc.html()).distinctBy { it.groupValues[1] }) {
            try {
                val episodeId = match.groupValues[1]
                val random = (1..6)
                    .map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }
                    .joinToString("")
                val hash = java.security.MessageDigest.getInstance("MD5")
                    .digest((episodeId + random + "98126avrbi6m49vd7shxkn985")
                        .toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val cookieName =
                    "826avrbi6m49vd7shxkn985m${episodeId}k06twz87wwxtp3dqiicks2df"
                val response = app.get(
                    "$mainUrl/ajax/get_sources/$episodeId/$hash" +
                        "?count=1&mobile=false&t=${System.currentTimeMillis() / 1000}",
                    referer = data,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
                    cookies = mapOf(cookieName to random),
                    interceptor = cfKiller
                ).text.trim()
                if (response.isBlank()) continue

                val entries = mutableListOf<Pair<String, String>>()
                runCatching {
                    val playlist = org.json.JSONObject(response).optJSONArray("playlist")
                    if (playlist != null) {
                        for (i in 0 until playlist.length()) {
                            val sources = playlist.optJSONObject(i)?.optJSONArray("sources")
                                ?: continue
                            for (j in 0 until sources.length()) {
                                val src = sources.optJSONObject(j) ?: continue
                                val fileUrl = src.optString("file").replace("\\/", "/").trim()
                                val label = src.optString("label").trim()
                                if (fileUrl.startsWith("http")) entries.add(fileUrl to label)
                            }
                        }
                    }
                }
                if (entries.isEmpty()) {
                    for (file in Regex(""""file"\s*:\s*"([^"]+)"""").findAll(response)) {
                        val url = file.groupValues[1].replace("\\/", "/").trim()
                        if (url.startsWith("http")) entries.add(url to "")
                    }
                }

                for ((rawUrl, label) in entries.distinctBy { it.first }) {
                    val isPreview = rawUrl.contains("vidthumb", ignoreCase = true) ||
                        rawUrl.contains("heatmap_preview", ignoreCase = true)
                    if (isPreview) continue
                    val isDirectMedia = Regex(
                        """\.(?:m3u8|mp4)(?:\?|$)""",
                        RegexOption.IGNORE_CASE
                    ).containsMatchIn(rawUrl)
                    if (isDirectMedia) {
                        val isM3u8 = rawUrl.contains(".m3u8", ignoreCase = true)
                        val quality = label.filter { it.isDigit() }.toIntOrNull()
                            ?: com.lagradost.cloudstream3.utils.Qualities.Unknown.value
                        val linkLabel = if (label.isNotBlank()) "$name $label" else name
                        val noRef = rawUrl.contains("u8lmahqjne.m3u8") ||
                            rawUrl.contains("underpetticoated.m3u8")
                        trackedCallback(
                            com.lagradost.cloudstream3.utils.newExtractorLink(
                                source = name,
                                name = linkLabel,
                                url = rawUrl,
                                if (isM3u8) {
                                    com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
                                } else {
                                    com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                                }
                            ) {
                                this.referer = if (noRef) "" else "$mainUrl/"
                                this.quality = quality
                            }
                        )
                    } else {
                        attemptedEmbeds.add(rawUrl)
                        loadExtractor(rawUrl, data, subtitleCallback, trackedCallback)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        // SubindoJav mengacak alamat server di data-server-urls:
        // string dibalik, base64, lalu XOR kunci tetap dari script playernya.
        var encoded = doc.selectFirst("[data-server-urls]")?.attr("data-server-urls")
        if (name == "SubindoJav" && encoded.isNullOrBlank()) {
            // Kadang yang kembali shell kosong tanpa data-server-urls; coba sekali lagi.
            encoded = runCatching {
                getDoc(data).selectFirst("[data-server-urls]")?.attr("data-server-urls")
            }.getOrNull()
        }
        if (!encoded.isNullOrBlank()) {
            val key = "KmzWa8awaallakclnu"
            for (match in Regex("\"([A-Za-z0-9+/=]+)\"").findAll(encoded)) {
                try {
                    val reversed = match.groupValues[1].reversed()
                    val padded = reversed + "=".repeat((4 - reversed.length % 4) % 4)
                    val bytes = android.util.Base64.decode(
                        padded, android.util.Base64.DEFAULT
                    )
                    val url = bytes.mapIndexed { i, b ->
                        (b.toInt() xor key[i % key.length].code).toChar()
                    }.joinToString("")
                    if (url.startsWith("http")) {
                        attemptedEmbeds.add(url)
                        // Server streamget/streamvid: file HLS dienkripsi
                        // CryptoJS AES, passphrase = potongan tengah pox,
                        // dp = base64 JSON {ct, iv, s}.
                        try {
                            val page = app.get(url, referer = data, interceptor = cfKiller).text
                            val pox = Regex("""let pox = '([^']+)'""")
                                .find(page)?.groupValues?.get(1)
                            val dp = Regex("""let dp = '([^']+)'""")
                                .find(page)?.groupValues?.get(1)
                            if (pox != null && dp != null) {
                                val passphrase = pox.split("+")
                                    .getOrNull(1)?.drop(1).orEmpty()
                                val json = String(
                                    android.util.Base64.decode(
                                        dp, android.util.Base64.DEFAULT
                                    )
                                )
                                fun field(key: String) = Regex(
                                    """"$key"\s*:\s*"([^"]+)""""
                                ).find(json)?.groupValues?.get(1)
                                    ?.replace("\\/", "/")
                                val ct = field("ct")
                                val ivHex = field("iv")
                                val saltHex = field("s")
                                if (ct != null && ivHex != null && saltHex != null) {
                                    fun hexBytes(hex: String) =
                                        hex.chunked(2).map {
                                            it.toInt(16).toByte()
                                        }.toByteArray()
                                    // EVP_BytesToKey (MD5) ala CryptoJS
                                    val salt = hexBytes(saltHex)
                                    var derived = ByteArray(0)
                                    var prev = ByteArray(0)
                                    while (derived.size < 48) {
                                        prev = java.security.MessageDigest
                                            .getInstance("MD5")
                                            .digest(
                                                prev + passphrase.toByteArray() + salt
                                            )
                                        derived += prev
                                    }
                                    val cipher = javax.crypto.Cipher
                                        .getInstance("AES/CBC/PKCS5Padding")
                                    cipher.init(
                                        javax.crypto.Cipher.DECRYPT_MODE,
                                        javax.crypto.spec.SecretKeySpec(
                                            derived.copyOfRange(0, 32), "AES"
                                        ),
                                        javax.crypto.spec.IvParameterSpec(
                                            hexBytes(ivHex)
                                        )
                                    )
                                    val plain = String(
                                        cipher.doFinal(
                                            android.util.Base64.decode(
                                                ct, android.util.Base64.DEFAULT
                                            )
                                        )
                                    )
                                    // Plaintext-nya string JSON ter-quote dengan
                                    // slash ter-escape: "https:\/\/host\/..."
                                    // Normalisasi dulu, kalau tidak pemeriksaan
                                    // startsWith("http") selalu gagal.
                                    val plainUrl = plain.trim().trim('"')
                                        .replace("\\/", "/")
                                    // Hanya callback playlist yang tervalidasi:
                                    // plaintext non-m3u8 (tapewithadblock
                                    // get_video) isinya JSON Access Denied,
                                    // memutarnya memicu source error 2004.
                                    val validPlaylist = plainUrl.contains(".m3u8") &&
                                        runCatching {
                                            app.get(
                                                plainUrl,
                                                interceptor = cfKiller
                                            ).text
                                                .trimStart().startsWith("#EXTM3U")
                                        }.getOrDefault(false)
                                    if (validPlaylist) {
                                        val serverName = when {
                                            plainUrl.contains("streamget") -> "Streamget"
                                            plainUrl.contains("streamvid") -> "Streamvid"
                                            else -> "Server"
                                        }
                                        trackedCallback(
                                            com.lagradost.cloudstream3.utils
                                                .newExtractorLink(
                                                    source = name,
                                                    name = "$name $serverName",
                                                    url = plainUrl,
                                                    com.lagradost.cloudstream3.utils
                                                        .ExtractorLinkType.M3U8
                                                ) {
                                                    // Referer server embed memicu
                                                    // 429 di segmen Streamget;
                                                    // tanpa Referer segmen 206.
                                                    this.referer = ""
                                                    this.headers = mapOf(
                                                        "User-Agent" to
                                                            "Mozilla/5.0 (Linux; Android 13) " +
                                                            "AppleWebKit/537.36 (KHTML, like Gecko) " +
                                                            "Chrome/120.0 Mobile Safari/537.36"
                                                    )
                                                    this.quality =
                                                        com.lagradost.cloudstream3.utils
                                                            .Qualities.Unknown.value
                                                }
                                        )
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        }
                        loadExtractor(url, data, subtitleCallback, trackedCallback)
                    }
                } catch (_: Throwable) {
                }
            }
        }

        // JavHana: tombol server .servers button[data-id][data-kind].
        // /play/<id> butuh cookie pk; hls/direct-mp4 redirect ke media,
        // embed redirect ke host embed. ?json hanya untuk relay dan
        // isinya terenkripsi, tidak dipakai.
        // Tombol relay didahulukan (paling sehat), embed terakhir dan
        // hanya kalau belum ada link hls. Callback hls dibatasi 3 supaya
        // tidak menghabiskan jatah /play/ (429 kalau ditembak semua).
        if (name == "JavHana") {
            val pk = javHanaPk()
            val playHeaders = androidUaHeaders + ("Cookie" to "pk=$pk")
            val buttons = doc.select(".servers button[data-id]")
                .sortedBy { btn ->
                    when {
                        btn.hasAttr("data-relay") -> 0
                        btn.attr("data-kind") == "embed" -> 2
                        else -> 1
                    }
                }
            // Skor validasi playlist + segmen pertama: 2 = segmen
            // terbukti bisa diunduh, 1 = playlist sehat, 0 = gagal
            // divalidasi. Validasi hanya untuk mengurutkan, TIDAK
            // membuang link: kalau semua skor 0, link tetap
            // di-callback seperti perilaku sebelumnya (fail-open),
            // karena CDN bisa menolak request validasi tapi tetap
            // melayani player.
            suspend fun validateHls(
                playlistUrl: String,
                headers: Map<String, String>
            ): Int {
                fun resolveAgainst(base: String, ref: String): String =
                    when {
                        ref.startsWith("http") -> ref
                        ref.startsWith("//") -> "https:$ref"
                        ref.startsWith("/") ->
                            Regex("https?://[^/]+").find(base)!!.value + ref
                        else -> base.substringBeforeLast("/") + "/" + ref
                    }
                return try {
                    var current = playlistUrl
                    var score = 0
                    repeat(2) {
                        val text = app.get(
                            current, headers = headers, referer = "$mainUrl/"
                        ).text
                        if (!text.trimStart().startsWith("#EXTM3U")) {
                            return 0
                        }
                        score = 1
                        val first = text.lineSequence()
                            .map { it.trim() }
                            .firstOrNull {
                                it.isNotEmpty() && !it.startsWith("#")
                            } ?: return score
                        val target = resolveAgainst(current, first)
                        val isSegment = listOf(".ts", ".mp4", ".m4s", ".aac")
                            .any { target.contains(it) }
                        if (isSegment) {
                            val seg = app.get(
                                target,
                                headers = headers +
                                    ("Range" to "bytes=0-1023"),
                                referer = "$mainUrl/"
                            )
                            return if (
                                seg.okhttpResponse.code in 200..299 &&
                                seg.body.bytes().isNotEmpty()
                            ) 2 else score
                        }
                        current = target
                    }
                    score
                } catch (e: Exception) {
                    0
                }
            }
            val linkHeaders = mapOf(
                "User-Agent" to androidUaHeaders["User-Agent"]!!,
                "Cookie" to "pk=$pk"
            )
            // (url, kind, skor)
            val candidates = mutableListOf<Triple<String, String, Int>>()
            var hlsTries = 0
            for (btn in buttons) {
                if (hlsTries >= 6) break
                if (candidates.count { it.third == 2 } >= 2) break
                val playId = btn.attr("data-id")
                val kind = btn.attr("data-kind")
                if (playId.isBlank()) continue
                if (kind == "embed" && candidates.isNotEmpty()) continue
                try {
                    val dataSrc = btn.attr("data-src")
                    if (kind == "embed" && dataSrc.startsWith("http")) {
                        attemptedEmbeds.add(dataSrc)
                        loadExtractor(dataSrc, data, subtitleCallback, trackedCallback)
                        continue
                    }
                    // allowRedirects=false: cukup ambil header location,
                    // body playlist/mp4 tidak ikut diunduh. cfKiller
                    // dipasang seperti getDoc, untuk IP perangkat yang
                    // di-challenge; kalau jalur cookie-nya mengikuti
                    // redirect sendiri, resp.url jadi cadangannya.
                    val resp = app.get(
                        "$mainUrl/play/$playId",
                        headers = playHeaders, referer = data,
                        interceptor = cfKiller, allowRedirects = false
                    )
                    var finalUrl = resp.headers["location"] ?: resp.url
                    finalUrl = when {
                        finalUrl.startsWith(":///") ->
                            mainUrl + finalUrl.removePrefix("://")
                        finalUrl.startsWith("/") -> mainUrl + finalUrl
                        else -> finalUrl
                    }
                    if (!finalUrl.startsWith("http")) continue
                    // Penjaga berbasis host, BUKAN substring: playlist
                    // relay sehat berbentuk .../play/<kode>/master.txt
                    // dan dulu selalu terbuang oleh cek contains("/play/").
                    // Yang mati hanya /play/ dan /hls/ di domain sendiri.
                    val host = Regex("https?://([^/]+)").find(finalUrl)
                        ?.groupValues?.get(1).orEmpty()
                    val path = finalUrl.substringAfter(host, "")
                    if (host.endsWith("javhana.com") &&
                        (path.startsWith("/play/") || path.startsWith("/hls/"))
                    ) continue
                    if (kind == "embed") {
                        attemptedEmbeds.add(finalUrl)
                        loadExtractor(finalUrl, data, subtitleCallback, trackedCallback)
                    } else {
                        hlsTries++
                        val score = if (kind == "direct-mp4") 2
                            else validateHls(finalUrl, linkHeaders)
                        candidates.add(Triple(finalUrl, kind, score))
                    }
                } catch (e: Exception) {
                    // tombol berikutnya
                }
            }
            candidates.sortedByDescending { it.third }
                .forEachIndexed { index, (url, kind, _) ->
                    trackedCallback(
                        com.lagradost.cloudstream3.utils.newExtractorLink(
                            source = name,
                            name = "Server ${index + 1}",
                            url = url,
                            if (kind == "direct-mp4") {
                                com.lagradost.cloudstream3.utils
                                    .ExtractorLinkType.VIDEO
                            } else {
                                com.lagradost.cloudstream3.utils
                                    .ExtractorLinkType.M3U8
                            }
                        ) {
                            this.referer = "$mainUrl/"
                            // Cookie pk ikut: sebagian CDN playlist
                            // ikut memeriksanya, tanpa itu 403.
                            this.headers = linkHeaders
                            this.quality =
                                com.lagradost.cloudstream3.utils
                                    .Qualities.Unknown.value
                        }
                    )
                }
            if (emittedCount > 0) return true
        }
        // JavGuru: daftar embed disembunyikan dalam JSON "iframe_url" (base64)
        // yang mengarah ke gateway /searcho/?xd=.... Halaman gateway berisi
        // window.cfg { cid, base, rtype, keys } dan token terpecah di atribut
        // data-* elemen #cid; gabungkan lalu balik string-nya untuk membentuk
        // URL redirect ?<rtype>r=<reversed> menuju host embed asli (mis. javclan.com).
        val javGuruEncodedUrls = Regex(""""iframe_url"\s*:\s*"([^"]+)"""")
            .findAll(doc.html())
            .map { it.groupValues[1] }
            .distinct()
            .take(6)
            .toList()
        for (b64 in javGuruEncodedUrls) {
            try {
                val padded = b64 + "=".repeat((4 - b64.length % 4) % 4)
                val searchoUrl = String(
                    android.util.Base64.decode(padded, android.util.Base64.DEFAULT)
                ).trim()
                if (!searchoUrl.startsWith("http")) continue

                val searchoResp = app.get(
                    searchoUrl,
                    referer = data,
                    interceptor = cfKiller
                )
                val searchoHtml = searchoResp.text
                val cid = Regex("""cid\s*:\s*['"]([^'"]+)['"]""")
                    .find(searchoHtml)?.groupValues?.get(1) ?: continue
                val base = Regex("""base\s*:\s*['"]([^'"]+)['"]""")
                    .find(searchoHtml)?.groupValues?.get(1) ?: continue
                val rtype = Regex("""rtype\s*:\s*['"]([^'"]+)['"]""")
                    .find(searchoHtml)?.groupValues?.get(1) ?: continue
                val keysRaw = Regex("""keys\s*:\s*\[([^\]]+)\]""")
                    .find(searchoHtml)?.groupValues?.get(1) ?: continue
                val keys = Regex("""'([^']+)'""")
                    .findAll(keysRaw)
                    .map { it.groupValues[1] }
                    .toList()
                if (keys.isEmpty()) continue

                val el = searchoResp.document.getElementById(cid) ?: continue
                val fullToken = keys.joinToString("") { el.attr(it) }
                if (fullToken.isBlank()) continue
                val realSrc = "${base}?${rtype}r=${fullToken.reversed()}"

                val redirectResp = app.get(
                    realSrc,
                    referer = searchoUrl,
                    interceptor = cfKiller,
                    allowRedirects = false
                )
                var embedUrl = redirectResp.headers["location"] ?: redirectResp.url
                embedUrl = when {
                    embedUrl.startsWith(":///") ->
                        mainUrl + embedUrl.removePrefix("://")
                    embedUrl.startsWith("/") -> mainUrl + embedUrl
                    embedUrl.startsWith("//") -> "https:$embedUrl"
                    else -> embedUrl
                }
                if (!embedUrl.startsWith("http") || embedUrl == realSrc) continue

                val doodId = doodRegex.find(embedUrl)?.groupValues?.get(1)
                if (doodId != null) {
                    attemptedEmbeds.add("https://playmogo.com/e/$doodId")
                }
                attemptedEmbeds.add(embedUrl)
                loadExtractor(embedUrl, searchoUrl, subtitleCallback, trackedCallback)
            } catch (_: Throwable) {
            }
        }
        // JavMost: tombol select_part + variabel YWRzMQo, POST tahap 1
        // ke /ri3123o235r/ menghasilkan URL embed. Embed mostplayer/
        // dooplayer dibuka dengan Sec-Fetch-Dest: iframe, meta
        // x-embed-* lalu POST API tahap 2 menghasilkan URL media.
        // Host lain diteruskan ke loadExtractor.
        if (doc.html().contains("select_part")) {
            val desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0 Safari/537.36"
            val value = Regex("""YWRzMQo\s*=\s*["']([^"']+)["']""")
                .find(doc.html())?.groupValues?.get(1)
            val buttons = Regex(
                """select_part\('(\d+)','(\d+)',this,'(parent|child)','([^']+)','([^']+)','([^']+)'\)"""
            ).findAll(doc.html()).take(8).toList()
            val embedUrls = mutableSetOf<String>()
            if (value != null) {
                for (btn in buttons) {
                    try {
                        val response = app.post(
                            "$mainUrl/ri3123o235r/",
                            data = mapOf(
                                "group" to btn.groupValues[2],
                                "part" to btn.groupValues[1],
                                "code" to btn.groupValues[4],
                                "code2" to btn.groupValues[5],
                                "code3" to btn.groupValues[6],
                                "value" to value,
                                "sound" to "av"
                            ),
                            headers = mapOf(
                                "User-Agent" to desktopUa,
                                "Origin" to mainUrl,
                                "X-Requested-With" to "XMLHttpRequest"
                            ),
                            referer = data,
                            interceptor = cfKiller
                        ).text
                        Regex("""https?://[^\s"'\\]+""")
                            .findAll(response.replace("\\/", "/"))
                            .map { it.value }
                            .filter { it.contains("/e/") || it.contains("/t/") }
                            .forEach { embedUrls.add(it) }
                    } catch (_: Throwable) {
                    }
                }
            }
            for (embed in embedUrls) {
                attemptedEmbeds.add(embed)
                try {
                    if (embed.contains("mostplayer.com") ||
                        embed.contains("dooplayer.com")
                    ) {
                        val embedHtml = app.get(
                            embed,
                            headers = mapOf(
                                "User-Agent" to desktopUa,
                                "Sec-Fetch-Dest" to "iframe"
                            ),
                            referer = data,
                            interceptor = cfKiller
                        ).text
                        fun metaEmbed(name: String): String? =
                            Regex(
                                """<meta[^>]*?content="([^"]*)"[^>]*?name=$name"""
                            ).find(embedHtml)?.groupValues?.get(1)
                                ?: Regex(
                                    """<meta[^>]*?name="?$name"?[^>]*?content="([^"]*)""""
                                ).find(embedHtml)?.groupValues?.get(1)
                        val token = metaEmbed("x-embed-token")
                        val api = metaEmbed("x-embed-api")
                        val et = metaEmbed("x-embed-et")
                        val sig = metaEmbed("x-embed-sig")
                        if (token != null && api != null && et != null && sig != null) {
                            val origin = Regex("""https?://[^/]+""")
                                .find(embed)?.value.orEmpty()
                            val mediaJson = app.post(
                                "$api/$token",
                                headers = mapOf(
                                    "User-Agent" to desktopUa,
                                    "X-Embed-Auth" to "1",
                                    "X-Embed-ET" to et,
                                    "X-Embed-SIG" to sig,
                                    "Origin" to origin
                                ),
                                referer = embed,
                                json = mapOf("ref" to origin),
                                interceptor = cfKiller
                            ).text
                            val mediaUrl = Regex(""""url"\s*:\s*"([^"]+)"""")
                                .find(mediaJson)?.groupValues?.get(1)
                                ?.replace("\\/", "/")
                            if (!mediaUrl.isNullOrBlank()) {
                                trackedCallback(
                                    com.lagradost.cloudstream3.utils
                                        .newExtractorLink(
                                            source = name,
                                            name = name,
                                            url = mediaUrl,
                                            if (mediaUrl.contains(".m3u8"))
                                                com.lagradost.cloudstream3.utils
                                                    .ExtractorLinkType.M3U8
                                            else
                                                com.lagradost.cloudstream3.utils
                                                    .ExtractorLinkType.VIDEO
                                        ) {
                                            this.referer = embed
                                            this.headers = mapOf(
                                                "User-Agent" to desktopUa,
                                                "Origin" to Regex(
                                                    "^https?://[^/]+"
                                                ).find(embed)?.value.orEmpty()
                                            )
                                            this.quality =
                                                com.lagradost.cloudstream3.utils
                                                    .Qualities.Unknown.value
                                        }
                                )
                            }
                        }
                    } else {
                        loadExtractor(embed, data, subtitleCallback, trackedCallback)
                    }
                } catch (_: Throwable) {
                }
            }
        }
        // Server yang disembunyikan di JSON script (Roshy: kamehaus.net/e/...)
        // atau ditaruh sebagai tautan biasa (JavHey, JavSubIndo).
        for (rawUrl in embedUrls) {
            // Tautan download Vidhide memakai /d/, extractor mengharapkan /e/.
            val url = if (
                listOf("bysebuho.com", "my3cloud.com", "streamhx.win", "kamehaus.net")
                    .any { rawUrl.contains(it) }
            ) rawUrl.replace("/d/", "/e/") else rawUrl
            try {
                loadExtractor(url, data, subtitleCallback, trackedCallback)
            } catch (_: Throwable) {
            }
        }

        // LtxJav: halaman embed tidak memuat URL media. Sumber diambil
        // POST /p/t/<kode> {n, z:1, b: play.b}; tanpa echo b, POST
        // ditolak 403 di jaringan yang skor bot-nya tinggi. Respons
        // biner IV(12) + AES-256-GCM (kunci SHA-256(n|s)) berisi gzip
        // JSON {m: teks playlist, u: path playlist relatif}. Playlist
        // u hanya bisa diambil dengan cookie lxp dari Set-Cookie POST;
        // tanpa cookie manifest 403 dan player buffering selamanya.
        // Segmen mensyaratkan Referer domain ini.
        if (emittedCount == 0) {
            for (el in doc.select("iframe[src]")) {
                val embedUrl = resolveUrl(el.attr("src")) ?: continue
                attemptedEmbeds.add(embedUrl)
                if (!embedUrl.startsWith(mainUrl)) continue
                try {
                    var embedHtml = ""
                    repeat(3) {
                        if (embedHtml.contains("const play")) return@repeat
                        embedHtml = app.get(
                            embedUrl, headers = androidUaHeaders,
                            referer = data, interceptor = cfKiller
                        ).text
                    }
                    val playJson = Regex("""const play = (\{.*?\});""")
                        .find(embedHtml)?.groupValues?.get(1) ?: continue
                    val code = Regex(""""s"\s*:\s*"([^"]+)"""")
                        .find(playJson)?.groupValues?.get(1) ?: continue
                    val token = Regex(""""n"\s*:\s*"([^"]+)"""")
                        .find(playJson)?.groupValues?.get(1) ?: continue
                    val playB = Regex(""""b"\s*:\s*(\d+)""")
                        .find(playJson)?.groupValues?.get(1)?.toIntOrNull()
                    val payload = mutableMapOf<String, Any>(
                        "n" to token, "z" to 1
                    )
                    if (playB != null) payload["b"] = playB
                    val resp = app.post(
                        "$mainUrl/p/t/$code",
                        headers = androidUaHeaders +
                            ("Origin" to mainUrl),
                        referer = embedUrl,
                        json = payload,
                        interceptor = cfKiller
                    )
                    val lxpCookie = resp.okhttpResponse
                        .headers("Set-Cookie")
                        .firstOrNull { it.startsWith("lxp=") }
                        ?.substringBefore(";")
                    val bytes = resp.body.bytes()
                    val jsonText = if (bytes.firstOrNull() == '{'.code.toByte()) {
                        String(bytes)
                    } else {
                        val key = java.security.MessageDigest
                            .getInstance("SHA-256")
                            .digest("$token|$code".toByteArray())
                        val cipher = javax.crypto.Cipher
                            .getInstance("AES/GCM/NoPadding")
                        cipher.init(
                            javax.crypto.Cipher.DECRYPT_MODE,
                            javax.crypto.spec.SecretKeySpec(key, "AES"),
                            javax.crypto.spec.GCMParameterSpec(
                                128, bytes.copyOfRange(0, 12)
                            )
                        )
                        val gz = cipher.doFinal(
                            bytes.copyOfRange(12, bytes.size)
                        )
                        java.util.zip.GZIPInputStream(gz.inputStream())
                            .readBytes().decodeToString()
                    }
                    val candidates = mutableListOf<String>()
                    Regex(""""u"\s*:\s*"([^"]+)"""").find(jsonText)
                        ?.groupValues?.get(1)
                        ?.replace("\\/", "/")
                        ?.let { resolveUrl(it) }
                        ?.let { candidates.add(it) }
                    for (url in candidates.distinct()) {
                        trackedCallback(
                            com.lagradost.cloudstream3.utils.newExtractorLink(
                                source = name,
                                name = name,
                                url = url,
                                com.lagradost.cloudstream3.utils
                                    .ExtractorLinkType.M3U8
                            ) {
                                this.referer = embedUrl
                                this.headers = buildMap {
                                    put("Origin", mainUrl)
                                    put(
                                        "User-Agent",
                                        "Mozilla/5.0 (Linux; Android 14; " +
                                            "Pixel 8) AppleWebKit/537.36 " +
                                            "(KHTML, like Gecko) " +
                                            "Chrome/131.0 Mobile Safari/537.36"
                                    )
                                    if (lxpCookie != null) {
                                        put("Cookie", lxpCookie)
                                    }
                                }
                                this.quality =
                                    com.lagradost.cloudstream3.utils
                                        .Qualities.Unknown.value
                            }
                        )
                    }
                } catch (_: Throwable) {
                }
            }
        }
        if (emittedCount == 0) {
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
                        loadExtractor(url, data, subtitleCallback, trackedCallback)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        if (emittedCount == 0) {
            // Fallback terakhir: host embed mirror lama/baru yang
            // belum terdaftar extractornya dicoba pola generik.
            // Maksimal 4 URL, berhenti di keberhasilan pertama, jadi
            // video normal nol overhead dan yang gagal tidak timeout.
            val adHosts = listOf(
                "pornfhd.com", "google", "cloudflare", "doubleclick",
                "popads", "exoclick", "tsyndicate", "jads.co",
                "pinkyplayground", "royalbluefireplace",
                "ag_custom_domain", "placement="
            )
            // Embed player asli (path /e/ /embed/ /v/ /d/) didahulukan
            // supaya jatah 4 percobaan tidak habis untuk iframe iklan.
            val embedPath = Regex("""/(?:e|embed|v|d)/[A-Za-z0-9_-]+""")
            for (embed in attemptedEmbeds
                .filter { it.startsWith("http") && !it.startsWith(mainUrl) }
                .filter { url -> adHosts.none { url.contains(it) } }
                // Domain Dood lama dilewati kalau mirror playmogo-nya
                // sudah antre: mencobanya hanya membuang waktu
                // timeout TLS, mirror-nya yang dicoba.
                .filter { url ->
                    val doodId = doodRegex.find(url)?.groupValues?.get(1)
                    doodId == null ||
                        "https://playmogo.com/e/$doodId" !in attemptedEmbeds
                }
                .sortedByDescending { embedPath.containsMatchIn(it) }
                .take(4)
            ) {
                runCatching {
                    tryGenericEmbed(embed, data, trackedCallback)
                }
                if (emittedCount > 0) break
            }
        }
        if (emittedCount == 0) {
            val hosts = attemptedEmbeds
                .mapNotNull {
                    runCatching { java.net.URI(it).host }.getOrNull()
                }
                .distinct()
            android.util.Log.w(
                "ChipzNoLink",
                "provider=$name url=$data " +
                    "embeds=${attemptedEmbeds.take(5)} hosts=${hosts.take(10)}"
            )
        }
        return emittedCount > 0
    }

    // Pola universal untuk host embed yang belum punya extractor:
    // unpacker Dean Edwards, DoodStream /pass_md5/, StreamTape
    // robotlink, dan tautan .m3u8/.mp4 atau file: JWPlayer langsung.
    private suspend fun tryGenericEmbed(
        embedUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!embedUrl.startsWith("http")) return false
        var found = false
        val response = runCatching {
            app.get(embedUrl, referer = referer, interceptor = cfKiller)
        }.getOrNull() ?: return false
        val html = response.text
        // Domain embed lama sering redirect ke mirror baru
        // (mis. d0000d.com -> playmogo.com); origin untuk request
        // lanjutan diambil dari URL akhir setelah redirect.
        val finalUrl = response.url.ifBlank { embedUrl }
        val unpacked = runCatching {
            com.lagradost.cloudstream3.utils.getAndUnpack(html)
        }.getOrDefault("")
        val searchPool = (if (unpacked.isNotBlank()) "$unpacked\n$html" else html)
            .replace("\\/", "/")

        fun isValidMediaUrl(u: String): Boolean {
            if (!u.startsWith("http")) return false
            if (u.contains("Top_Banner", ignoreCase = true)) return false
            if (u.contains("preview", ignoreCase = true) &&
                u.contains(".mp4", ignoreCase = true)
            ) return false
            return Regex("""\.(?:m3u8|mp4)(?:\?|$)""", RegexOption.IGNORE_CASE)
                .containsMatchIn(u)
        }

        suspend fun emit(url: String, label: String, refererUrl: String) {
            callback(
                com.lagradost.cloudstream3.utils.newExtractorLink(
                    source = name,
                    name = "$name ($label)",
                    url = url,
                    if (url.contains(".m3u8", ignoreCase = true)) {
                        com.lagradost.cloudstream3.utils
                            .ExtractorLinkType.M3U8
                    } else {
                        com.lagradost.cloudstream3.utils
                            .ExtractorLinkType.VIDEO
                    }
                ) {
                    this.referer = refererUrl
                    this.quality =
                        com.lagradost.cloudstream3.utils
                            .Qualities.Unknown.value
                }
            )
            found = true
        }

        // Byse Frontend SPA generik (byseraguci.com, bysebuho.com, dan mirror byse*.com baru):
        // panggil ByseExtractor secara otomatis bila halaman memuat penanda "Byse Frontend"
        // atau hostname diawali "byse".
        val finalHost = runCatching {
            java.net.URI(finalUrl).host.orEmpty().lowercase().removePrefix("www.")
        }.getOrDefault("")
        if (html.contains("Byse Frontend", ignoreCase = true) ||
            finalHost.startsWith("byse")
        ) {
            runCatching {
                val byseLinks = ByseExtractor().getUrl(finalUrl, embedUrl).orEmpty()
                for (link in byseLinks) {
                    callback(link)
                    found = true
                }
            }
            if (found) return true
        }

        // f4stream / f4jav.xyz: HTML memuat data-api="/api/play/<uuid>";
        // GET <origin><apiPath>?ab=0&n=1 -> JSON { "src": "https://.../playlist.txt" }
        // CDN f4s.top wajib menerima header Origin + Referer domain embed.
        if (html.contains("data-api=\"/api/play/") || html.contains("data-api='/api/play/")) {
            runCatching {
                val origin = Regex("""https?://[^/]+""")
                    .find(finalUrl)?.value.orEmpty()
                val apiPath = Regex("""data-api=["'](/api/play/[^"']+)["']""")
                    .find(html)?.groupValues?.get(1)
                if (apiPath != null && origin.isNotBlank()) {
                    val sep = if (apiPath.contains("?")) "&" else "?"
                    val apiText = app.get(
                        "$origin$apiPath${sep}ab=0&n=1",
                        referer = finalUrl,
                        interceptor = cfKiller
                    ).text
                    val srcUrl = org.json.JSONObject(apiText).optString("src")
                    if (srcUrl.startsWith("http")) {
                        callback(
                            com.lagradost.cloudstream3.utils.newExtractorLink(
                                source = name,
                                name = "$name (F4Stream)",
                                url = srcUrl,
                                com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
                            ) {
                                this.referer = "$origin/"
                                this.headers = mapOf(
                                    "Origin" to origin,
                                    "Referer" to "$origin/"
                                )
                                this.quality =
                                    com.lagradost.cloudstream3.utils.Qualities.Unknown.value
                            }
                        )
                        found = true
                    }
                }
            }
        }

        // DoodStream generik berbasis konten (/pass_md5/...)
        if (searchPool.contains("/pass_md5/")) {
            runCatching {
                val origin = Regex("""https?://[^/]+""")
                    .find(finalUrl)?.value.orEmpty()
                val passPath = Regex("""/pass_md5/[^'"\s]+""")
                    .find(searchPool)?.value
                val token = Regex("""[?&]token=([^'"&\s]+)""")
                    .find(searchPool)?.groupValues?.get(1)
                if (passPath != null && origin.isNotBlank()) {
                    val base = app.get(
                        origin + passPath,
                        referer = finalUrl,
                        interceptor = cfKiller
                    ).text.trim()
                    if (base.startsWith("http")) {
                        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ" +
                            "abcdefghijklmnopqrstuvwxyz0123456789"
                        val rand = (1..10).map { chars.random() }
                            .joinToString("")
                        val suffix = if (token != null) {
                            "?token=$token&expiry=${System.currentTimeMillis()}"
                        } else ""
                        emit("$base$rand$suffix", "Generic Dood", "$origin/")
                    }
                }
            }
        }

        // StreamTape generik berbasis konten (robotlink/ideoolink)
        if (!found && (searchPool.contains("robotlink") ||
                searchPool.contains("ideoolink"))
        ) {
            runCatching {
                val m = Regex(
                    """(?:robotlink|ideoolink)['"]?\)\.innerHTML\s*=\s*['"]([^'"]+)['"]\s*\+\s*\(['"]([^'"]+)['"]\)\.substring\((\d+)\)"""
                ).find(searchPool)
                if (m != null) {
                    val part1 = m.groupValues[1]
                    val part2 = m.groupValues[2]
                        .substring(m.groupValues[3].toInt())
                    val raw = ("https:$part1$part2").replace(" ", "")
                    if (raw.contains("get_video")) {
                        emit(raw, "Generic Tape", embedUrl)
                    }
                }
            }
        }

        // Tautan media langsung / konfigurasi JWPlayer file: "..."
        if (!found) {
            val urls = (
                Regex("""https?://[^\s"'\\]+\.(?:m3u8|mp4)[^\s"'\\]*""")
                    .findAll(searchPool).map { it.value } +
                    Regex("""file\s*:\s*["'](https?://[^"']+)["']""")
                        .findAll(searchPool).map { it.groupValues[1] }
                ).filter { isValidMediaUrl(it) }.distinct().take(5)
            for (u in urls) {
                emit(u, "Generic", finalUrl)
            }
        }
        return found
    }
}
