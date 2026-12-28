package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LtxJavPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "LtxJav",
                "https://ltxjav.com",
                "en",
                listOf(
                    "/videos?sort=views" to "Populer",
                    "/videos?category=ltx-restored" to "LTX Uncensored",
                    "/videos?category=uncensored" to "Uncensored",
                    "/videos?tag=anal" to "Anal",
                    "/videos?tag=big-ass" to "Big Ass",
                    "/videos?tag=big-tits" to "Big Tits"
                ),
                "/videos"
            )
        )
        registerCommonExtractors(this)
    }
}
