package com.vidsrc

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject

class VidSrcProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.sh"
    override var name = "VidSrc"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private fun jsonString(json: JSONObject, key: String): String? {
        if (json.isNull(key)) return null
        return json.optString(key).takeIf {
            it.isNotBlank() && it != "null"
        }
    }

    private fun jsonInt(json: JSONObject, key: String, fallback: Int = 0): Int {
        return if (json.isNull(key)) fallback else json.optInt(key, fallback)
    }

    private fun validId(id: String): Boolean {
        return id.matches(Regex("^(tt\\d{7,}|\\d{1,12})$"))
    }

    private fun infoUrl(type: String, id: String): String {
        return "$mainUrl/info/$type/$id.json"
    }

    private fun poster(json: JSONObject): String? {
        return jsonString(json, "poster")
            ?: jsonString(json, "poster_url")
            ?: jsonString(json, "posterUrl")
    }

    private fun stableId(json: JSONObject, fallback: String? = null): String? {
        return jsonString(json, "imdb_id")
            ?: jsonString(json, "tmdb_id")
            ?: fallback
    }

    private fun title(json: JSONObject): String? {
        return jsonString(json, "title")
            ?: jsonString(json, "show_title")
    }

    private fun searchResponse(
        json: JSONObject,
        isTv: Boolean,
        fallbackId: String? = null
    ): SearchResponse? {
        val id = stableId(json, fallbackId) ?: return null
        if (!validId(id)) return null
        val itemTitle = title(json)?.takeIf { it.isNotBlank() } ?: return null
        val itemPoster = poster(json)
        val itemYear = jsonInt(json, "year").takeIf { it > 0 }

        return if (isTv) {
            newTvSeriesSearchResponse(
                itemTitle,
                "$mainUrl/tv/$id",
                TvType.TvSeries
            ) {
                posterUrl = itemPoster
                year = itemYear
            }
        } else {
            newMovieSearchResponse(
                itemTitle,
                "$mainUrl/movie/$id",
                TvType.Movie
            ) {
                posterUrl = itemPoster
                year = itemYear
            }
        }
    }

    private suspend fun enrichPoster(item: JSONObject, isTv: Boolean): JSONObject {
        if (poster(item) != null) return item

        val id = stableId(item) ?: return item
        if (!validId(id)) return item

        return try {
            val info = JSONObject(
                app.get(infoUrl(if (isTv) "tv" else "movie", id)).text
            )
            val infoPoster = poster(info)
            if (info.optInt("status_code") == 200 && infoPoster != null) {
                item.put("poster", infoPoster)
            }
            item
        } catch (_: Exception) {
            item
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/movies/latest/page-1.json" to "Latest Movies",
        "$mainUrl/tvshows/latest/page-1.json" to "Latest TV Shows"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        if (page < 1) {
            return newHomePageResponse(request.name, emptyList())
        }

        val pageUrl = request.data.replace(
            Regex("page-\\d+\\.json$"),
            "page-$page.json"
        )

        return try {
            val response = app.get(pageUrl)
            val json = JSONObject(response.text)
            val results = json.optJSONArray("result") ?: JSONArray()
            val isTv = request.data.contains("/tvshows/")
            val items = mutableListOf<SearchResponse>()

            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val enrichedItem = enrichPoster(item, isTv)
                val result = searchResponse(enrichedItem, isTv) ?: continue
                items.add(result)
            }

            val totalPages = jsonInt(json, "pages", page)
            newHomePageResponse(
                request.name,
                items,
                hasNext = page < totalPages
            )
        } catch (_: Exception) {
            newHomePageResponse(request.name, emptyList())
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val id = query.trim()
        if (!validId(id)) return emptyList()

        val movieResults = try {
            val movieJson = JSONObject(app.get(infoUrl("movie", id)).text)
            if (movieJson.optInt("status_code") == 200 &&
                movieJson.optString("type").equals("movie", ignoreCase = true)
            ) {
                listOfNotNull(searchResponse(movieJson, false, id))
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }

        if (movieResults.isNotEmpty()) return movieResults

        return try {
            val tvJson = JSONObject(app.get(infoUrl("tv", id)).text)
            if (tvJson.optInt("status_code") == 200 &&
                tvJson.optString("type").equals("tv", ignoreCase = true)
            ) {
                listOfNotNull(searchResponse(tvJson, true, id))
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val cleanUrl = url.substringBefore("?").trimEnd('/')
        val isTv = cleanUrl.contains("/tv/")
        val id = cleanUrl.substringAfterLast("/")
        if (!validId(id)) return null

        return try {
            val json = JSONObject(
                app.get(infoUrl(if (isTv) "tv" else "movie", id)).text
            )
            if (json.optInt("status_code") != 200) return null

            val itemTitle = title(json)?.takeIf { it.isNotBlank() } ?: return null
            val itemPoster = poster(json)
            val itemYear = jsonInt(json, "year").takeIf { it > 0 }
            val rating = json.optDouble("imdb_rating", 0.0)

            if (!isTv) {
                val embedUrl = jsonString(json, "embed_url")
                    ?: jsonString(json, "embed_url_tmdb")
                    ?: "$mainUrl/embed/movie/$id"

                newMovieLoadResponse(
                    itemTitle,
                    "$mainUrl/movie/$id",
                    TvType.Movie,
                    embedUrl
                ) {
                    posterUrl = itemPoster
                    year = itemYear
                    if (rating > 0.0) score = Score.from10(rating)
                    plot = "VidSrc movie player"
                }
            } else {
                val seasons = json.optJSONArray("seasons") ?: JSONArray()
                val episodes = mutableListOf<Episode>()

                for (i in 0 until seasons.length()) {
                    val seasonItem = seasons.optJSONObject(i) ?: continue
                    val seasonNumber = jsonInt(seasonItem, "season")
                    if (seasonNumber <= 0) continue

                    val firstEpisode = jsonInt(seasonItem, "first_episode", 1)
                        .coerceAtLeast(1)
                    val lastEpisode = jsonInt(
                        seasonItem,
                        "last_episode",
                        jsonInt(seasonItem, "episodes")
                    )
                    if (lastEpisode < firstEpisode) continue

                    for (episodeNumber in firstEpisode..lastEpisode) {
                        episodes.add(
                            newEpisode("$id|$seasonNumber|$episodeNumber") {
                                name = "Episode $episodeNumber"
                                season = seasonNumber
                                episode = episodeNumber
                                posterUrl = itemPoster
                            }
                        )
                    }
                }

                if (episodes.isEmpty()) return null

                newTvSeriesLoadResponse(
                    itemTitle,
                    "$mainUrl/tv/$id",
                    TvType.TvSeries,
                    episodes
                ) {
                    posterUrl = itemPoster
                    year = itemYear
                    if (rating > 0.0) score = Score.from10(rating)
                    plot = "VidSrc TV series"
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
        val embedUrl = if (cleanData.contains("|")) {
            val parts = cleanData.split("|")
            if (parts.size != 3) return false
            val id = parts[0].trim()
            val season = parts[1].toIntOrNull() ?: return false
            val episode = parts[2].toIntOrNull() ?: return false
            if (!validId(id) || season <= 0 || episode <= 0) return false
            "$mainUrl/embed/tv/$id/$season/$episode"
        } else {
            cleanData.takeIf {
                it.startsWith("$mainUrl/embed/movie/") ||
                    it.startsWith("$mainUrl/embed/tv/")
            } ?: return false
        }

        val mediaUrlRegex = Regex(
            """(?i)^https?://.+\.(m3u8|mp4)(?:\?.*)?$"""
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
                url = embedUrl,
                referer = "$mainUrl/"
            )

            val request = mediaRequest ?: extraRequests.firstOrNull {
                mediaUrlRegex.matches(it.url.toString())
            } ?: return false

            val streamUrl = request.url.toString()
            val isM3u8 = streamUrl.substringBefore("?")
                .endsWith(".m3u8", ignoreCase = true)

            callback(
                newExtractorLink(
                    this.name,
                    if (isM3u8) "VidSrc HLS" else "VidSrc MP4",
                    streamUrl,
                    if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    referer = request.header("Referer") ?: embedUrl
                }
            )
            true
        } catch (_: Exception) {
            false
        }
    }
}
