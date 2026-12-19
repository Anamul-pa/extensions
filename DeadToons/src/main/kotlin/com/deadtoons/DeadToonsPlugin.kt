package com.deadtoons

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context

@CloudstreamPlugin
class DeadToonsPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DeadToonsProvider())
    }
}
