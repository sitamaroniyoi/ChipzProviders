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
}
