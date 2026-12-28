package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class NJavPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(NJavProvider())
    }
}
