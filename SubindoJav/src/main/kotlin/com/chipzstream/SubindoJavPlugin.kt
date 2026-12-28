package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SubindoJavPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "SubindoJav",
                "https://subindojav.com",
                "id",
                listOf(
                    "/category/jav-sub-indo" to "Sub Indo",
                    "/tag/anal" to "Anal",
                    "/tag/big-tits" to "Big Tits"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
