package com.movielinkbd

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Safe catalogue-only integration.
 *
 * This provider reads public catalogue metadata and keeps users on the
 * corresponding MovieLinkBD webpage. It deliberately does not inspect,
 * extract, resolve, or return video/download URLs.
 */
class MovieLinkBDProvider : MainAPI() {
    override var mainUrl = "https://movielinkbd.tv"
    override var name = "MovieLinkBD Catalogue"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie)

    private val cataloguePages = listOf(
        "$mainUrl/" to "Recently Updated",
        "$mainUrl/type/movies" to "Movies",
        "$mainUrl/type/series" to "Series",
        "$mainUrl/anime" to "Anime"
    )

    override val mainPage = mainPageOf(*cataloguePages.toTypedArray())

    private fun Element.toCatalogueItem(): SearchResponse? {
        val href = absUrl("href").trim()
        if (!href.startsWith("$mainUrl/")) return null
        if (href == "$mainUrl/") return null

        val path = href.removePrefix(mainUrl)
        if (
            path.startsWith("/type/") ||
            path.startsWith("/category/") ||
            path.startsWith("/tag/") ||
            path.startsWith("/page/") ||
            path.startsWith("/wp-") ||
            path.contains("#")
        ) return null

        val image = selectFirst("img")
            ?: parent()?.selectFirst("img")

        val title = text().trim().ifBlank {
            image?.attr("alt")?.trim().orEmpty()
        }.ifBlank {
            image?.attr("title")?.trim().orEmpty()
        }

        if (title.isBlank() || title.length > 180) return null
        if (title.equals("Home", true) || title.equals("Show All", true)) return null

        val poster = image?.let {
            sequenceOf(
                it.absUrl("src"),
                it.absUrl("data-src"),
                it.absUrl("data-lazy-src"),
                it.absUrl("srcset").substringBefore(" ")
            ).firstOrNull { value ->
                value.startsWith("https://") || value.startsWith("http://")
            }
        }

        return newMovieSearchResponse(title, href, TvType.Movie) {
            posterUrl = poster
        }
    }

    private suspend fun readCatalogue(url: String): List<SearchResponse> {
        val document = app.get(url, timeout = 25).document
        val seen = mutableSetOf<String>()

        return document.select("a[href]")
            .mapNotNull { it.toCatalogueItem() }
            .filter { seen.add(it.url) }
            .take(60)
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val items = try {
            readCatalogue(request.data)
        } catch (_: Exception) {
            emptyList()
        }

        return newHomePageResponse(
            request.name,
            items,
            hasNext = false
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()

        // The public homepage exposes a client-side filter rather than a
        // verified search API. Search only the catalogue entries returned
        // by the homepage; do not guess or call undocumented endpoints.
        val items = try {
            readCatalogue("$mainUrl/")
        } catch (_: Exception) {
            emptyList()
        }

        return items.filter {
            it.name.contains(query.trim(), ignoreCase = true)
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        if (!url.startsWith("$mainUrl/")) return null

        val document = try {
            app.get(url, timeout = 25).document
        } catch (_: Exception) {
            return null
        }

        val title = document
            .selectFirst("meta[property=og:title]")
            ?.attr("content")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document.title().substringBefore(" — ").trim()
                .takeIf { it.isNotBlank() }
            ?: return null

        val description = document
            .selectFirst("meta[name=description]")
            ?.attr("content")
            ?.trim()
            .orEmpty()

        val poster = document
            .selectFirst("meta[property=og:image]")
            ?.attr("content")
            ?.trim()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }

        return newMovieLoadResponse(
            title,
            url,
            TvType.Movie,
            url
        ) {
            posterUrl = poster
            plot = buildString {
                if (description.isNotBlank()) {
                    append(description)
                    append("\n\n")
                }
                append("Catalogue information only.")
                append("\nOfficial webpage: ")
                append(url)
                append("\n\nThis extension does not provide video playback or download links.")
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Intentionally disabled until the content owner grants permission
        // and supplies an authorized playback API.
        return false
    }
}
