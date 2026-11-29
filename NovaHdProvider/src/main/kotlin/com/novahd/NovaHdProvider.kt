
package com.novahd

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

class NovaHdProvider : MainAPI() {
    override var mainUrl = "https://novahd.cc"
    override var name = "NovaHD"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val visitorId = UUID.randomUUID().toString()
    private val imageBase = "https://image.tmdb.org/t/p"

    private fun defaultHeaders(
        accept: String = "application/json, text/plain, */*"
    ): Map<String, String> = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "x-nova-visitor" to visitorId,
        "Referer" to "$mainUrl/",
        "Origin" to mainUrl,
        "Accept" to accept
    )

    private fun posterUrl(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return if (path.startsWith("http")) path else "$imageBase/w500$path"
    }

    private fun backdropUrl(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return if (path.startsWith("http")) path else "$imageBase/w1280$path"
    }

    data class NovaTitleItem(
        @JsonProperty("tmdbId") val tmdbId: Int? = null,
        @JsonProperty("type") val type: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("posterPath") val posterPath: String? = null,
        @JsonProperty("backdropPath") val backdropPath: String? = null,
        @JsonProperty("releaseDate") val releaseDate: String? = null,
        @JsonProperty("firstAirDate") val firstAirDate: String? = null,
        @JsonProperty("voteAverage") val voteAverage: Double? = null,
        @JsonProperty("seasons") val seasons: List<NovaSeason>? = null
    )

    data class NovaSeason(
        @JsonProperty("seasonNumber") val seasonNumber: Int? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("episodes") val episodes: List<NovaEpisode>? = null
    )

    data class NovaEpisode(
        @JsonProperty("episodeNumber") val episodeNumber: Int? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("stillPath") val stillPath: String? = null,
        @JsonProperty("airDate") val airDate: String? = null
    )

    data class NovaListResponse(
        @JsonProperty("results") val results: List<NovaTitleItem>? = null,
        @JsonProperty("totalPages") val totalPages: Int? = null
    )

    data class NovaSourceItem(
        val url: String? = null,
        val quality: String? = null,
        val language: String? = null,
        val provider: String? = null,
        val type: String? = null
    )

    data class NovaSubtitleItem(
        val url: String? = null,
        val lang: String? = null,
        val language: String? = null,
        val label: String? = null
    )

    private fun parseSourceResponse(
        raw: String,
        sources: MutableList<NovaSourceItem>,
        subtitles: MutableList<NovaSubtitleItem>
    ) {
        fun readArray(array: org.json.JSONArray?) {
            if (array == null) return

            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue

                val url = sequenceOf("url", "file", "link", "src")
                    .map { item.optString(it, "") }
                    .firstOrNull {
                        it.isNotBlank() && it != "null"
                    } ?: continue

                sources.add(
                    NovaSourceItem(
                        url = url,
                        quality = item.optString("quality", ""),
                        language = item.optString("language", ""),
                        provider = item.optString("provider", ""),
                        type = item.optString("type", "")
                    )
                )
            }
        }

        fun readSubtitles(array: org.json.JSONArray?) {
            if (array == null) return

            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val url = item.optString("url", "")

                if (url.isBlank() || url == "null") continue

                subtitles.add(
                    NovaSubtitleItem(
                        url = url,
                        lang = item.optString("lang", ""),
                        language = item.optString("language", ""),
                        label = item.optString("label", "")
                    )
                )
            }
        }

        try {
            val json = JSONObject(raw)

            readArray(json.optJSONArray("sources"))
            readSubtitles(json.optJSONArray("subtitles"))

            listOf("data", "result", "response").forEach { key ->
                val nested = json.optJSONObject(key) ?: return@forEach

                readArray(nested.optJSONArray("sources"))
                readSubtitles(nested.optJSONArray("subtitles"))
            }
        } catch (_: Exception) {
            try {
                val array = org.json.JSONArray(raw)
                readArray(array)
            } catch (_: Exception) {
                // Ignore unsupported response format.
            }
        }
    }

    private fun NovaTitleItem.toSearchResponse(): SearchResponse? {
        val id = tmdbId ?: return null
        val itemTitle = title?.takeIf { it.isNotBlank() } ?: return null

        val isMovie = type.equals("movie", ignoreCase = true) ||
            (!type.equals("tv", ignoreCase = true) &&
                !type.equals("show", ignoreCase = true) &&
                releaseDate != null && firstAirDate == null)

        val href = if (isMovie) "$mainUrl/m/$id" else "$mainUrl/s/$id"

        return if (isMovie) {
            newMovieSearchResponse(itemTitle, href, TvType.Movie) {
                this.posterUrl = posterUrl(posterPath)
            }
        } else {
            newTvSeriesSearchResponse(itemTitle, href, TvType.TvSeries) {
                this.posterUrl = posterUrl(posterPath)
            }
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/api/trending?type=all" to "Trending Now",
        "$mainUrl/api/movies?sort=popularity&limit=18&count=0" to "Popular Movies",
        "$mainUrl/api/shows?sort=voteAverage&limit=18&count=0" to "Top Rated Series",
        "$mainUrl/api/movies?sort=releaseDate&limit=18&count=0" to "New Releases"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val targetUrl = if (page > 1 && request.data.contains("page=")) {
            request.data.replace(Regex("page=\\d+"), "page=$page")
        } else if (page > 1 && !request.data.contains("/api/trending")) {
            val sep = if (request.data.contains("?")) "&" else "?"
            "${request.data}${sep}page=$page"
        } else {
            request.data
        }

        val res = app.get(targetUrl, headers = defaultHeaders())
            .parsedSafe<NovaListResponse>()

        val items = res?.results?.mapNotNull {
            it.toSearchResponse()
        } ?: emptyList()

        return newHomePageResponse(
            request.name,
            items,
            hasNext = items.isNotEmpty() &&
                !request.data.contains("/api/trending")
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/api/search?search=$encoded&page=1"

        val res = app.get(url, headers = defaultHeaders())
            .parsedSafe<NovaListResponse>()

        return res?.results?.mapNotNull {
            it.toSearchResponse()
        } ?: emptyList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val clean = url.substringBefore("?").trimEnd('/')
        val isMovie = clean.contains("/m/")
        val id = clean.substringAfterLast("/").toIntOrNull() ?: return null

        return if (isMovie) {
            val detailUrl = "$mainUrl/api/movies/$id"

            val item = app.get(detailUrl, headers = defaultHeaders())
                .parsedSafe<NovaTitleItem>() ?: return null

            val title = item.title ?: return null

            newMovieLoadResponse(
                title,
                "$mainUrl/m/$id",
                TvType.Movie,
                "$id"
            ) {
                this.posterUrl = posterUrl(item.posterPath)
                this.backgroundPosterUrl = backdropUrl(item.backdropPath)
                this.plot = item.overview
                this.year = item.releaseDate?.take(4)?.toIntOrNull()
                this.score = Score.from10(item.voteAverage)
            }
        } else {
            val detailUrl = "$mainUrl/api/shows/$id"

            val item = app.get(detailUrl, headers = defaultHeaders())
                .parsedSafe<NovaTitleItem>() ?: return null

            val title = item.title ?: return null
            val episodes = mutableListOf<Episode>()

            item.seasons?.forEach { season ->
                val sNum = season.seasonNumber ?: 1

                season.episodes?.forEach episodeLoop@{ ep ->
                    val eNum = ep.episodeNumber ?: return@episodeLoop

                    episodes.add(
                        newEpisode("$id|$sNum|$eNum") {
                            this.name = ep.title?.takeIf {
                                it.isNotBlank()
                            } ?: "Episode $eNum"

                            this.season = sNum
                            this.episode = eNum
                            this.description = ep.overview
                            this.posterUrl = posterUrl(
                                ep.stillPath ?: item.posterPath
                            )
                        }
                    )
                }
            }

            newTvSeriesLoadResponse(
                title,
                "$mainUrl/s/$id",
                TvType.TvSeries,
                episodes
            ) {
                this.posterUrl = posterUrl(item.posterPath)
                this.backgroundPosterUrl = backdropUrl(item.backdropPath)
                this.plot = item.overview
                this.year = item.firstAirDate?.take(4)?.toIntOrNull()
                this.score = Score.from10(item.voteAverage)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split("|")

        if (parts.isEmpty() || parts[0].isBlank()) return false

        val apiUrl = if (parts.size >= 3) {
            val tmdbId = parts[0].trim()
            val season = parts[1].trim()
            val episode = parts[2].trim()

            if (
                tmdbId.toIntOrNull() == null ||
                season.toIntOrNull() == null ||
                episode.toIntOrNull() == null
            ) return false

            "$mainUrl/api/sources?type=show&tmdbId=$tmdbId&season=$season&episode=$episode"
        } else {
            val tmdbId = parts[0].trim()

            if (tmdbId.toIntOrNull() == null) return false

            "$mainUrl/api/sources?type=movie&tmdbId=$tmdbId"
        }

        val allSources = mutableListOf<NovaSourceItem>()
        val allSubtitles = mutableListOf<NovaSubtitleItem>()

        repeat(3) {
            if (allSources.isNotEmpty()) return@repeat

            val responseText = try {
                app.get(
                    apiUrl,
                    headers = defaultHeaders(
                        "application/json, application/x-ndjson, text/plain, */*"
                    )
                ).text
            } catch (_: Exception) {
                return@repeat
            }

            if (responseText.isBlank()) return@repeat

            parseSourceResponse(
                responseText,
                allSources,
                allSubtitles
            )

            if (allSources.isEmpty()) {
                responseText.lines().forEach { rawLine ->
                    var line = rawLine.trim()

                    if (line.isBlank() || line.startsWith(":")) {
                        return@forEach
                    }

                    if (line.startsWith("data:")) {
                        line = line.removePrefix("data:").trim()
                    }

                    if (line.isNotBlank()) {
                        parseSourceResponse(
                            line,
                            allSources,
                            allSubtitles
                        )
                    }
                }
            }
        }

        val uniqueSources = allSources.distinctBy {
            it.url?.trim()
        }

        val uniqueSubtitles = allSubtitles.distinctBy {
            it.url?.trim()
        }

        uniqueSubtitles.forEach { sub ->
            val subUrl = sub.url?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: return@forEach

            val fullUrl = if (
                subUrl.startsWith("http://") ||
                subUrl.startsWith("https://")
            ) {
                subUrl
            } else {
                "$mainUrl${if (subUrl.startsWith("/")) "" else "/"}$subUrl"
            }

            val language = sub.label
                ?.takeIf { it.isNotBlank() }
                ?: sub.language
                    ?.takeIf { it.isNotBlank() }
                ?: sub.lang
                    ?.takeIf { it.isNotBlank() }
                ?: "English"

            subtitleCallback.invoke(
                SubtitleFile(language, fullUrl)
            )
        }

        var added = 0

        uniqueSources.forEach { src ->
            var streamUrl = src.url?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: return@forEach

            if (streamUrl.startsWith("/")) {
                streamUrl = "$mainUrl$streamUrl"
            }

            if (
                !streamUrl.startsWith("https://") &&
                !streamUrl.startsWith("http://")
            ) return@forEach

            val provider = src.provider
                ?.takeIf { it.isNotBlank() }
                ?: name

            val language = src.language
                ?.takeIf { it.isNotBlank() }

            val label = if (language != null) {
                "$provider ($language)"
            } else {
                provider
            }

            val quality = Regex("(\\d{3,4})")
                .find(src.quality ?: "")
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
                ?: Qualities.Unknown.value

            val isHls =
                src.type.equals("hls", ignoreCase = true) ||
                streamUrl.contains(".m3u8", ignoreCase = true) ||
                streamUrl.contains("/api/gs-hls", ignoreCase = true)

            callback.invoke(
                newExtractorLink(
                    source = provider,
                    name = label,
                    url = streamUrl,
                    type = if (isHls) {
                        ExtractorLinkType.M3U8
                    } else {
                        ExtractorLinkType.VIDEO
                    }
                ) {
                    this.referer = "$mainUrl/"
                    this.quality = quality
                }
            )

            added++
        }

        return added > 0
    }
}
