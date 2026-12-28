package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavHanaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "JavHana",
                "https://javhana.com",
                "id",
                listOf(
                    "/id/uncensored-leak/ltx" to "LTX Uncensored",
                    "/id/uncensored-leak" to "Uncensored",
                    "/id/genre/anal" to "Anal",
                    "/id/genre/big-ass" to "Big Ass",
                    "/id/genre/payudara-besar" to "Big Tits"
                ),
                "/id/videos"
            )
        )
        registerCommonExtractors(this)
    }
}
