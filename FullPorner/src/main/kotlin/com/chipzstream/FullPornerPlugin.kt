package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FullPornerPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "FullPorner",
                "https://fullporner.com",
                "en",
                listOf(
                    "/category/anal" to "Anal",
                    "/category/big-ass" to "Big Ass",
                    "/category/big-tits" to "Big Tits"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
