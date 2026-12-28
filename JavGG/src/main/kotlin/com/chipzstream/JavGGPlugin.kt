package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavGGPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "JavGG",
                "https://javgg.net",
                "en",
                listOf(
                    "/tag/ltx-demosaic" to "LTX Uncensored",
                    "/tag/uncensored-leak" to "Uncensored",
                    "/tag/reduce-mosaic" to "Reducing Mosaic",
                    "/tag/english-subtitle" to "English Sub",
                    "/genre/anal" to "Anal",
                    "/genre/big-ass" to "Big Ass",
                    "/genre/big-tits" to "Big Tits"
                ),
                "/new-post"
            )
        )
        registerCommonExtractors(this)
    }
}
