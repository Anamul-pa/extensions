package com.vidsrc

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.network.WebViewResolver

class VidSrcProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.sh"
    override var name = "VidSrc"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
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

    override val loadLinksTimeoutMs = 180_000L

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!data.startsWith("$mainUrl/embed/")) return false

        // Open the VidSrc embed inside CloudStream's hidden WebView and capture
        // the media request instead of handing the iframe to loadExtractor().
        val mediaUrlRegex = Regex(
            """(?i)^https?://.+\\.(m3u8|mp4)(?:\\?.*)?$"""
        )

        return try {
            val resolver = WebViewResolver(
                interceptUrl = mediaUrlRegex,
                additionalUrls = listOf(mediaUrlRegex),
                userAgent = null,
                useOkhttp = false,
                timeout = 120_000L
            )

            val (mediaRequest, extraRequests) = resolver.resolveUsingWebView(
                url = data,
                referer = "$mainUrl/"
            )

            val request = mediaRequest ?: extraRequests.firstOrNull {
                mediaUrlRegex.matches(it.url.toString())
            } ?: return false

            val streamUrl = request.url.toString()
            val headers = request.headers.names().associateWith { headerName ->
                request.header(headerName).orEmpty()
            }.filterValues { it.isNotBlank() }

            val isM3u8 = streamUrl.substringBefore("?")
                .endsWith(".m3u8", ignoreCase = true)

            callback(
                newExtractorLink(
                    this.name,
                    if (isM3u8) "VidSrc HLS" else "VidSrc MP4",
                    streamUrl,
                    if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = request.header("Referer") ?: data
                    this.quality = Qualities.Unknown.value
                    this.headers = headers
                }
            )
            true
        } catch (_: Exception) {
            false
        }
    }
}
