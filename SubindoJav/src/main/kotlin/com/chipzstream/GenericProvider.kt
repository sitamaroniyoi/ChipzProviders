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
    private val categories: List<Pair<String, String>> = emptyList()
) : MainAPI() {
    override val supportedTypes = setOf(TvType.NSFW)
    override val hasMainPage = true
    private val cfKiller = CloudflareKiller()

    override val mainPage = mainPageOf(
        mainUrl to "Terbaru",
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

    private fun Element.toSearchResponse(): SearchResponse? {
        val link = if (tagName() == "a") this else selectFirst("a[href]") ?: return null
        val href = link.absUrl("href").ifEmpty { link.attr("href") }
        if (href.isEmpty() || href == mainUrl || href == "$mainUrl/") return null
        if (listOf("/category/", "/tag/", "/genre/", "/page/").any { href.contains(it) }) return null
        val img = selectFirst("img")
        val title = img?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: link.attr("title").takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, .title")?.text()?.takeIf { it.isNotBlank() }
            ?: return null
        // data-original/data-src bukan atribut URL standar, jadi absUrl()
        // mengembalikan kosong untuk path relatif (poster PornHD8K hilang).
        val poster = img?.let {
            resolveUrl(it.attr("data-original"))
                ?: resolveUrl(it.attr("data-src"))
                ?: resolveUrl(it.attr("src"))
        }
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            posterUrl = poster
        }
    }

    private fun Document.toSearchResponses(): List<SearchResponse> {
        val items = select(
            "div.post, article.post, article, div.item, div.video-item, " +
                "div.thumb, div.card, div.video-card, li.post, div.movie-item, div.entry"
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
        val encoded = doc.selectFirst("[data-server-urls]")?.attr("data-server-urls")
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
                            val page = app.get(url, referer = data).text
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
                                    if (plain.startsWith("http")) {
                                        callback(
                                            com.lagradost.cloudstream3.utils
                                                .newExtractorLink(
                                                    source = name,
                                                    name = name,
                                                    url = plain,
                                                    com.lagradost.cloudstream3.utils
                                                        .ExtractorLinkType.M3U8
                                                ) {
                                                    this.referer = url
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
        // Server yang disembunyikan di JSON script (Roshy: kamehaus.net/e/...)
        // atau ditaruh sebagai tautan biasa (JavHey, JavSubIndo).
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
