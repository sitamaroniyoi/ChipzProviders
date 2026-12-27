package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FullPornerPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("FullPorner", "https://fullporner.com", "en", listOf("/category/anal" to "Anal", "/category/big-tits" to "Big Tits", "/category/blowjob" to "Blowjob", "/category/bukkake" to "Bukkake", "/category/big-ass" to "Big Ass", "/category/babe" to "Babe")))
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
