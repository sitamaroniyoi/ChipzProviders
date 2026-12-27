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

    private suspend fun getDoc(url: String): Document =
        app.get(url, interceptor = cfKiller).document

    // Poster dari <img>: alamat asli sering di data-src/data-original/
    // srcset, sedangkan src hanya placeholder lazy-load.
    private fun posterUrlOf(img: Element?): String? {
        if (img == null) return null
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
                    !Regex("(?i)(?<![a-z])logo(?![a-z])").containsMatchIn(it) &&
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
        val poster = posterUrlOf(img)
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = poster
            posterHeaders = mapOf("Referer" to "$mainUrl/")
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
            name == "LtxJav" -> "$mainUrl/videos?page=$page"
            name == "JavHey" || name == "JavHana" -> "${request.data}?page=$page"
            name == "FreePornVideos" -> "${request.data}$page/"
            else -> "${request.data}/page/$page"
        }
        val doc = getDoc(url)
        val items = doc.toSearchResponses()
        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext = items.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.replace(" ", "+")
        val searchUrls = when (name) {
            "JavHana" -> listOf("$mainUrl/id/search?q=$q")
            "JavHDPorn", "JavMost" -> listOf("$mainUrl/search/$q/")
            else -> listOf("$mainUrl/?s=$q", "$mainUrl/search?q=$q", "$mainUrl/search/$q")
        }
        for (url in searchUrls) {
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
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?.takeIf { it.isNotBlank() && name != "JavMost" }
            ?: doc.select("h1").map { it.text().trim() }
                .firstOrNull { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
            ?: doc.title().substringBefore(" | ").takeIf { it.isNotBlank() }
            ?: name
        // Banyak situs tidak punya og:image: poster diambil dari
        // twitter:image, atribut poster video, gambar konten pertama,
        // atau dibangun dari id player (FullPorner).
        val poster = resolveUrl(doc.selectFirst("meta[property=og:image]")?.attr("content"))
                ?.takeIf { !Regex("(?i)(?<![a-z])logo(?![a-z])").containsMatchIn(it) }
            ?: resolveUrl(doc.selectFirst("meta[name=twitter:image]")?.attr("content"))
                ?.takeIf { !Regex("(?i)(?<![a-z])logo(?![a-z])").containsMatchIn(it) }
            ?: resolveUrl(doc.selectFirst("video[poster]")?.attr("poster"))
            ?: Regex("""/player/([A-Za-z0-9]+)/\d+""").find(doc.html())
                ?.let {
                    "https://xiaoshenke.net/vid/" +
                        it.groupValues[1].reversed() + "/720/i"
                }
            ?: doc.select(
                "article img, .entry-content img, .post-content img, " +
                    ".video-player img, .player img, main img, img"
            ).firstNotNullOfOrNull { posterUrlOf(it) }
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
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            posterUrl = poster
            posterHeaders = mapOf("Referer" to "$mainUrl/")
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var doc = getDoc(data)
        if (name == "JavMost" && !doc.html().contains("select_part")) {
            runCatching { getDoc(data) }.getOrNull()
                ?.takeIf { it.html().contains("select_part") }
                ?.let { doc = it }
        }
        var found = false

        // Media langsung di <video><source> (FreePornVideos/KVS): tidak ada
        // extractor terdaftar untuk domainnya, jadi callback langsung.
        // Hanya source di dalam <video>, preview terkait tidak ikut.
        for (el in doc.select("video source[src]")) {
            val src = resolveUrl(el.attr("src")) ?: continue
            if (!src.contains(".mp4") && !src.contains(".m3u8")) continue
            val quality = el.attr("label").filter { it.isDigit() }.toIntOrNull()
                ?: com.lagradost.cloudstream3.utils.Qualities.Unknown.value
            callback(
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
            found = true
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
                try {
                    if (Regex("""(jsubindo|javsubindo|avsubindo)\.""").containsMatchIn(embed)) {
                        val page = app.get(embed, referer = data).text.replace("\\/", "/")
                        val origin = Regex("""https?://[^/]+""").find(embed)?.value.orEmpty()
                        for (match in Regex("""[^\s"'\\]+\.m3u8[^\s"'\\]*""").findAll(page)) {
                            val url = if (match.value.startsWith("http")) match.value
                                else origin + "/" + match.value.trimStart('/')
                            callback(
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
                            found = true
                        }
                    } else if (embed.contains("/e/")) {
                        if (loadExtractor(embed, data, subtitleCallback, callback)) {
                            found = true
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
        for (el in doc.select("iframe[src], embed[src]")) {
            val src = el.absUrl("src").ifEmpty { el.attr("src") }
            if (src.isBlank()) continue
            try {
                if (loadExtractor(src, data, subtitleCallback, callback)) found = true
            } catch (_: Throwable) {
            }
        }
        val embedRegex = Regex("""https?://[A-Za-z0-9.-]+/(?:e|embed|v|d)/[A-Za-z0-9_-]+""")
        val embedUrls = embedRegex.findAll(doc.html().replace("\\/", "/"))
            .map { it.value }.distinct().filter { !it.startsWith(mainUrl) }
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
                    callback(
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
                    found = true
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
                    callback(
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
                    found = true
                } catch (_: Throwable) {
                }
            }
        }
        // PornHD8K: tombol server memanggil /ajax/get_sources/<id>/<md5>
        // dengan md5(id + 6 karakter acak + garam tetap), jawabannya
        // playlist JWPlayer berisi tautan file.
        for (match in Regex("""loadEpisode\(\d+,\s*"([^"]+)"\)""")
            .findAll(doc.html()).distinctBy { it.groupValues[1] }) {
            try {
                val episodeId = match.groupValues[1]
                val random = (1..6).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }
                    .joinToString("")
                val hash = java.security.MessageDigest.getInstance("MD5")
                    .digest((episodeId + random + "98126avrbi6m49vd7shxkn985")
                        .toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val response = app.get(
                    "$mainUrl/ajax/get_sources/$episodeId/$hash" +
                        "?count=1&mobile=false&t=${System.currentTimeMillis() / 1000}",
                    referer = data,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest")
                ).text
                for (file in Regex(""""file"\s*:\s*"([^"]+)"""").findAll(response)) {
                    val url = file.groupValues[1].replace("\\/", "/")
                    if (loadExtractor(url, data, subtitleCallback, callback)) found = true
                }
            } catch (_: Throwable) {
            }
        }
        // SubindoJav mengacak alamat server di data-server-urls:
        // string dibalik, base64, lalu XOR kunci tetap dari script playernya.
        var encoded = doc.selectFirst("[data-server-urls]")?.attr("data-server-urls")
        if (encoded.isNullOrBlank()) {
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
                                        callback(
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
                                        found = true
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        }
                        if (loadExtractor(url, data, subtitleCallback, callback)) {
                            found = true
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        // JavHana: tombol server .servers button[data-id][data-kind].
        // hls: GET /play/<id>?json -> {r: playlist}; embed: /play/<id>
        // redirect ke host embed. data-preview kartu tidak disentuh.
        for (btn in doc.select(".servers button[data-id]")) {
            val playId = btn.attr("data-id")
            val kind = btn.attr("data-kind")
            if (playId.isBlank()) continue
            try {
                if (kind == "hls") {
                    val json = app.get(
                        "$mainUrl/play/$playId?json",
                        referer = data, interceptor = cfKiller
                    ).text
                    val playlist = Regex(""""r"\s*:\s*"([^"]+)"""")
                        .find(json)?.groupValues?.get(1)
                        ?.replace("\\/", "/")
                    val url = playlist?.takeIf { it.startsWith("http") }
                        ?: "$mainUrl/play/$playId"
                    callback(
                        com.lagradost.cloudstream3.utils.newExtractorLink(
                            source = name,
                            name = name,
                            url = url,
                            com.lagradost.cloudstream3.utils
                                .ExtractorLinkType.M3U8
                        ) {
                            this.referer = data
                            this.quality =
                                com.lagradost.cloudstream3.utils
                                    .Qualities.Unknown.value
                        }
                    )
                    found = true
                } else if (kind == "embed") {
                    val resp = app.get(
                        "$mainUrl/play/$playId",
                        referer = data, interceptor = cfKiller
                    )
                    val finalUrl = resp.url
                    if (finalUrl.startsWith("http") &&
                        !finalUrl.contains("/play/")
                    ) {
                        if (loadExtractor(finalUrl, data, subtitleCallback, callback)) {
                            found = true
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        // JavHDPorn: data-mpu dienkripsi RC4 berkunci turunan video-id
        // (salt beda untuk ver=2 saat enkripsi), hasil dekripsi base64
        // ganda menjadi token sources; POST video.<domain>/api/play/
        // {sources, ver} lalu respons data didekripsi cara yang sama
        // menjadi path embed.
        val mpu = doc.selectFirst("#video-player[data-mpu]")?.attr("data-mpu")
        val videoId = doc.selectFirst("[data-video-id]")?.attr("data-video-id")
        if (!mpu.isNullOrBlank() && !videoId.isNullOrBlank()) {
            try {
                val ver = doc.selectFirst("#video-player")?.attr("data-ver")
                    ?.takeIf { it.isNotBlank() } ?: "2"
                fun dex(data64: String, encrypt: Boolean): String {
                    val salt = if (ver == "2" && encrypt) "SyntaxError"
                        else "_0x58fe15"
                    val key = android.util.Base64.encodeToString(
                        (videoId + salt).toByteArray(),
                        android.util.Base64.NO_WRAP
                    ).reversed().toByteArray()
                    val input = android.util.Base64.decode(
                        data64.replace('-', '+').replace('_', '/')
                            .let { it + "=".repeat((4 - it.length % 4) % 4) },
                        android.util.Base64.DEFAULT
                    )
                    val sBox = IntArray(256) { it }
                    var j = 0
                    for (i in 0..255) {
                        j = (j + sBox[i] + key[i % key.size].toInt()) and 255
                        val tmp = sBox[i]; sBox[i] = sBox[j]; sBox[j] = tmp
                    }
                    var i2 = 0; var j2 = 0
                    val plain = ByteArray(input.size)
                    for (n in input.indices) {
                        i2 = (i2 + 1) and 255
                        j2 = (j2 + sBox[i2]) and 255
                        val tmp = sBox[i2]; sBox[i2] = sBox[j2]; sBox[j2] = tmp
                        plain[n] = (input[n].toInt() xor
                            sBox[(sBox[i2] + sBox[j2]) and 255]).toByte()
                    }
                    val inner = String(plain).trim()
                    return String(
                        android.util.Base64.decode(
                            inner.replace('-', '+').replace('_', '/')
                                .let { it + "=".repeat((4 - it.length % 4) % 4) },
                            android.util.Base64.DEFAULT
                        )
                    )
                }
                val sources = dex(mpu, true)
                val host = mainUrl.substringAfter("://")
                    .removePrefix("www.")
                val response = app.post(
                    "https://video.$host/api/play/",
                    data = mapOf("sources" to sources, "ver" to ver),
                    referer = data,
                    interceptor = cfKiller
                ).text
                val encData = Regex(""""data"\s*:\s*"([^"]+)"""")
                    .find(response)?.groupValues?.get(1)
                if (encData != null) {
                    val embedPath = dex(encData, false)
                    val embedUrl = if (embedPath.startsWith("http")) embedPath
                        else "https:$embedPath"
                    if (loadExtractor(embedUrl, data, subtitleCallback, callback)) {
                        found = true
                    }
                }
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
            val value = Regex("""YWRzMQo\s*=\s*"([^"]+)"""")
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
                                callback(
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
                                                "User-Agent" to desktopUa
                                            )
                                            this.quality =
                                                com.lagradost.cloudstream3.utils
                                                    .Qualities.Unknown.value
                                        }
                                )
                                found = true
                            }
                        }
                    } else if (loadExtractor(embed, data, subtitleCallback, callback)) {
                        found = true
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
                if (loadExtractor(url, data, subtitleCallback, callback)) found = true
            } catch (_: Throwable) {
            }
        }

        // LtxJav: halaman embed tidak memuat URL media. Sumber diambil
        // POST /p/t/<kode> {n, z:1}; respons biner IV(12) + AES-256-GCM
        // (kunci SHA-256(n|s)) berisi gzip JSON {m: teks playlist,
        // u: URL playlist cadangan}. Ada juga jalur JSON {"u": ...}.
        if (!found) {
            for (el in doc.select("iframe[src]")) {
                val embedUrl = resolveUrl(el.attr("src")) ?: continue
                if (!embedUrl.startsWith(mainUrl)) continue
                try {
                    var embedHtml = app.get(
                        embedUrl, referer = data, interceptor = cfKiller
                    ).text
                    if (!embedHtml.contains("const play")) {
                        // Kadang yang kembali shell bot-filter; coba sekali lagi.
                        embedHtml = app.get(
                            embedUrl, referer = data, interceptor = cfKiller
                        ).text
                    }
                    val playJson = Regex("""const play = (\{.*?\});""")
                        .find(embedHtml)?.groupValues?.get(1) ?: continue
                    val code = Regex(""""s"\s*:\s*"([^"]+)"""")
                        .find(playJson)?.groupValues?.get(1) ?: continue
                    val token = Regex(""""n"\s*:\s*"([^"]+)"""")
                        .find(playJson)?.groupValues?.get(1) ?: continue
                    val resp = app.post(
                        "$mainUrl/p/t/$code",
                        headers = mapOf("Origin" to mainUrl),
                        referer = embedUrl,
                        json = mapOf("n" to token, "z" to 1),
                        interceptor = cfKiller
                    )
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
                        ?.let { candidates.add(it) }
                    Regex("""https?://[^\s"'\\]+\.m3u8[^\s"'\\]*""")
                        .findAll(jsonText.replace("\\/", "/"))
                        .forEach { candidates.add(it.value) }
                    for (url in candidates.distinct()) {
                        callback(
                            com.lagradost.cloudstream3.utils.newExtractorLink(
                                source = name,
                                name = name,
                                url = url,
                                com.lagradost.cloudstream3.utils
                                    .ExtractorLinkType.M3U8
                            ) {
                                this.referer = embedUrl
                                this.headers = mapOf("Origin" to mainUrl)
                                this.quality =
                                    com.lagradost.cloudstream3.utils
                                        .Qualities.Unknown.value
                            }
                        )
                        found = true
                    }
                } catch (_: Throwable) {
                }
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
