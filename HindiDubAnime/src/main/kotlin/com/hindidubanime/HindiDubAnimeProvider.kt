package com.hindidubanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element

class HindiDubAnimeProvider : MainAPI() {

    override var mainUrl = "https://hindidubanime.com"
    override var name = "HindiDubAnime"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime)

    private val headers = mapOf(
        "User-Agent" to
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept" to
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9,hi;q=0.8",
        "Referer" to "$mainUrl/"
    )

    private suspend fun getDocument(url: String) =
        app.get(url, headers = headers).document.also { doc ->
            val text = doc.text().lowercase()

            if (
                text.contains("cf-chl-opt") ||
                text.contains("verify you are human") ||
                text.contains("attention required! | cloudflare")
            ) {
                throw ErrorLoadingException(
                    "HindiDubAnime returned a Cloudflare security challenge."
                )
            }
        }

    private fun Element.toAnimeSearch(): SearchResponse? {
        val href = absUrl("href").ifBlank { attr("href") }

        if (!href.contains("/anime/")) return null

        var container: Element? = this
        var image: Element? = null

        repeat(5) {
            if (image == null) {
                image = container?.selectFirst("img")
            }
            container = container?.parent()
        }

        val img = image

        val title = attr("title")
            .ifBlank {
                selectFirst("[data-nt-title]")?.text().orEmpty()
            }
            .ifBlank {
                img?.attr("alt")?.removeSuffix(" thumbnail").orEmpty()
            }
            .ifBlank {
                text()
            }
            .trim()

        if (title.isBlank()) return null

        val poster = img?.let {
            val source = it.attr("data-src")
                .ifBlank { it.attr("data-lazy-src") }
                .ifBlank { it.attr("src") }

            it.absUrl(source).ifBlank { source }
                .takeIf { value -> value.startsWith("http") }
        }

        return newAnimeSearchResponse(title, href) {
            this.posterUrl = poster
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/homepage/" to "Latest Anime"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {

        val url = if (page <= 1) {
            "$mainUrl/homepage/"
        } else {
            "$mainUrl/homepage/page/$page/"
        }

        val document = getDocument(url)
        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        document.select("a[href*='/anime/']").forEach { element ->
            val item = element.toAnimeSearch() ?: return@forEach

            if (seen.add(item.url)) {
                results.add(item)
            }
        }

        return newHomePageResponse(
            request.name,
            results,
            hasNext = results.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {

        val encoded = java.net.URLEncoder.encode(
            query.trim(),
            "UTF-8"
        )

        val document = getDocument("$mainUrl/?s=$encoded")

        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        document.select("a[href*='/anime/']").forEach { element ->
            val item = element.toAnimeSearch() ?: return@forEach

            if (seen.add(item.url)) {
                results.add(item)
            }
        }

        return results
    }

    override suspend fun load(url: String): LoadResponse? {

        val document = getDocument(url)

        val title = document
            .selectFirst(".anime-data h4 a, h1")
            ?.text()
            ?.trim()
            ?: document
                .selectFirst("meta[property=og:title]")
                ?.attr("content")
            ?: return null

        val poster = document
            .selectFirst(".anime-featured img")
            ?.let {
                it.absUrl("src").ifBlank { it.attr("src") }
            }
            ?.takeIf { it.startsWith("http") }
            ?: document
                .selectFirst("meta[property=og:image]")
                ?.attr("content")

        val plot = document
            .selectFirst("[data-synopsis]")
            ?.text()
            ?.trim()
            ?: document
                .selectFirst(".anime-synopsis")
                ?.text()
                ?.trim()

        val tags = document
            .select(".anime-data a[href*='/tag/']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val episodeElements = document.select(
            ".swiper-episode-anime a[href*='/watch/']"
        )

        val allEpisodes = if (episodeElements.isNotEmpty()) {
            episodeElements
        } else {
            document.select("a[href*='/watch/']")
        }

        val seenEpisodes = mutableSetOf<String>()

        val episodes = allEpisodes.mapNotNull { element ->

            val episodeUrl = element
                .absUrl("href")
                .ifBlank { element.attr("href") }

            if (
                !episodeUrl.contains("/watch/") ||
                !seenEpisodes.add(episodeUrl)
            ) {
                return@mapNotNull null
            }

            val episodeTitle = element
                .attr("title")
                .ifBlank { element.text() }
                .trim()

            val episodeNumber = Regex(
                """(?i)(?:episode|ep)[\s\-:]*(\d+)"""
            )
                .find(episodeTitle)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()

            newEpisode(episodeUrl) {
                this.name = episodeTitle.ifBlank {
                    "Episode ${episodeNumber ?: 1}"
                }

                this.episode = episodeNumber

                this.posterUrl = element
                    .selectFirst("img")
                    ?.let {
                        it.absUrl("src").ifBlank {
                            it.attr("src")
                        }
                    }
                    ?.takeIf { it.startsWith("http") }
            }
        }

        return newAnimeLoadResponse(
            title,
            url,
            TvType.Anime
        ) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tags

            addEpisodes(
                DubStatus.Dubbed,
                episodes
            )
        }
    }

    private fun decodeEmbedId(value: String): Pair<String, String>? {
        return try {
            val parts = value.split(":", limit = 2)

            if (parts.size != 2) return null

            val server = String(
                Base64.decode(parts[0], Base64.DEFAULT),
                Charsets.UTF_8
            )

            val url = String(
                Base64.decode(parts[1], Base64.DEFAULT),
                Charsets.UTF_8
            )

            if (
                server.isBlank() ||
                !(url.startsWith("https://") || url.startsWith("http://"))
            ) {
                return null
            }

            Pair(server, url)
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val document = getDocument(data)
        val embedLinks = linkedMapOf<String, String>()

        document.selectFirst(".episode-player-box iframe[src]")
            ?.let { iframe ->
                val iframeUrl = iframe.absUrl("src")
                    .ifBlank { iframe.attr("src") }

                if (
                    iframeUrl.startsWith("https://") ||
                    iframeUrl.startsWith("http://")
                ) {
                    embedLinks["Selected Server"] = iframeUrl
                }
            }

        document.select("[data-embed-id]").forEach { element ->

            val encoded = element.attr("data-embed-id")
            val decoded = decodeEmbedId(encoded)
                ?: return@forEach

            embedLinks[decoded.first] = decoded.second
        }

        if (embedLinks.isEmpty()) {
            return false
        }

        var found = false

        embedLinks.forEach { (_, embedUrl) ->

            try {
                val result = loadExtractor(
                    embedUrl,
                    data,
                    subtitleCallback,
                    callback
                )

                if (result) {
                    found = true
                }
            } catch (_: Exception) {
            }
        }

        return found
    }
}
