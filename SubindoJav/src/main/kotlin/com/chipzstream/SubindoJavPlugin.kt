package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SubindoJavPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("SubindoJav", "https://subindojav.com", "id", listOf("/category/jav-sub-indo" to "JAV Sub Indo")))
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
