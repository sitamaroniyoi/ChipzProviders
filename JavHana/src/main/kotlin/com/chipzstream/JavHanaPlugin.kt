package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavHanaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("JavHana", "https://javhana.com", "id", listOf("/id/uncensored-leak/ltx" to "LTX Decensored", "/id/uncensored-leak" to "Uncensored Leak", "/id/uncensored" to "Tanpa Sensor", "/id/genre/anal" to "Anal", "/id/genre/payudara-besar" to "Payudara Besar", "/id/genre/creampie" to "Creampie", "/id/genre/ntr" to "NTR"), "/id/videos"))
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
