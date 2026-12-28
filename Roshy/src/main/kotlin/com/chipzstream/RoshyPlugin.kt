package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class RoshyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "Roshy",
                "https://roshy.tv",
                "en",
                listOf(
                    "/category/english-sub-17+decensored-8" to "Eng Sub + Decensored",
                    "/category/english-sub" to "English Sub",
                    "/category/anal" to "Anal",
                    "/category/big-ass" to "Big Ass",
                    "/category/big-tits" to "Big Tits"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
