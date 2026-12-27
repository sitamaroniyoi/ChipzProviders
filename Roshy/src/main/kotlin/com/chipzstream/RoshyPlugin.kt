package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class RoshyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("Roshy", "https://roshy.tv", "en", listOf("/category/big-tits/" to "Big Tits", "/category/married-woman/" to "Married Woman", "/category/beautiful-girl/" to "Beautiful Girl", "/category/cheating-wife/" to "Cheating Wife", "/category/mature-woman/" to "Mature Woman", "/category/drama/" to "Drama")))
        registerCommonExtractors(this)
    }
}
