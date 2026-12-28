package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HDPorn92Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "HDPorn92",
                "https://hdporn92.com",
                "en",
                listOf(
                    "/?filter=most-viewed" to "Populer",
                    "/category/allanal" to "Anal",
                    "/?s=big+ass" to "Big Ass",
                    "/?s=big+tits" to "Big Tits"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
