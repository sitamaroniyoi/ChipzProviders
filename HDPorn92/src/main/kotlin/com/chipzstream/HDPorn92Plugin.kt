package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HDPorn92Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("HDPorn92", "https://hdporn92.com", "en", listOf("/category/adulttime/" to "AdultTime", "/category/21-sextury/" to "21 Sextury", "/category/5kporn/" to "5K Porn", "/category/allanal/" to "All Anal", "/category/18-eighteen/" to "18 Eighteen", "/category/50-plus-milfs/" to "50 Plus MILFs")))
        registerCommonExtractors(this)
    }
}
