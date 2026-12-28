package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavHeyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "JavHey",
                "https://javhey.com",
                "id",
                listOf(
                    "/videos/paling-dilihat" to "Populer",
                    "/videos/jav-sub-indo" to "Sub Indo"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
