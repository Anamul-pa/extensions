package com.vidsrc

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class VidSrcPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(VidSrcProvider())
    }
}
