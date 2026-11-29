
package com.desidubanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder

class DesiDubAnimeProvider : MainAPI() {

    override var mainUrl = "https://www.desidubanime.me"
    override var name = "DesiDubAnime"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime)

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/json,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "$mainUrl/"
    )

    private val supportedServers = setOf(
        "abyss",
        "sruby",
        "vidara",
        "vmoly"
    )

    private suspend fun getDocument(url: String) =
        app.get(url, headers = headers).document

    private fun Element.getImageUrl(): String? {
        val image = selectFirst("img") ?: return null

        val imageUrl = image.absUrl("data-src")
            .ifBlank { image.absUrl("data-lazy-src") }
            .ifBlank { image.absUrl("data-original") }
            .ifBlank { image.absUrl("src") }
            .ifBlank { image.attr("data-src") }
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("src") }

        return imageUrl.takeIf { it.startsWith("http") }
    }

    private fun Element.toAnimeResult(): SearchResponse? {
        val href = absUrl("href")
            .ifBlank { attr("href") }

        if (!href.contains("/anime/")) return null

        val title = attr("title")
            .ifBlank {
                selectFirst("img")?.attr("alt").orEmpty()
            }
            .ifBlank {
                selectFirst("h2, h3, h4")?.text().orEmpty()
            }
            .ifBlank {
                text()
            }
            .trim()

        if (title.isBlank()) return null

        return newAnimeSearchResponse(
            title,
            href,
            TvType.Anime
        ) {
            posterUrl = getImageUrl()
        }
    }

    private fun Element.toEpisodeResult(): SearchResponse? {
        val href = absUrl("href")
            .ifBlank { attr("href") }

        if (!href.contains("/watch/")) return null

        val episodeNumber = Regex(
            """(?i)episode[\s\-]*(\d+)"""
        ).find(href)?.groupValues?.getOrNull(1)

        val animeTitle = selectFirst("img")?.attr("alt")
            ?.takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, h4")?.text()
                ?.takeIf { it.isNotBlank() }
            ?: href.substringAfter("/watch/")
                .substringBefore("/")
                .replace(Regex("-episode-\\d+.*$", RegexOption.IGNORE_CASE), "")
                .replace("-", " ")
                .replaceFirstChar { it.uppercase() }

        val title = if (episodeNumber != null) {
            "$animeTitle Episode $episodeNumber"
        } else {
            animeTitle
        }

        return newAnimeSearchResponse(
            title,
            href,
            TvType.Anime
        ) {
            posterUrl = getImageUrl()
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
            val item = if (isLatestEpisodes) {
                element.toEpisodeResult()
            } else {
                element.toAnimeResult()
            } ?: return@forEach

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

    override suspend fun search(
        query: String
    ): List<SearchResponse> {
        val encoded = URLEncoder.encode(
            query.trim(),
            "UTF-8"
        )

        val apiUrl =
            "$mainUrl/wp-json/kiranime/v1/anime/search?query=$encoded"

        val response = app.get(
            apiUrl,
            headers = headers
        )

        val html = try {
            JSONObject(response.text).optString("result")
        } catch (_: Exception) {
            ""
        }

        if (html.isBlank()) return emptyList()

        val document = Jsoup.parse(html, mainUrl)
        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        document.select("a[href*='/anime/']").forEach { element ->
            val item = element.toAnimeResult()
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
                ?.takeIf { it.isNotBlank() }
            ?: document
                .selectFirst("meta[property=og:title]")
                ?.attr("content")
                ?.takeIf { it.isNotBlank() }
            ?: return null

        val poster = document
            .selectFirst(".anime-featured img")
            ?.getImageUrl()
            ?: document
                .selectFirst("meta[property=og:image]")
                ?.attr("content")
                ?.takeIf { it.startsWith("http") }

        val plot = document
            .selectFirst(".anime-synopsis, [data-synopsis]")
            ?.text()
            ?.trim()
            ?.takeIf { it.isNotBlank() }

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
                ).find(episodeUrl)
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
                name = episodeTitle.ifBlank {
                    "Episode ${number ?: 1}"
                }
                episode = number
            }
        }.toMutableList()

        if (episodes.isEmpty() && url.contains("/watch/")) {
            val episodeNumber = Regex(
                """(?i)episode[\s\-:]*(\d+)"""
            ).find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()

            episodes.add(
                newEpisode(url) {
                    name = title
                    episode = episodeNumber
                }
            )
        }

        return newAnimeLoadResponse(
            title,
            url,
            TvType.Anime
        ) {
            posterUrl = poster
            this.plot = plot
            this.tags = tags

            addEpisodes(
                DubStatus.Dubbed,
                episodes
            )
        }
    }

    private fun decodeEmbedId(
        value: String
    ): Pair<String, String>? {
        return try {
            val parts = value.split(":", limit = 2)

            if (parts.size != 2) return null

            val serverName = String(
                Base64.decode(parts[0], Base64.DEFAULT),
                Charsets.UTF_8
            ).trim()

            val embedUrl = String(
                Base64.decode(parts[1], Base64.DEFAULT),
                Charsets.UTF_8
            ).trim()

            val cleanServer = serverName
                .removeSuffix("dub")
                .removeSuffix("Dub")
                .lowercase()

            if (
                cleanServer !in supportedServers ||
                !embedUrl.startsWith("https://")
            ) {
                return null
            }

            val displayName = when (cleanServer) {
                "abyss" -> "Abyss"
                "sruby" -> "SRuby"
                "vidara" -> "Vidara"
                "vmoly" -> "VMoly"
                else -> return null
            }

            Pair(displayName, embedUrl)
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
                // Continue with the next available server.
            }
        }

        return found
    }
}
