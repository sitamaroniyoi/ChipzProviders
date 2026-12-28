package com.chipzstream

import com.lagradost.cloudstream3.app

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

// Byse Frontend SPA (bysebuho.com, byseraguci.com, mirror byse*.com):
// details -> settings -> captcha proof-of-work (bila diminta) ->
// POST playback terenkripsi AES-256-GCM. Alur GET playback lama sudah
// ditolak server (405), jadi extractor ini mengikuti alur browser
// player saat ini, dengan fallback GET untuk mirror lama.
open class ByseExtractor : com.lagradost.cloudstream3.utils.ExtractorApi() {
    override var name = "Byse"
    override var mainUrl = "https://byse.sx"
    override val requiresReferer = true

    private fun b64UrlDecode(s: String): ByteArray {
        val fixed = s.replace('-', '+').replace('_', '/')
        val pad = (4 - fixed.length % 4) % 4
        return android.util.Base64.decode(
            fixed + "=".repeat(pad),
            android.util.Base64.DEFAULT
        )
    }

    private fun originOf(url: String): String {
        val uri = java.net.URI(url)
        return "${uri.scheme}://${uri.host}"
    }

    private fun codeOf(url: String): String {
        val path = java.net.URI(url).path.orEmpty().trimEnd('/')
        return path.substringAfterLast('/')
    }

    // Proof-of-work captcha Byse: hash kustom 512 blok, port dari
    // bundle pow player. Difficulty belasan bit, selesai beberapa detik.
    private fun rotl(x: UInt, n: Int): UInt = (x shl n) or (x shr (32 - n))

    private fun mix(s: UIntArray) {
        s[0] = s[0] + s[1]
        s[3] = rotl(s[3] xor s[0], 16)
        s[2] = s[2] + s[3]
        s[1] = rotl(s[1] xor s[2], 12)
        s[0] = s[0] + s[1]
        s[3] = rotl(s[3] xor s[0], 8)
        s[2] = s[2] + s[3]
        s[1] = rotl(s[1] xor s[2], 7)
    }

    private fun powDigest(bytes: ByteArray): UIntArray {
        val block = 512
        val mask = block - 1
        val state = uintArrayOf(1779033703u, 3144134277u, 1013904242u, 2773480762u)
        for (b in bytes) {
            state[0] = state[0] + (b.toInt() and 255).toUInt()
            state[0] = rotl(state[0], 7)
            mix(state)
        }
        repeat(8) { mix(state) }
        val table = UIntArray(block)
        for (i in 0 until block) {
            mix(state)
            table[i] = state[0] xor state[2]
        }
        repeat(2) {
            for (i in 0 until block) {
                var value = table[i] + table[(table[i] and mask.toUInt()).toInt()]
                value = rotl(value, 13)
                value = value xor (table[(i + 1) and mask] * 2654435761u)
                table[i] = value
                state[0] = state[0] xor value
                mix(state)
            }
        }
        val words = UIntArray(8)
        val width = block / 8
        for (i in 0 until 8) {
            mix(state)
            var acc = state[0]
            val base = i * width
            for (j in 0 until width) {
                val value = table[base + j]
                acc = acc + value
                acc = rotl(acc, 5)
                acc = acc xor (value * 2246822519u)
            }
            words[i] = acc xor state[2]
        }
        return words
    }

    private fun zeroBits(words: UIntArray): Int {
        var total = 0
        for (w in words) {
            if (w == 0u) {
                total += 32
                continue
            }
            return total + w.countLeadingZeroBits()
        }
        return total
    }

    private fun solvePow(nonce: String, difficulty: Int): String? {
        if (difficulty <= 0 || difficulty > 24) return null
        val deadline = System.currentTimeMillis() + 25_000
        var counter = 0L
        while (true) {
            repeat(512) {
                val input = "$nonce:$counter"
                    .toByteArray(Charsets.US_ASCII)
                if (zeroBits(powDigest(input)) >= difficulty) {
                    return counter.toString()
                }
                counter++
            }
            if (System.currentTimeMillis() > deadline) return null
        }
    }

    override suspend fun getUrl(
        url: String,
        referer: String?
    ): List<com.lagradost.cloudstream3.utils.ExtractorLink>? {
        val base = runCatching { originOf(url) }.getOrNull() ?: return null
        val code = runCatching { codeOf(url) }.getOrNull().orEmpty()
        if (code.isBlank()) return null

        val detailsText = runCatching {
            app.get("$base/api/videos/$code/embed/details").text
        }.getOrNull() ?: return null
        val embedFrameUrl = runCatching {
            org.json.JSONObject(detailsText).optString("embed_frame_url")
        }.getOrNull().orEmpty()
        if (!embedFrameUrl.startsWith("http")) return null

        val embedBase = runCatching { originOf(embedFrameUrl) }.getOrNull() ?: return null
        val embedCode = runCatching { codeOf(embedFrameUrl) }.getOrNull().orEmpty()
        if (embedCode.isBlank()) return null
        val api = "$embedBase/api/videos/$embedCode/embed"
        val embedHost = runCatching { java.net.URI(base).host.orEmpty() }
            .getOrDefault("")
        val headers = mapOf(
            "Accept" to "*/*",
            "Accept-Language" to "en-US,en;q=0.5",
            "Origin" to embedBase,
            "Referer" to embedFrameUrl,
            "X-Embed-Origin" to embedHost,
            "X-Embed-Referer" to url,
            "X-Embed-Parent" to url,
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin"
        )

        var captchaToken: String? = null
        val captchaRequired = runCatching {
            org.json.JSONObject(
                app.get("$api/settings", headers = headers).text
            ).optBoolean("captcha_required", false)
        }.getOrDefault(false)
        if (captchaRequired) {
            val challenge = runCatching {
                org.json.JSONObject(
                    app.post(
                        "$api/captcha",
                        headers = headers,
                        json = emptyMap<String, Any>()
                    ).text
                )
            }.getOrNull()
            val nonce = challenge?.optString("pow_nonce").orEmpty()
            val difficulty = challenge?.optInt("pow_difficulty", 0) ?: 0
            val powToken = challenge?.optString("pow_token").orEmpty()
            val solution = if (nonce.isNotBlank()) {
                runCatching { solvePow(nonce, difficulty) }.getOrNull()
            } else null
            if (solution != null && powToken.isNotBlank()) {
                captchaToken = runCatching {
                    org.json.JSONObject(
                        app.post(
                            "$api/captcha/verify",
                            headers = headers,
                            json = mapOf(
                                "pow_token" to powToken,
                                "solution" to solution
                            )
                        ).text
                    ).optString("token").takeIf { it.isNotBlank() }
                }.getOrNull()
            }
        }

        val playbackHeaders = if (captchaToken != null) {
            headers + ("X-Captcha-Token" to captchaToken)
        } else headers
        var playbackText = runCatching {
            app.post(
                "$api/playback",
                headers = playbackHeaders,
                json = mapOf("fingerprint" to emptyMap<String, Any>())
            ).text
        }.getOrNull().orEmpty()
        if (!playbackText.contains("\"playback\"")) {
            // Mirror lama: GET playback tanpa captcha.
            playbackText = runCatching {
                app.get("$api/playback", headers = headers).text
            }.getOrNull().orEmpty()
        }

        val playback = runCatching {
            org.json.JSONObject(playbackText).optJSONObject("playback")
        }.getOrNull() ?: return null
        val keyParts = playback.optJSONArray("key_parts") ?: return null
        if (keyParts.length() < 2) return null
        val version = playback.optInt("version", 1)
        val keyBytes = if (keyParts.length() >= 30 && version in 1..20) {
            b64UrlDecode(keyParts.getString(version - 1)) +
                b64UrlDecode(keyParts.getString(30 - version))
        } else {
            b64UrlDecode(keyParts.getString(0)) +
                b64UrlDecode(keyParts.getString(1))
        }
        val ivBytes = b64UrlDecode(playback.getString("iv"))
        val cipherBytes = b64UrlDecode(playback.getString("payload"))

        val plainBytes = runCatching {
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            val keySpec = javax.crypto.spec.SecretKeySpec(keyBytes, "AES")
            val gcmSpec = javax.crypto.spec.GCMParameterSpec(128, ivBytes)
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, keySpec, gcmSpec)
            cipher.doFinal(cipherBytes)
        }.getOrNull() ?: return null

        val jsonStr = String(plainBytes, Charsets.UTF_8).removePrefix("\uFEFF")
        val sources = runCatching {
            org.json.JSONObject(jsonStr).optJSONArray("sources")
        }.getOrNull() ?: return null

        val links = mutableListOf<com.lagradost.cloudstream3.utils.ExtractorLink>()
        val seen = mutableSetOf<String>()
        for (i in 0 until sources.length()) {
            val item = sources.optJSONObject(i) ?: continue
            val streamUrl = item.optString("url").trim()
            if (!streamUrl.startsWith("http") || !seen.add(streamUrl)) continue
            val label = item.optString("label").trim()
            val height = item.optInt("height", 0)
            val quality = if (height > 0) height
                else label.filter { it.isDigit() }.toIntOrNull()
                ?: com.lagradost.cloudstream3.utils.Qualities.Unknown.value
            val linkName = if (label.isNotBlank()) "$name $label" else name
            links.add(
                com.lagradost.cloudstream3.utils.newExtractorLink(
                    source = name,
                    name = linkName,
                    url = streamUrl,
                    if (streamUrl.contains(".mp4", ignoreCase = true) &&
                        !streamUrl.contains(".m3u8", ignoreCase = true)
                    ) {
                        com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                    } else {
                        com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
                    }
                ) {
                    this.referer = "$base/"
                    this.quality = quality
                }
            )
        }
        return links.ifEmpty { null }
    }
}

class Bysebuho : ByseExtractor() {
    override var name = "ByseBuho"
    override var mainUrl = "https://bysebuho.com"
}

class Byseraguci : ByseExtractor() {
    override var name = "Byseraguci"
    override var mainUrl = "https://byseraguci.com"
}

open class EarnsharingEmbed : com.lagradost.cloudstream3.utils.ExtractorApi() {
    override var name = "Earnsharing"
    override var mainUrl = "https://earnsharing-embed.com"
    override val requiresReferer = true

    private val browserUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    // Konstanta kunci & prefix IV diverifikasi langsung dari
    // https://earnsharing-embed.com/assets/index-Chp15_9Z.js (class oo).
    private val keyHex = "1d54a1d53c1d56e1d6811d53c1d6831d"
    private val ivPrefixHex = "1f5101f5dd1f5111f6aa1f6e126a1"

    private fun hexToBytes(hex: String): ByteArray {
        val clean = if (hex.length % 2 != 0) "0$hex" else hex
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    private fun buildIvBytes(hostname: String): ByteArray {
        val hostHex = bytesToHex(hostname.lowercase().toByteArray(Charsets.UTF_8))
        val ivHex = (ivPrefixHex + hostHex).take(32).padEnd(32, '0')
        return hexToBytes(ivHex)
    }

    private fun aesCbc(mode: Int, input: ByteArray, hostname: String): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        val keySpec = javax.crypto.spec.SecretKeySpec(hexToBytes(keyHex), "AES")
        val ivSpec = javax.crypto.spec.IvParameterSpec(buildIvBytes(hostname))
        cipher.init(mode, keySpec, ivSpec)
        return cipher.doFinal(input)
    }

    // Normalisasi URL Ye(t) dari bundle index-Chp15_9Z.js.
    private fun normalizeStreamUrl(rawUrl: String): String {
        val esRegex = Regex("""/c[a-z0-9]{8}(?=/(?:play|dl|mp4)/)""")
        val nsRegex = Regex(
            """^((?:https?://[^/?#]+)?/r1/[a-z][a-z0-9-]{0,62}/[a-z0-9][a-z0-9-]{0,31}/[1-9]\d{0,18}/[1-9]\d{0,18}/[a-z0-9]{1,16}/[A-Za-z0-9]{1,64}/hls/c[a-z0-9]{8}/[A-Za-z0-9_-]{43}/)(?=[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$)"""
        )
        return rawUrl
            .replace(esRegex, "")
            .replace(nsRegex, "$1storage/")
    }

    override suspend fun getUrl(
        url: String,
        referer: String?
    ): List<com.lagradost.cloudstream3.utils.ExtractorLink>? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val hostname = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val slug = uri.path.orEmpty().trimEnd('/').substringAfterLast('/')
        if (slug.isBlank()) return null

        val encSlugHex = runCatching {
            bytesToHex(
                aesCbc(
                    javax.crypto.Cipher.ENCRYPT_MODE,
                    slug.toByteArray(Charsets.UTF_8),
                    hostname
                )
            )
        }.getOrNull() ?: return null

        val apiUrl = "https://$hostname/api/stream/tracking?c=$encSlugHex&transport=body"
        val res = runCatching {
            app.get(
                apiUrl,
                headers = mapOf(
                    "Accept" to "application/json, text/plain, */*",
                    "Referer" to url,
                    "User-Agent" to browserUa
                )
            )
        }.getOrNull() ?: return null

        val trackingHex = res.headers["x-tracking"]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: runCatching {
                org.json.JSONObject(res.text).optString("tracking").trim()
            }.getOrNull().orEmpty()
        if (trackingHex.isBlank()) return null

        val decryptedJson = runCatching {
            String(
                aesCbc(
                    javax.crypto.Cipher.DECRYPT_MODE,
                    hexToBytes(trackingHex),
                    hostname
                ),
                Charsets.UTF_8
            )
        }.getOrNull() ?: return null

        val streamObj = runCatching {
            org.json.JSONObject(decryptedJson).optJSONObject("stream")
        }.getOrNull() ?: return null

        // Utamakan hls / hls_alt / direct terlebih dahulu sebelum tiktok / tiktok_alt.
        val order = listOf("hls", "hls_alt", "direct", "tiktok", "tiktok_alt")
        val links = mutableListOf<com.lagradost.cloudstream3.utils.ExtractorLink>()
        val seen = mutableSetOf<String>()
        for (key in order) {
            val raw = streamObj.optString(key).trim()
            if (!raw.startsWith("http")) continue
            val finalStreamUrl = normalizeStreamUrl(raw)
            if (!seen.add(finalStreamUrl)) continue
            links.add(
                com.lagradost.cloudstream3.utils.newExtractorLink(
                    source = name,
                    name = "$name ($key)",
                    url = finalStreamUrl,
                    if (finalStreamUrl.contains(".mp4", ignoreCase = true) &&
                        !finalStreamUrl.contains(".m3u8", ignoreCase = true)
                    ) {
                        com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                    } else {
                        com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8
                    }
                ) {
                    this.referer = "https://$hostname/"
                    this.headers = mapOf(
                        "Origin" to "https://$hostname",
                        "Referer" to "https://$hostname/"
                    )
                    this.quality = com.lagradost.cloudstream3.utils.Qualities.Unknown.value
                }
            )
        }
        return links.ifEmpty { null }
    }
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

class Dooood : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://dooood.com"
}

class DoodWf : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://dood.wf"
}

class Bingezove : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://bingezove.com"
    override val requiresReferer = false
}

class Ryderjet : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://ryderjet.com"
    override val requiresReferer = false
}

class Vidhidepre : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://vidhidepre.com"
    override val requiresReferer = false
}

class FilemoonSx : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var mainUrl = "https://filemoon.sx"
    override val requiresReferer = false
}

class StreamtapeTo : com.lagradost.cloudstream3.extractors.StreamTape() {
    override var mainUrl = "https://streamtape.to"
}

// Host dood era lama di HDPorn92 (uploadan 2021-2022): d0000d 4 nol,
// dood.pm, dood.sh. Pola sama dengan D000d/Dooood/DoodWf.
class D0000d : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://d0000d.com"
}

class DoodPm : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://dood.pm"
}

class DoodSh : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://dood.sh"
}

// Domain Dood terbaru: embed lama d0000d.com sekarang redirect ke sini.
class Playmogo : com.lagradost.cloudstream3.extractors.DoodLaExtractor() {
    override var mainUrl = "https://playmogo.com"
}

class Javclan : com.lagradost.cloudstream3.extractors.VidhideExtractor() {
    override var name = "Javclan"
    override var mainUrl = "https://javclan.com"
}

// Registrasi tunggal untuk semua provider berbasis GenericProvider:
// daftar superset (termasuk extractor yang dulu hanya ada di satu
// provider, mis. Bingezove dan domain Dood lama) supaya host mirror
// lama tetap bisa diputar dari provider mana pun.
fun registerCommonExtractors(
    plugin: com.lagradost.cloudstream3.plugins.Plugin
) {
    plugin.registerExtractorAPI(EmTurbovid())
    plugin.registerExtractorAPI(
        com.lagradost.cloudstream3.extractors.StreamTape()
    )
    plugin.registerExtractorAPI(WatchAdsOnTape())
    plugin.registerExtractorAPI(Fc2Stream())
    plugin.registerExtractorAPI(Luminscdn())
    plugin.registerExtractorAPI(Bysebuho())
    plugin.registerExtractorAPI(My3cloud())
    plugin.registerExtractorAPI(Streamhx())
    plugin.registerExtractorAPI(Kamehaus())
    plugin.registerExtractorAPI(Streamget())
    plugin.registerExtractorAPI(Streamvid())
    plugin.registerExtractorAPI(Morencius())
    plugin.registerExtractorAPI(Minochinos())
    plugin.registerExtractorAPI(Dingtezuni())
    plugin.registerExtractorAPI(D000d())
    plugin.registerExtractorAPI(StreamtapeXyz())
    plugin.registerExtractorAPI(Dooood())
    plugin.registerExtractorAPI(DoodWf())
    plugin.registerExtractorAPI(Bingezove())
    plugin.registerExtractorAPI(Ryderjet())
    plugin.registerExtractorAPI(Vidhidepre())
    plugin.registerExtractorAPI(FilemoonSx())
    plugin.registerExtractorAPI(StreamtapeTo())
    plugin.registerExtractorAPI(D0000d())
    plugin.registerExtractorAPI(DoodPm())
    plugin.registerExtractorAPI(DoodSh())
    plugin.registerExtractorAPI(Playmogo())
    plugin.registerExtractorAPI(Javclan())
    plugin.registerExtractorAPI(Byseraguci())
    plugin.registerExtractorAPI(EarnsharingEmbed())
}
