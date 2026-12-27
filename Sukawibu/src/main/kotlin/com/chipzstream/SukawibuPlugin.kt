package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SukawibuPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("Sukawibu", "https://sukawibu.com", "id", listOf("/category/jav-sub-indo/" to "JAV Sub Indo", "/category/bokep-indo/" to "Bokep Indo")))
        registerCommonExtractors(this)
    }
}
