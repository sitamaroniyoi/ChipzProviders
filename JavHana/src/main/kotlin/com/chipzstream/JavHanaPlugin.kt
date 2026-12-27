package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavHanaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("JavHana", "https://javhana.com", "id", listOf("/id/uncensored-leak/ltx" to "LTX Decensored", "/id/uncensored-leak" to "Uncensored Leak", "/id/uncensored" to "Tanpa Sensor", "/id/genre/anal" to "Anal", "/id/genre/payudara-besar" to "Payudara Besar", "/id/genre/creampie" to "Creampie", "/id/genre/ntr" to "NTR"), "/id/videos"))
        registerCommonExtractors(this)
    }
}
