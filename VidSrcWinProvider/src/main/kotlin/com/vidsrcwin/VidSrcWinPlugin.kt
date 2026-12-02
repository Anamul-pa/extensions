package com.vidsrcwin

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class VidSrcWinPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(VidSrcWinProvider())
    }
}
