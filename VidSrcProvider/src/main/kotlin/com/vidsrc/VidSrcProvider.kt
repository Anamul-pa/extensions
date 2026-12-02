package com.vidsrc

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*

class VidSrcProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.sh"
    override var name = "VidSrc"
    override var lang = "en"
    override val hasMainPage = false
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie)

    data class VidSrcInfo(
        @JsonProperty("status_code") val statusCode: Int? = null,
        @JsonProperty("type") val type: String? = null,
        @JsonProperty("imdb_id") val imdbId: String? = null,
        @JsonProperty("tmdb_id") val tmdbId: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("year") val year: Int? = null,
        @JsonProperty("quality") val quality: String? = null,
        @JsonProperty("poster") val poster: String? = null,
        @JsonProperty("embed_url") val embedUrl: String? = null,
        @JsonProperty("embed_url_tmdb") val embedUrlTmdb: String? = null
    )

    private fun infoUrl(id: String): String =
        "$mainUrl/info/movie/$id.json"

    override suspend fun search(query: String): List<SearchResponse> {
        val id = query.trim()
        // VidSrc's documented info endpoint accepts IMDb IDs or numeric TMDB IDs.
        if (!id.matches(Regex("^(tt\\d{7,}|\\d{1,12})$"))) return emptyList()

        val info = app.get(infoUrl(id)).parsedSafe<VidSrcInfo>() ?: return emptyList()
        if (info.statusCode != 200 || !info.type.equals("movie", ignoreCase = true)) {
            return emptyList()
        }

        val title = info.title?.takeIf { it.isNotBlank() } ?: return emptyList()
        val stableId = info.imdbId?.takeIf { it.isNotBlank() }
            ?: info.tmdbId?.takeIf { it.isNotBlank() }
            ?: id

        return listOf(
            newMovieSearchResponse(title, "$mainUrl/movie/$stableId", TvType.Movie) {
                posterUrl = info.poster
                year = info.year
            }
        )
    }

    override suspend fun load(url: String): LoadResponse? {
        val id = url.substringAfterLast("/").trim()
        if (!id.matches(Regex("^(tt\\d{7,}|\\d{1,12})$"))) return null

        val info = app.get(infoUrl(id)).parsedSafe<VidSrcInfo>() ?: return null
        if (info.statusCode != 200 || !info.type.equals("movie", ignoreCase = true)) {
            return null
        }

        val title = info.title?.takeIf { it.isNotBlank() } ?: return null
        val embed = info.embedUrl?.takeIf { it.startsWith("https://") }
            ?: info.embedUrlTmdb?.takeIf { it.startsWith("https://") }
            ?: return null

        return newMovieLoadResponse(
            title,
            "$mainUrl/movie/$id",
            TvType.Movie,
            embed
        ) {
            posterUrl = info.poster
            year = info.year
            plot = "VidSrc embed player"
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!data.startsWith("https://vidsrc.sh/embed/")) return false

        // This delegates the embed page to CloudStream's registered extractors.
        // It only works if a compatible extractor can resolve the VidSrc player.
        return loadExtractor(data, "$mainUrl/", subtitleCallback, callback)
    }
}
