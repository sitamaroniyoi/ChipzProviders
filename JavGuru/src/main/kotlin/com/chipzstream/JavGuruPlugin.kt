package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavGuruPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "JavGuru",
                "https://jav.guru",
                "en",
                listOf(
                    "/most-watched-rank" to "Populer",
                    "/category/jav-uncensored" to "Uncensored",
                    "/category/english-subbed" to "English Sub",
                    "/tag/anal" to "Anal",
                    "/tag/big-ass" to "Big Ass",
                    "/tag/big-tits" to "Big Tits"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
