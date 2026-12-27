package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LtxJavPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("LtxJav", "https://ltxjav.com", "en", listOf("/videos?category=ltx-restored" to "LTX Restored", "/videos?category=uncensored" to "Uncensored", "/videos?tag=anal" to "Anal", "/videos?cat=amateur" to "Amateur", "/videos?cat=drama" to "Drama", "/videos?cat=chinese-av" to "Chinese AV", "/videos?cat=korean-av" to "Korean AV"), "/videos"))
        registerExtractorAPI(EmTurbovid())
        registerExtractorAPI(com.lagradost.cloudstream3.extractors.StreamTape())
        registerExtractorAPI(WatchAdsOnTape())
        registerExtractorAPI(Fc2Stream())
        registerExtractorAPI(Luminscdn())
        registerExtractorAPI(Bysebuho())
        registerExtractorAPI(My3cloud())
        registerExtractorAPI(Streamhx())
        registerExtractorAPI(Kamehaus())
        registerExtractorAPI(Streamget())
        registerExtractorAPI(Streamvid())
        registerExtractorAPI(Morencius())
        registerExtractorAPI(Minochinos())
        registerExtractorAPI(Dingtezuni())
        registerExtractorAPI(D000d())
        registerExtractorAPI(StreamtapeXyz())
    }
}
