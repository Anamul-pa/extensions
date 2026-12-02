package com.vidsrcwin

import com.lagradost.cloudstream3.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class VidSrcWinProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.win"
    override var name = "VidSrcWin"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val api = "https://moviepire.co"

    private fun requestHeaders() = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Referer" to "$mainUrl/",
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
    )

    private fun JSONObject.string(key: String): String? {
        if (isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() && it != "null" }
    }

    private fun JSONObject.objectData(): JSONObject? =
        optJSONObject("data")

    private fun itemToSearch(item: JSONObject): SearchResponse? {
        val id = item.optInt("id", 0)
        val title = item.string("title") ?: return null
        val type = item.string("type") ?: return null
        if (id <= 0) return null

        val poster = item.string("poster")
        val isMovie = type.equals("movie", true)
        val itemUrl = if (isMovie) "$api/movie/$id" else "$api/series/$id"

        return if (isMovie) {
            newMovieSearchResponse(title, itemUrl, TvType.Movie) {
                posterUrl = poster
            }
        } else {
            newTvSeriesSearchResponse(title, itemUrl, TvType.TvSeries) {
                posterUrl = poster
            }
        }
    }

    override val mainPage = mainPageOf(
        "$api/browse" to "Trending movies this week",
        "$api/browse" to "Trending series this week",
        "$api/browse" to "Popular movies",
        "$api/browse" to "Popular series",
        "$api/browse" to "Top rated movies",
        "$api/browse" to "Top rated series",
        "$api/browse" to "Upcoming movies",
        "$api/browse" to "On the air series"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        if (page > 1) {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }

        return try {
            val response = app.get("$api/browse", headers = requestHeaders())
            val root = JSONObject(response.text)
            if (!root.optBoolean("success")) {
                return newHomePageResponse(request.name, emptyList())
            }

            val data = root.objectData() ?: return newHomePageResponse(request.name, emptyList())
            val collections = data.optJSONArray("collections") ?: JSONArray()
            val wanted = request.name.trim().lowercase()
            var selected = JSONArray()

            for (i in 0 until collections.length()) {
                val collection = collections.optJSONObject(i) ?: continue
                val title = collection.string("title") ?: continue
                if (title.trim().lowercase() == wanted) {
                    selected = collection.optJSONArray("items") ?: JSONArray()
                    break
                }
            }

            val items = mutableListOf<SearchResponse>()
            for (i in 0 until selected.length()) {
                val item = selected.optJSONObject(i) ?: continue
                itemToSearch(item)?.let(items::add)
            }

            newHomePageResponse(request.name, items, hasNext = false)
        } catch (_: Exception) {
            newHomePageResponse(request.name, emptyList())
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()

        return try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val response = app.get("$api/search?q=$encoded", headers = requestHeaders())
            val root = JSONObject(response.text)
            if (!root.optBoolean("success")) return emptyList()

            val results = root.optJSONArray("data") ?: JSONArray()
            val items = mutableListOf<SearchResponse>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                itemToSearch(item)?.let(items::add)
            }
            items
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            val id = url.substringAfterLast("/").substringBefore("?").toIntOrNull()
                ?: return null
            val isMovie = url.contains("/movie/")
            val endpoint = if (isMovie) "$api/movie/$id" else "$api/series/$id"

            val response = app.get(endpoint, headers = requestHeaders())
            val root = JSONObject(response.text)
            if (!root.optBoolean("success")) return null

            val item = root.objectData() ?: return null
            val title = item.string("title") ?: return null
            val images = item.optJSONObject("images")
            val poster = images?.string("poster")
            val backdrop = images?.string("backdrop")
            val description = item.string("description")
            val year = item.string("date")?.take(4)?.toIntOrNull()
            val rating = item.optDouble("rating", 0.0)

            if (isMovie) {
                return newMovieLoadResponse(
                    title,
                    endpoint,
                    TvType.Movie,
                    id.toString()
                ) {
                    posterUrl = poster
                    backgroundPosterUrl = backdrop
                    plot = description
                    this.year = year
                    if (rating > 0) score = Score.from10(rating / 10.0)
                }
            }

            val episodes = mutableListOf<Episode>()
            val seasonCount = item.optInt("seasons", 0).coerceIn(0, 60)

            for (seasonNumber in 1..seasonCount) {
                try {
                    val seasonResponse = app.get(
                        "$api/episodes/$id?s=$seasonNumber",
                        headers = requestHeaders()
                    )
                    val seasonRoot = JSONObject(seasonResponse.text)
                    if (!seasonRoot.optBoolean("success")) continue

                    val episodeArray = seasonRoot.optJSONArray("data") ?: continue
                    for (i in 0 until episodeArray.length()) {
                        val episodeItem = episodeArray.optJSONObject(i) ?: continue
                        val episodeNumber = episodeItem.optInt("number", 0)
                        if (episodeNumber <= 0) continue

                        episodes.add(
                            newEpisode("$id|$seasonNumber|$episodeNumber") {
                                name = episodeItem.string("title") ?: "Episode $episodeNumber"
                                season = seasonNumber
                                episode = episodeNumber
                                description = episodeItem.string("description")
                                posterUrl = episodeItem.string("image") ?: poster
                                runtime = episodeItem.optInt("runtime", 0).takeIf { it > 0 }
                            }
                        )
                    }
                } catch (_: Exception) {
                    // Keep the series page available if one season endpoint fails.
                }
            }

            newTvSeriesLoadResponse(
                title,
                endpoint,
                TvType.TvSeries,
                episodes
            ) {
                posterUrl = poster
                backgroundPosterUrl = backdrop
                plot = description
                this.year = year
                if (rating > 0) score = Score.from10(rating / 10.0)
            }
        } catch (_: Exception) {
            null
        }
    }

    // Playback is intentionally not wired to VidSrcWin's source-resolver API.
    // This provider currently exposes catalogue, metadata, and episode listings only.
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = false
}
