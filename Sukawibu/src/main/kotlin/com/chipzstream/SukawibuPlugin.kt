package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SukawibuPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "Sukawibu",
                "https://sukawibu.com",
                "id",
                listOf(
                    "/category/jav-sub-indo" to "Sub Indo",
                    "/tag/anal" to "Anal",
                    "/tag/big-ass" to "Big Ass",
                    "/tag/big-tits" to "Big Tits"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
