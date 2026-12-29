package com.myanimeroll

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MyAnimeRollPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MyAnimeRollProvider())
    }
}
