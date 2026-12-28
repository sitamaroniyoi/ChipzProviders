package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PornHD8KPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(
            GenericProvider(
                "PornHD8K",
                "https://en.pornhd8k.me",
                "en",
                listOf(
                    "/tag/anal" to "Anal",
                    "/tag/big-ass" to "Big Ass",
                    "/tag/big-tits" to "Big Tits"
                ),
                "/porn-hd-videos"
            )
        )
        registerCommonExtractors(this)
    }
}
