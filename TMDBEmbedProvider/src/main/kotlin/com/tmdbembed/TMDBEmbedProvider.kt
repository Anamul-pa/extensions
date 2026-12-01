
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

    override val hasMainPage = false
    override val hasQuickSearch = true

    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )

    private val imageBase = "https://image.tmdb.org/t/p"

    private fun poster(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return "$imageBase/w500$path"
    }

    private fun backdrop(path: String?): String? {
        if (path.isNullOrBlank()) return null
        return "$imageBase/w1280$path"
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

    private fun isMovie(json: JSONObject): Boolean {
        return getString(json, "media_type")
            .equals("movie", true)
    }

    private fun searchItem(
        json: JSONObject
    ): SearchResponse? {

        val id = json.optInt("id", 0)
        if (id <= 0) return null

        val movie = isMovie(json)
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
                posterUrl = poster(
                    getString(json, "poster_path")
                )
            }
        } else {
            newTvSeriesSearchResponse(
                title,
                url,
                TvType.TvSeries
            ) {
                posterUrl = poster(
                    getString(json, "poster_path")
                )
            }
        }
    }

    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        if (query.isBlank()) return emptyList()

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
            val item = results.optJSONObject(i)
                ?: continue

            val result = searchItem(item)
                ?: continue

            items.add(result)
        }

        return items
    }

    override suspend fun load(
        url: String
    ): LoadResponse? {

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

            val season = seasons.optJSONObject(i)
                ?: continue

            val seasonNumber = season.optInt(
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

                val episodeList =
                    seasonJson.optJSONArray("episodes")
                        ?: continue

                for (j in 0 until episodeList.length()) {

                    val episode = episodeList.optJSONObject(j)
                        ?: continue

                    val episodeNumber = episode.optInt(
                        "episode_number",
                        0
                    )

                    if (episodeNumber <= 0) continue

                    val episodeName = getString(
                        episode,
                        "name"
                    ) ?: "Episode $episodeNumber"

                    val episodeOverview = getString(
                        episode,
                        "overview"
                    )

                    val stillPath = poster(
                        getString(episode, "still_path")
                    ) ?: posterUrl

                    episodes.add(
                        newEpisode(
                            "$id|$seasonNumber|$episodeNumber"
                        ) {
                            this.name = episodeName

                            // Fixed: explicitly use Episode properties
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

        return newTvSeriesLoadResponse(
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
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val parts = data.split("|")

        if (parts.isEmpty()) return false

        val id = parts[0].toIntOrNull()
            ?: return false

        val endpoint = if (parts.size >= 3) {

            val season = parts[1].toIntOrNull()
                ?: return false

            val episode = parts[2].toIntOrNull()
                ?: return false

            "$mainUrl/api/streams/series/$id?season=$season&episode=$episode"

        } else {

            "$mainUrl/api/streams/movie/$id"
        }

        return try {

            val response = app.get(endpoint)
            val json = JSONObject(response.text)

            if (!json.optBoolean("success")) {
                return false
            }

            val streams = json.optJSONArray("streams")
                ?: return false

            var found = false

            for (i in 0 until streams.length()) {

                val stream = streams.optJSONObject(i)
                    ?: continue

                val streamUrl = getString(
                    stream,
                    "url"
                ) ?: getString(
                    stream,
                    "link"
                ) ?: continue

                if (
                    !streamUrl.startsWith("https://") &&
                    !streamUrl.startsWith("http://")
                ) continue

                val provider = getString(
                    stream,
                    "provider"
                ) ?: name

                val qualityText = getString(
                    stream,
                    "quality"
                ) ?: ""

                val quality = Regex("(\\d{3,4})")
                    .find(qualityText)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toIntOrNull()
                    ?: Qualities.Unknown.value

                val isM3u8 = streamUrl.contains(
                    ".m3u8",
                    ignoreCase = true
                )

                callback.invoke(
                    newExtractorLink(
                        source = provider,
                        name = "$provider $qualityText",
                        url = streamUrl,
                        type = if (isM3u8) {
                            ExtractorLinkType.M3U8
                        } else {
                            ExtractorLinkType.VIDEO
                        }
                    ) {
                        this.referer = mainUrl
                        this.quality = quality
                    }
                )

                found = true
            }

            found

        } catch (_: Exception) {
            false
        }
    }
}
