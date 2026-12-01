
package com.tmdbembed

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class TMDBEmbedPlugin : BasePlugin() {

    override fun load() {
        registerMainAPI(TMDBEmbedProvider())
    }
}
