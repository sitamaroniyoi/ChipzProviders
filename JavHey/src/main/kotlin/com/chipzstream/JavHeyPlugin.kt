package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavHeyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("JavHey", "https://javhey.com", "id", listOf("/videos/jav-sub-indo" to "JAV Sub Indo", "/videos/paling-dilihat" to "Paling Dilihat", "/videos/top-rating" to "Top Rating")))
        registerCommonExtractors(this)
    }
}
