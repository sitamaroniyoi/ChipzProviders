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
                    "/tag/english-subtitle" to "English Subtitle",
                    "/tag/uncensored-leak" to "Uncensored Leak",
                    "/tag/reduce-mosaic" to "Reduce Mosaic",
                    "/new-post" to "Terbaru",
                    "/tag/censored" to "Censored",
                    "/tag/chinese-subtitle" to "Chinese Subtitle"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
