package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavMostPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "JavMost",
                "https://www.javmost.ws",
                "en",
                listOf(
                    "/topweek" to "Populer",
                    "/category/uncensor" to "Uncensored",
                    "/category/Anal" to "Anal",
                    "/category/Big%20Ass" to "Big Ass",
                    "/category/Big%20Tits" to "Big Tits"
                ),
                "/release/new"
            )
        )
        registerCommonExtractors(this)
    }
}
