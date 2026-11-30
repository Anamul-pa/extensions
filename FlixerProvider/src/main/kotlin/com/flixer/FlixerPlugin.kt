package com.flixer

import android.content.Context
import com.lagradost.cloudstream3.APIWrapper
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class FlixerPlugin : APIWrapper() {
    override fun load(context: Context) {
        registerMainAPI(FlixerProvider())
    }
}
