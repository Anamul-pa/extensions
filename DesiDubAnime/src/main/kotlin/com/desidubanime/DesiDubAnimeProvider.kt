
package com.desidubanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element

class DesiDubAnimeProvider : MainAPI() {

    override var mainUrl = "https://www.desidubanime.me"
    override var name = "DesiDubAnime"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime)

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "$mainUrl/"
    )

    private suspend fun getDocument(url: String) =
        app.get(url, headers = headers).document

    private fun Element.getImageUrl(): String? {
        val image = selectFirst("img") ?: return null

        val source = image.attr("data-src")
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("src") }

        return image.absUrl(source)
            .ifBlank { source }
            .takeIf { it.startsWith("http") }
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val watchLink = selectFirst("a[href*='/watch/']")
        val animeLink = selectFirst("a[href*='/anime/']")

        val linkElement = watchLink ?: animeLink ?: this

        val href = linkElement.absUrl("href")
            .ifBlank { linkElement.attr("href") }

        if (
            !href.contains("/watch/") &&
            !href.contains("/anime/")
        ) return null

        val image = selectFirst("img")

        val title = image?.attr("alt")
            ?.removeSuffix(" poster")
            ?.removeSuffix(" thumbnail")
            ?.trim()
            .orEmpty()
            .ifBlank {
                selectFirst("h2, h3, .anime-title, [title]")
                    ?.text()
                    ?.trim()
                    .orEmpty()
            }
            .ifBlank {
                linkElement.attr("aria-label")
                    .removePrefix("Watch ")
                    .trim()
            }
            .ifBlank {
                linkElement.text().trim()
            }

        if (title.isBlank()) return null

        return newAnimeSearchResponse(
            title,
            href,
            TvType.Anime
        ) {
            this.posterUrl = getImageUrl()
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Latest Anime",
        "$mainUrl/search/?s_orderby=updated&s_order=desc" to "Latest Episodes"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {

        val url = if (page <= 1) {
            request.data
        } else {
            "$mainUrl/page/$page/"
        }

        val document = getDocument(url)
        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        document.select("article.anime-card, .anime-card").forEach { element ->
            val item = element.toSearchResult() ?: return@forEach

            if (seen.add(item.url)) {
                results.add(item)
            }
        }

        if (results.isEmpty()) {
            document.select("a[href*='/watch/'], a[href*='/anime/']")
                .forEach { element ->
                    val item = element.toSearchResult() ?: return@forEach

                    if (seen.add(item.url)) {
                        results.add(item)
                    }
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

        val document = getDocument(
            "$mainUrl/search/?s_keyword=$encoded"
        )

        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        document.select("article.anime-card, .anime-card").forEach { element ->
            val item = element.toSearchResult() ?: return@forEach

            if (seen.add(item.url)) {
                results.add(item)
            }
        }

        if (results.isEmpty()) {
            document.select("a[href*='/watch/'], a[href*='/anime/']")
                .forEach { element ->
                    val item = element.toSearchResult() ?: return@forEach

                    if (seen.add(item.url)) {
                        results.add(item)
                    }
                }
        }

        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = getDocument(url)

        val title = document
            .select(".anime-data h4 a span")
            .lastOrNull()
            ?.text()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document
                .selectFirst(".anime-data h4 a, .anime-data h4, h1")
                ?.text()
                ?.trim()
            ?: document
                .selectFirst("meta[property=og:title]")
                ?.attr("content")
            ?: return null

        val poster = document
            .selectFirst(".anime-featured img")
            ?.let { image ->
                val source = image.attr("data-src")
                    .ifBlank { image.attr("src") }

                image.absUrl(source).ifBlank { source }
            }
            ?.takeIf { it.startsWith("http") }
            ?: document
                .selectFirst("meta[property=og:image]")
                ?.attr("content")

        val plot = document
            .selectFirst(".anime-synopsis, [data-synopsis]")
            ?.text()
            ?.trim()

        val tags = document
            .select(".genre-list a, .anime-data a[href*='/genre/']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val episodeElements = document.select(
            ".episode-list-item[href], .episode-list a[href*='/watch/']"
        )

        val seenEpisodes = mutableSetOf<String>()

        val episodes = episodeElements.mapNotNull { element ->
            val episodeUrl = element.absUrl("href")
                .ifBlank { element.attr("href") }

            if (
                !episodeUrl.contains("/watch/") ||
                !seenEpisodes.add(episodeUrl)
            ) {
                return@mapNotNull null
            }

            val number = element
                .attr("data-episode-search-query")
                .toIntOrNull()
                ?: element
                    .selectFirst(".episode-list-item-number")
                    ?.text()
                    ?.trim()
                    ?.toIntOrNull()

            val episodeTitle = element
                .selectFirst(".episode-list-item-title")
                ?.text()
                ?.trim()
                .orEmpty()
                .ifBlank {
                    element.text().trim()
                }

            newEpisode(episodeUrl) {
                this.name = episodeTitle.ifBlank {
                    "Episode ${number ?: 1}"
                }

                this.episode = number
            }
        }.toMutableList()

        if (episodes.isEmpty() && url.contains("/watch/")) {
            val episodeNumber = Regex(
                """(?i)episode[\s\-:]*(\d+)"""
            )
                .find(title)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()

            episodes.add(
                newEpisode(url) {
                    this.name = title
                    this.episode = episodeNumber
                }
            )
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

            val embedUrl = String(
                Base64.decode(parts[1], Base64.DEFAULT),
                Charsets.UTF_8
            )

            if (
                server.isBlank() ||
                !(
                    embedUrl.startsWith("https://") ||
                    embedUrl.startsWith("http://")
                )
            ) {
                return null
            }

            Pair(server, embedUrl)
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

        document
            .selectFirst(".episode-player-box iframe[src]")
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
