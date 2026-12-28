package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class JavtifulPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "Javtiful",
                "https://javtiful.com",
                "en",
                listOf(
                    "/uncensored" to "Uncensored",
                    "/ai-uncensored" to "AI Uncensored",
                    "/category/amateur" to "Amateur",
                    "/category/big-tits" to "Big Tits",
                    "/category/beautiful-girl" to "Beautiful Girl",
                    "/category/married-woman" to "Married Woman",
                    "/category/mature-woman" to "Mature Woman",
                    "/category/drama" to "Drama"
                )
            )
        )
        registerCommonExtractors(this)
    }
}
