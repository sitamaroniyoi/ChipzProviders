package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavHDPornPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("JavHDPorn", "https://www.javhdporn.net", "en", listOf("/category/uncensored" to "Uncensored", "/category/decensored" to "Decensored", "/category/uncensored/fc2-ppv" to "FC2 PPV", "/category/censored/english-subtitle" to "English Subtitle", "/category/amateur" to "Amateur", "/category/uncensored/tokyo-hot" to "Tokyo Hot")))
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
