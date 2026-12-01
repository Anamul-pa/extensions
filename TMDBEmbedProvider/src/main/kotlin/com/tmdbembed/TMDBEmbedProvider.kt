
package com.tmdbembed

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.json.JSONArray
import java.net.URLEncoder

class TMDBEmbedProvider : MainAPI() {

    override var mainUrl = "https://tmdb-embed-api-28es.onrender.com"
    override var name = "TMDB Embed"
    override var lang = "en"

    override val hasMainPage = true
    override val hasQuickSearch = true

    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )

    private val imageBase = "https://image.tmdb.org/t/p"

    private fun poster(path: String?): String? {
        if (path.isNullOrBlank()) return null

        return if (path.startsWith("http")) {
            path
        } else {
            "$imageBase/w500$path"
        }
    }

    private fun backdrop(path: String?): String? {
        if (path.isNullOrBlank()) return null

        return if (path.startsWith("http")) {
            path
        } else {
            "$imageBase/w1280$path"
        }
    }

    private fun getString(
        json: JSONObject,
        key: String
    ): String? {
        if (json.isNull(key)) return null

        return json.optString(key).takeIf {
            it.isNotBlank() && it != "null"
        }
    }

    private fun getTitle(json: JSONObject): String {
        return getString(json, "title")
            ?: getString(json, "name")
            ?: "Unknown"
    }

    private fun getDate(json: JSONObject): String? {
        return getString(json, "release_date")
            ?: getString(json, "first_air_date")
    }

    private fun searchItem(
        json: JSONObject,
        defaultType: String? = null
    ): SearchResponse? {

        val id = json.optInt("id", 0)
        if (id <= 0) return null

        val mediaType = getString(json, "media_type")
            ?: defaultType
            ?: return null

        if (
            !mediaType.equals("movie", true) &&
            !mediaType.equals("tv", true)
        ) return null

        val movie = mediaType.equals("movie", true)
        val title = getTitle(json)

        val url = if (movie) {
            "$mainUrl/movie/$id"
        } else {
            "$mainUrl/tv/$id"
        }

        return if (movie) {
            newMovieSearchResponse(
                title,
                url,
                TvType.Movie
            ) {
                this.posterUrl = poster(
                    getString(json, "poster_path")
                )
            }
        } else {
            newTvSeriesSearchResponse(
                title,
                url,
                TvType.TvSeries
            ) {
                this.posterUrl = poster(
                    getString(json, "poster_path")
                )
            }
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/api/tmdb/list?category=trending" to "Trending This Week",
        "$mainUrl/api/tmdb/list?category=popular-movies" to "Popular Movies",
        "$mainUrl/api/tmdb/list?category=popular-tv" to "Popular TV Shows",
        "$mainUrl/api/tmdb/list?category=top-rated-movies" to "Top Rated Movies",
        "$mainUrl/api/tmdb/list?category=top-rated-tv" to "Top Rated TV Shows"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {

        val separator = if (request.data.contains("?")) "&" else "?"

        val targetUrl = if (page > 1) {
            "${request.data}${separator}page=$page"
        } else {
            request.data
        }

        return try {
            val response = app.get(targetUrl)
            val json = JSONObject(response.text)

            if (!json.optBoolean("success")) {
                return newHomePageResponse(
                    request.name,
                    emptyList()
                )
            }

            val results = json.optJSONArray("results")
                ?: return newHomePageResponse(
                    request.name,
                    emptyList()
                )

            val category = request.data
                .substringAfter("category=")
                .substringBefore("&")

            val defaultType = when (category) {
                "popular-movies",
                "top-rated-movies" -> "movie"

                "popular-tv",
                "top-rated-tv" -> "tv"

                else -> null
            }

            val items = mutableListOf<SearchResponse>()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue

                val result = searchItem(
                    item,
                    defaultType
                ) ?: continue

                items.add(result)
            }

            newHomePageResponse(
                request.name,
                items,
                hasNext = json.optInt("page", page) <
                    json.optInt("totalPages", page)
            )

        } catch (_: Exception) {
            newHomePageResponse(
                request.name,
                emptyList()
            )
        }
    }

    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        if (query.isBlank()) return emptyList()

        return try {
            val encoded = URLEncoder.encode(
                query.trim(),
                "UTF-8"
            )

            val response = app.get(
                "$mainUrl/api/tmdb/search?query=$encoded"
            )

            val json = JSONObject(response.text)

            if (!json.optBoolean("success")) {
                return emptyList()
            }

            val results = json.optJSONArray("results")
                ?: return emptyList()

            val items = mutableListOf<SearchResponse>()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue

                val result = searchItem(item) ?: continue
                items.add(result)
            }

            items

        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun load(
        url: String
    ): LoadResponse? {

        return try {
            val movie = url.contains("/movie/")

            val id = url.substringAfterLast("/")
                .toIntOrNull() ?: return null

            val endpoint = if (movie) {
                "$mainUrl/api/tmdb/movie/$id"
            } else {
                "$mainUrl/api/tmdb/tv/$id"
            }

            val response = app.get(endpoint)
            val json = JSONObject(response.text)

            if (!json.optBoolean("success")) {
                return null
            }

            val title = getTitle(json)

            val posterUrl = poster(
                getString(json, "poster_path")
            )

            val backgroundUrl = backdrop(
                getString(json, "backdrop_path")
            )

            val overview = getString(json, "overview")

            val year = getDate(json)
                ?.take(4)
                ?.toIntOrNull()

            val rating = json.optDouble(
                "vote_average",
                0.0
            )

            if (movie) {
                return newMovieLoadResponse(
                    title,
                    url,
                    TvType.Movie,
                    id.toString()
                ) {
                    this.posterUrl = posterUrl
                    this.backgroundPosterUrl = backgroundUrl
                    this.plot = overview
                    this.year = year

                    if (rating > 0) {
                        this.score = Score.from10(rating)
                    }
                }
            }

            val episodes = mutableListOf<Episode>()

            val seasons = json.optJSONArray("seasons")
                ?: JSONArray()

            for (i in 0 until seasons.length()) {

                val seasonItem = seasons.optJSONObject(i)
                    ?: continue

                val seasonNumber = seasonItem.optInt(
                    "season_number",
                    -1
                )

                if (seasonNumber <= 0) continue

                try {
                    val seasonResponse = app.get(
                        "$mainUrl/api/tmdb/tv/$id/season/$seasonNumber"
                    )

                    val seasonJson = JSONObject(
                        seasonResponse.text
                    )

                    if (!seasonJson.optBoolean("success")) {
                        continue
                    }

                    val episodeList =
                        seasonJson.optJSONArray("episodes")
                            ?: continue

                    for (j in 0 until episodeList.length()) {

                        val episodeItem =
                            episodeList.optJSONObject(j)
                                ?: continue

                        val episodeNumber = episodeItem.optInt(
                            "episode_number",
                            0
                        )

                        if (episodeNumber <= 0) continue

                        val episodeName = getString(
                            episodeItem,
                            "name"
                        ) ?: "Episode $episodeNumber"

                        val episodeOverview = getString(
                            episodeItem,
                            "overview"
                        )

                        val stillPath = poster(
                            getString(
                                episodeItem,
                                "still_path"
                            )
                        ) ?: posterUrl

                        episodes.add(
                            newEpisode(
                                "$mainUrl/api/streams/series/$id?season=$seasonNumber&episode=$episodeNumber"
                            ) {
                                this.name = episodeName
                                this.season = seasonNumber
                                this.episode = episodeNumber
                                this.description = episodeOverview
                                this.posterUrl = stillPath
                            }
                        )
                    }

                } catch (_: Exception) {
                    continue
                }
            }

            newTvSeriesLoadResponse(
                title,
                url,
                TvType.TvSeries,
                episodes
            ) {
                this.posterUrl = posterUrl
                this.backgroundPosterUrl = backgroundUrl
                this.plot = overview
                this.year = year

                if (rating > 0) {
                    this.score = Score.from10(rating)
                }
            }

        } catch (_: Exception) {
            null
        }
    }

    override val loadLinksTimeoutMs = 180_000L

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val cleanData = data.trim()
        if (cleanData.isBlank()) return false

        // New episodes store the exact API endpoint as their data.
        // Keep the pipe-delimited parser for older cached episode data.
        val endpoint = when {
            cleanData.startsWith("$mainUrl/api/streams/series/") -> {
                val validSeriesEndpoint = Regex(
                    "^" + Regex.escape(mainUrl) +
                        "/api/streams/series/\\d+\\?season=\\d+&episode=\\d+$"
                )
                if (!validSeriesEndpoint.matches(cleanData)) return false
                cleanData
            }

            cleanData.startsWith("$mainUrl/api/streams/movie/") -> {
                val validMovieEndpoint = Regex(
                    "^" + Regex.escape(mainUrl) + "/api/streams/movie/\\d+$"
                )
                if (!validMovieEndpoint.matches(cleanData)) return false
                cleanData
            }

            else -> {
                val parts = cleanData.split('|').map { it.trim() }
                val id = parts.firstOrNull()?.toIntOrNull() ?: return false
                if (parts.size >= 3) {
                    val season = parts.getOrNull(1)?.toIntOrNull() ?: return false
                    val episode = parts.getOrNull(2)?.toIntOrNull() ?: return false
                    if (season <= 0 || episode <= 0) return false
                    "$mainUrl/api/streams/series/$id?season=$season&episode=$episode"
                } else {
                    "$mainUrl/api/streams/movie/$id"
                }
            }
        }

        return try {
            val response = app.get(endpoint, timeout = 90L)
            val json = JSONObject(response.text)

            if (!json.optBoolean("success")) return false

            val streams = json.optJSONArray("streams") ?: return false
            var found = false

            for (i in 0 until streams.length()) {
                try {
                    val stream = streams.optJSONObject(i) ?: continue
                    val streamUrl = getString(stream, "url")
                        ?: getString(stream, "link")
                        ?: getString(stream, "file")
                        ?: continue

                    if (!streamUrl.startsWith("https://") &&
                        !streamUrl.startsWith("http://")) continue

                    val provider = getString(stream, "provider")
                        ?: getString(stream, "name")
                        ?: "Stream ${i + 1}"
                    val qualityText = getString(stream, "quality") ?: ""
                    val quality = Regex("(\\d{3,4})")
                        .find(qualityText)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toIntOrNull()
                        ?: if (qualityText.contains("4k", true)) 2160
                        else Qualities.Unknown.value

                    val headersJson = stream.optJSONObject("headers")
                    val headers = mutableMapOf<String, String>()
                    if (headersJson != null) {
                        val keys = headersJson.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val value = headersJson.optString(key)
                            if (value.isNotBlank() && value != "null") {
                                headers[key] = value
                            }
                        }
                    }

                    val referer = getString(stream, "referer")
                        ?: headers.entries.firstOrNull {
                            it.key.equals("referer", true)
                        }?.value
                        ?: ""

                    val subtitleList = stream.optJSONArray("subtitles")
                    if (subtitleList != null) {
                        for (j in 0 until subtitleList.length()) {
                            try {
                                val subtitle = subtitleList.optJSONObject(j) ?: continue
                                val subtitleUrl = getString(subtitle, "url")
                                    ?: getString(subtitle, "file")
                                    ?: getString(subtitle, "src")
                                    ?: continue
                                val subtitleLanguage = getString(subtitle, "lang")
                                    ?: getString(subtitle, "language")
                                    ?: getString(subtitle, "label")
                                    ?: "Unknown"
                                if (subtitleUrl.startsWith("http://") ||
                                    subtitleUrl.startsWith("https://")) {
                                    subtitleCallback.invoke(
                                        SubtitleFile(subtitleLanguage, subtitleUrl)
                                    )
                                }
                            } catch (_: Exception) {
                                continue
                            }
                        }
                    }

                    val isWrapper = streamUrl.contains("hbplay.pages.dev", true) ||
                        streamUrl.contains("hubcloud", true)

                    if (isWrapper) {
                        val extracted = try {
                            loadExtractor(
                                streamUrl,
                                referer.ifBlank { mainUrl },
                                subtitleCallback,
                                callback
                            )
                        } catch (_: Exception) {
                            false
                        }
                        if (extracted) {
                            found = true
                            continue
                        }
                    }

                    val lowerUrl = streamUrl.lowercase()
                    val linkType = when {
                        lowerUrl.substringBefore("?").endsWith(".m3u8") ->
                            ExtractorLinkType.M3U8
                        lowerUrl.substringBefore("?").endsWith(".mpd") ->
                            ExtractorLinkType.DASH
                        else -> ExtractorLinkType.VIDEO
                    }

                    callback.invoke(
                        newExtractorLink(
                            source = provider,
                            name = if (qualityText.isBlank()) provider
                                else "$provider $qualityText",
                            url = streamUrl,
                            type = linkType
                        ) {
                            this.referer = referer
                            this.headers = headers
                            this.quality = quality
                        }
                    )
                    found = true
                } catch (_: Exception) {
                    continue
                }
            }

            found
        } catch (_: Exception) {
            false
        }
    }
}
