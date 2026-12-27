package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PornHD8KPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("PornHD8K", "https://en8.pornhd8k.me", "en", listOf("/category/brazzers" to "Brazzers", "/category/bangbros-clips" to "BangBros", "/category/fakehub-originals" to "FakeHub", "/category/crazy-asian-gfs" to "Crazy Asian GFs", "/category/latina-sex-tapes" to "Latina Sex Tapes", "/category/big-tits-at-school" to "Big Tits at School")))
        registerExtractorAPI(EmTurbovid())
        registerExtractorAPI(com.lagradost.cloudstream3.extractors.StreamTape())
        registerExtractorAPI(WatchAdsOnTape())
        registerExtractorAPI(Fc2Stream())
        registerExtractorAPI(Luminscdn())
        registerExtractorAPI(Bysebuho())
        registerExtractorAPI(My3cloud())
        registerExtractorAPI(Streamhx())
        registerExtractorAPI(Kamehaus())
        registerExtractorAPI(Streamget())
        registerExtractorAPI(Streamvid())
    }
}
