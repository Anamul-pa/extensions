package com.movieboxx

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class MovieBoxXPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(MovieBoxXProvider())
    }
}
