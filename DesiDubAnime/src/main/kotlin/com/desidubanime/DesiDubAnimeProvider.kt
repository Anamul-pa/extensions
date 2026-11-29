
package com.desidubanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.net.URLDecoder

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
        var current: Element? = this
        var depth = 0

        while (current != null && depth < 6) {
            val image = current.selectFirst("img")

            if (image != null) {
                val source = image.attr("data-src")
                    .ifBlank { image.attr("data-lazy-src") }
                    .ifBlank { image.attr("data-original") }
                    .ifBlank { image.attr("src") }

                val imageUrl = image.absUrl("data-src")
                    .ifBlank { image.absUrl("data-lazy-src") }
                    .ifBlank { image.absUrl("data-original") }
                    .ifBlank { image.absUrl("src") }
                    .ifBlank { source }

                if (imageUrl.startsWith("http")) {
                    return imageUrl
                }
            }

            current = current.parent()
            depth++
        }

        return null
    }

    private fun Element.getRelatedAnimeTitle(): String? {
        var current: Element? = this
        var depth = 0

        while (current != null && depth < 8) {
            val animeLink = current.selectFirst("a[href*='/anime/']")

            if (animeLink != null) {
                val title = animeLink.attr("title")
                    .ifBlank { animeLink.text() }
                    .trim()

                if (title.isNotBlank()) {
                    return title
                }
            }

            val heading = current.selectFirst("h2, h3, h4")

            if (heading != null) {
                val title = heading.text().trim()

                if (title.isNotBlank()) {
                    return title
                }
            }

            current = current.parent()
            depth++
        }

        return null
    }

    private fun Element.toSearchResult(
        isEpisode: Boolean = false
    ): SearchResponse? {

        val href = absUrl("href")
            .ifBlank { attr("href") }

        if (href.isBlank()) return null

        if (
            isEpisode && !href.contains("/watch/") ||
            !isEpisode && !href.contains("/anime/")
        ) {
            return null
        }

        val relatedTitle = if (isEpisode) {
            getRelatedAnimeTitle()
        } else {
            null
        }

        val title = attr("title")
            .ifBlank {
                selectFirst("h2, h3, h4, .dynamic-name")
                    ?.text()
                    .orEmpty()
            }
            .ifBlank {
                relatedTitle.orEmpty()
            }
            .ifBlank {
                text().trim()
            }
            .ifBlank {
                href.substringAfterLast("/")
                    .substringBefore("?")
                    .replace(Regex("-episode-\\d+.*$", RegexOption.IGNORE_CASE), "")
                    .replace("-", " ")
                    .replaceFirstChar { it.uppercase() }
            }
            .trim()

        if (title.isBlank()) return null

        val finalTitle = if (
            isEpisode &&
            relatedTitle != null &&
            !title.contains("episode", true) &&
            !title.equals("Watch Now", true)
        ) {
            title
        } else if (isEpisode && relatedTitle != null) {
            val episodePart = Regex(
                """(?i)episode[\s\-]*(\d+)"""
            ).find(href)?.groupValues?.getOrNull(1)

            if (episodePart != null) {
                "$relatedTitle Episode $episodePart"
            } else {
                relatedTitle
            }
        } else {
            title
        }

        return newAnimeSearchResponse(
            finalTitle,
            href,
            TvType.Anime
        ) {
            this.posterUrl = getImageUrl()
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Latest Anime",
        "$mainUrl/" to "Latest Episodes"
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

        val isLatestEpisodes = request.name.equals(
            "Latest Episodes",
            ignoreCase = true
        )

        val selector = if (isLatestEpisodes) {
            "a[href*='/watch/']"
        } else {
            "a[href*='/anime/']"
        }

        document.select(selector).forEach { element ->
            val item = element.toSearchResult(isLatestEpisodes)
                ?: return@forEach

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
        val encoded = URLEncoder.encode(
            query.trim(),
            "UTF-8"
        )

        val document = getDocument(
            "$mainUrl/search/?s_keyword=$encoded"
        )

        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        document.select("a[href*='/anime/']").forEach { element ->
            val item = element.toSearchResult()
                ?: return@forEach

            if (seen.add(item.url)) {
                results.add(item)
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
                    .ifBlank { image.attr("data-lazy-src") }
                    .ifBlank { image.attr("src") }

                image.absUrl("data-src")
                    .ifBlank { image.absUrl("data-lazy-src") }
                    .ifBlank { image.absUrl("src") }
                    .ifBlank { source }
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
            ".episode-list-item[href], .episode-list a[href*='/watch/'], a[href*='/watch/']"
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
                ?: Regex(
                    """(?i)episode[\s\-:]*(\d+)"""
                )
                    .find(episodeUrl)
                    ?.groupValues
                    ?.getOrNull(1)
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
