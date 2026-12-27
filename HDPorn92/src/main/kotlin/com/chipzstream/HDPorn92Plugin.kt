package com.chipzstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HDPorn92Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(GenericProvider("HDPorn92", "https://hdporn92.com", "en", listOf("/category/adulttime/" to "AdultTime", "/category/21-sextury/" to "21 Sextury", "/category/5kporn/" to "5K Porn", "/category/allanal/" to "All Anal", "/category/18-eighteen/" to "18 Eighteen", "/category/50-plus-milfs/" to "50 Plus MILFs")))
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
        registerExtractorAPI(Morencius())
        registerExtractorAPI(Minochinos())
        registerExtractorAPI(Dingtezuni())
        registerExtractorAPI(D000d())
        registerExtractorAPI(StreamtapeXyz())
        registerExtractorAPI(Dooood())
        registerExtractorAPI(DoodWf())
        registerExtractorAPI(Bingezove())
        registerExtractorAPI(Ryderjet())
        registerExtractorAPI(Vidhidepre())
        registerExtractorAPI(FilemoonSx())
        registerExtractorAPI(StreamtapeTo())
        registerExtractorAPI(D0000d())
        registerExtractorAPI(DoodPm())
        registerExtractorAPI(DoodSh())
    }
}
