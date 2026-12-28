package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FreePornVideosPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "FreePornVideos",
                "https://www.freepornvideos.xxx",
                "en",
                listOf(
                    "/most-popular/" to "Populer",
                    "/categories/anal/" to "Anal",
                    "/categories/big-ass/" to "Big Ass",
                    "/categories/big-tits/" to "Big Tits"
                ),
                "/latest-updates/"
            )
        )
        registerCommonExtractors(this)
    }
}
