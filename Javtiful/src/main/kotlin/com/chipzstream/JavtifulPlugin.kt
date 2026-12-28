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
                    "/search?q=anal" to "Anal",
                    "/search?q=big+ass" to "Big Ass",
                    "/category/big-tits" to "Big Tits"
                ),
                "/videos"
            )
        )
        registerCommonExtractors(this)
    }
}
