package com.vidsrc

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.network.WebViewResolver
import org.json.JSONObject
import org.json.JSONArray

class VidSrcProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.sh"
    override var name = "VidSrc"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private fun str(json: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            if (!json.isNull(key)) {
                val value = json.optString(key).trim()
                if (value.isNotBlank() && value != "null") return value
            }
        }
        return null
    }
    private fun stableId(json: JSONObject) = str(json, "imdb_id", "tmdb_id", "id")
    private fun poster(json: JSONObject) = str(json, "poster", "poster_url", "image")
    private fun year(json: JSONObject) = str(json, "year", "release_year", "first_air_year")?.toIntOrNull()
    private fun infoUrl(type: String, id: String) = "$mainUrl/info/$type/$id.json"

    private fun embed(json: JSONObject, type: String): String? {
        val urls = listOfNotNull(str(json, "embed_url"), str(json, "embed_url_tmdb"))
        return urls.firstOrNull { it.startsWith("https://") && it.contains("/embed/$type/") }
            ?: urls.firstOrNull { it.startsWith("https://") }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/movies/latest/page-1.json" to "Latest Movies",
        "$mainUrl/tvshows/latest/page-1.json" to "Latest TV Shows"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data.substringBefore("/page-")
        return try {
            val json = JSONObject(app.get("$base/page-$page.json").text)
            val results = json.optJSONArray("result") ?: JSONArray()
            val isTv = base.contains("/tvshows/")
            val items = mutableListOf<SearchResponse>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val id = stableId(item) ?: continue
                val title = str(item, "title", "name", "show_title") ?: continue
                val itemUrl = "$mainUrl/" + (if (isTv) "tv" else "movie") + "/$id"
                val itemPoster = poster(item)
                val itemYear = year(item)
                items.add(if (isTv) {
                    newTvSeriesSearchResponse(title, itemUrl, TvType.TvSeries) {
                        posterUrl = itemPoster
                        year = itemYear
                    }
                } else {
                    newMovieSearchResponse(title, itemUrl, TvType.Movie) {
                        posterUrl = itemPoster
                        year = itemYear
                    }
                })
            }
            newHomePageResponse(request.name, items, hasNext = page < json.optInt("pages", page))
        } catch (_: Exception) {
            newHomePageResponse(request.name, emptyList())
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val id = query.trim()
        if (!id.matches(Regex("^(tt\\d{7,}|\\d{1,12})$"))) return emptyList()
        for (type in listOf("movie", "tv")) {
            try {
                val json = JSONObject(app.get(infoUrl(type, id)).text)
                if (json.optInt("status_code") != 200) continue
                val title = str(json, "title", "show_title", "name") ?: continue
                val stable = stableId(json) ?: id
                val itemUrl = "$mainUrl/$type/$stable"
                return listOf(if (type == "tv") {
                    newTvSeriesSearchResponse(title, itemUrl, TvType.TvSeries) {
                        posterUrl = poster(json)
                        year = year(json)
                    }
                } else {
                    newMovieSearchResponse(title, itemUrl, TvType.Movie) {
                        posterUrl = poster(json)
                        year = year(json)
                    }
                })
            } catch (_: Exception) { continue }
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val isTv = url.contains("/tv/")
        val type = if (isTv) "tv" else "movie"
        val id = url.substringAfterLast("/").trim()
        if (!id.matches(Regex("^(tt\\d{7,}|\\d{1,12})$"))) return null
        return try {
            val json = JSONObject(app.get(infoUrl(type, id)).text)
            if (json.optInt("status_code") != 200) return null
            val title = str(json, "title", "show_title", "name") ?: return null
            val itemPoster = poster(json)
            val itemYear = year(json)
            if (!isTv) {
                val embedUrl = embed(json, "movie") ?: "$mainUrl/embed/movie/$id"
                return newMovieLoadResponse(title, url, TvType.Movie, embedUrl) {
                    posterUrl = itemPoster
                    year = itemYear
                    plot = str(json, "overview", "plot")
                }
            }

            val episodes = mutableListOf<Episode>()
            val seasons = json.optJSONArray("seasons") ?: JSONArray()
            for (i in 0 until seasons.length()) {
                val season = seasons.optJSONObject(i) ?: continue
                val seasonNumber = season.optInt("season_number", season.optInt("season", -1))
                if (seasonNumber <= 0) continue
                val count = season.optInt("episode_count", season.optInt("episodes_count", 0)).coerceIn(0, 100)
                for (episodeNumber in 1..count) {
                    try {
                        val episodeJson = JSONObject(app.get(
                            "$mainUrl/info/tv/$id/$seasonNumber/$episodeNumber.json"
                        ).text)
                        if (episodeJson.optInt("status_code") != 200) continue
                        val episodeTitle = str(episodeJson, "title", "name") ?: "Episode $episodeNumber"
                        val episodeEmbed = embed(episodeJson, "tv")
                            ?: "$mainUrl/embed/tv/$id/$seasonNumber/$episodeNumber"
                        episodes.add(newEpisode(episodeEmbed) {
                            name = episodeTitle
                            season = seasonNumber
                            episode = episodeNumber
                            posterUrl = poster(episodeJson) ?: itemPoster
                            description = str(episodeJson, "overview", "description")
                        })
                    } catch (_: Exception) { continue }
                }
            }
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                posterUrl = itemPoster
                year = itemYear
                plot = str(json, "overview", "plot", "description")
            }
        } catch (_: Exception) { null }
    }

    override val loadLinksTimeoutMs = 180_000L

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embedUrl = data.trim()
        if (!embedUrl.startsWith("$mainUrl/embed/")) return false
        val mediaUrlRegex = Regex("""(?i)^https?://.*\\.(m3u8|mp4)(?:\\?.*)?$""")
        return try {
            val resolver = WebViewResolver(
                interceptUrl = mediaUrlRegex,
                additionalUrls = listOf(mediaUrlRegex),
                userAgent = null,
                useOkhttp = false,
                timeout = 120_000L
            )
            val (mediaRequest, extraRequests) = resolver.resolveUsingWebView(
                url = embedUrl,
                referer = "$mainUrl/"
            )
            val request = mediaRequest ?: extraRequests.firstOrNull {
                mediaUrlRegex.matches(it.url.toString())
            } ?: return false
            val streamUrl = request.url.toString()
            val isM3u8 = streamUrl.substringBefore("?").endsWith(".m3u8", true)
            val headers = request.headers.names().associateWith { key ->
                request.header(key).orEmpty()
            }.filterValues { it.isNotBlank() }
            callback(newExtractorLink(
                source = name,
                name = if (isM3u8) "VidSrc HLS" else "VidSrc MP4",
                url = streamUrl,
                type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                referer = request.header("Referer") ?: embedUrl
                quality = Qualities.Unknown.value
                this.headers = headers
            })
            true
        } catch (_: Exception) { false }
    }
}
