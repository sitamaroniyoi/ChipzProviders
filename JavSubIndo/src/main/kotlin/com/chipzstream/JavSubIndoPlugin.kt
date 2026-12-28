package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavSubIndoPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "JavSubIndo",
                "https://javsubindo.cc",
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
