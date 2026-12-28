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
                    "/category/english-subbed" to "English Subbed",
                    "/category/jav-uncensored" to "Uncensored",
                    "/most-watched-rank" to "Populer"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
