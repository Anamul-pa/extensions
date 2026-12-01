package com.vidsrc

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class VidSrcProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.sh"
    override var name = "VidSrc"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "movies" to "Latest Movies",
        "tv" to "Latest TV Shows"
    )

    private fun readJson(url: String): JSONObject? {
        return try {
            JSONObject(app.get(url).text)
        } catch (_: Exception) {
            null
        }
    }

    private fun getString(json: JSONObject, key: String): String? {
        if (json.isNull(key)) return null
        return json.optString(key).takeIf { it.isNotBlank() && it != "null" }
    }

    private fun infoUrl(type: String, id: String): String {
        val safeId = URLEncoder.encode(id, "UTF-8")
        return "$mainUrl/info/$type/$safeId.json"
    }

    private fun itemToSearch(item: JSONObject, isMovie: Boolean): SearchResponse? {
        val title = getString(item, "title") ?: return null
        val tmdbId = getString(item, "tmdb_id")
        val imdbId = getString(item, "imdb_id")
        val id = tmdbId ?: imdbId ?: return null
        val imdbPart = imdbId ?: ""
        val opaqueUrl = if (isMovie) {
            "vidsrc://movie/$id/$imdbPart"
        } else {
            "vidsrc://tv/$id/$imdbPart"
        }
        val poster = getString(item, "poster")
        return if (isMovie) {
            newMovieSearchResponse(title, opaqueUrl, TvType.Movie) {
                this.posterUrl = poster
            }
        } else {
            newTvSeriesSearchResponse(title, opaqueUrl, TvType.TvSeries) {
                this.posterUrl = poster
            }
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val isMovie = request.data == "movies"
        val feed = if (isMovie) {
            "$mainUrl/movies/latest/page-$page.json"
        } else {
            "$mainUrl/tvshows/latest/page-$page.json"
        }

        return try {
            val json = readJson(feed) ?: return newHomePageResponse(request.name, emptyList())
            val results = json.optJSONArray("result")
                ?: return newHomePageResponse(request.name, emptyList())
            val items = mutableListOf<SearchResponse>()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                itemToSearch(item, isMovie)?.let(items::add)
            }

            newHomePageResponse(
                request.name,
                items,
                hasNext = page < json.optInt("pages", page)
            )
        } catch (_: Exception) {
            newHomePageResponse(request.name, emptyList())
        }
    }

    override suspend fun search(query: String): List<SearchResponse> = emptyList()

    override suspend fun load(url: String): LoadResponse? {
        val parts = url.removePrefix("vidsrc://").split("/")
        if (parts.size < 3) return null

        val type = parts[0]
        val id = parts[1]
        val imdbId = parts[2]
        val lookupId = imdbId.ifBlank { id }

        return when (type) {
            "movie" -> {
                val json = readJson(infoUrl("movie", lookupId)) ?: return null
                if (json.optInt("status_code") != 200) return null
                val title = getString(json, "title") ?: return null
                val poster = getString(json, "poster")
                newMovieLoadResponse(title, url, TvType.Movie, "movie|$id|$imdbId") {
                    this.posterUrl = poster
                    this.year = json.optInt("year").takeIf { it > 0 }
                    val rating = json.optDouble("imdb_rating", 0.0)
                    if (rating > 0) this.score = Score.from10(rating)
                    this.plot = "VidSrc quality: " + (getString(json, "quality") ?: "Unknown")
                }
            }

            "tv" -> {
                val json = readJson(infoUrl("tv", lookupId)) ?: return null
                if (json.optInt("status_code") != 200) return null
                val title = getString(json, "title") ?: return null
                val poster = getString(json, "poster")
                val episodes = mutableListOf<Episode>()
                val seasons = json.optJSONArray("seasons")

                if (seasons != null) {
                    for (i in 0 until seasons.length()) {
                        val season = seasons.optJSONObject(i) ?: continue
                        val seasonNumber = season.optInt("season", 0)
                        val firstEpisode = season.optInt("first_episode", 1).coerceAtLeast(1)
                        val lastEpisode = season.optInt(
                            "last_episode",
                            season.optInt("episodes", 0)
                        )
                        if (seasonNumber <= 0 || lastEpisode < firstEpisode) continue

                        for (episodeNumber in firstEpisode..lastEpisode) {
                            episodes.add(
                                newEpisode("tv|$id|$imdbId|$seasonNumber|$episodeNumber") {
                                    this.name = "Episode $episodeNumber"
                                    this.season = seasonNumber
                                    this.episode = episodeNumber
                                    this.posterUrl = poster
                                }
                            )
                        }
                    }
                }

                newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                    this.posterUrl = poster
                    this.year = json.optInt("year").takeIf { it > 0 }
                    val rating = json.optDouble("imdb_rating", 0.0)
                    if (rating > 0) this.score = Score.from10(rating)
                    this.plot = "VidSrc quality: " + (getString(json, "quality") ?: "Unknown")
                }
            }

            else -> null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split("|")
        if (parts.size < 3) return false

        val type = parts[0]
        val id = parts[1]
        val imdbId = parts[2]
        val lookupId = imdbId.ifBlank { id }

        val endpoint = when (type) {
            "movie" -> infoUrl("movie", lookupId)
            "tv" -> {
                if (parts.size < 5) return false
                val season = parts[3].toIntOrNull() ?: return false
                val episode = parts[4].toIntOrNull() ?: return false
                "$mainUrl/info/tv/" + URLEncoder.encode(lookupId, "UTF-8") + "/$season/$episode.json"
            }
            else -> return false
        }

        val json = readJson(endpoint) ?: return false
        if (json.optInt("status_code") != 200) return false

        val embedUrl = getString(json, "embed_url") ?: return false

        // VidSrc documents an iframe embed, not a direct HLS/MP4 URL.
        // Try resolving it through CloudStream's registered extractors.
        return try {
            loadExtractor(embedUrl, "$mainUrl/", subtitleCallback, callback)
        } catch (_: Exception) {
            false
        }
    }
}
