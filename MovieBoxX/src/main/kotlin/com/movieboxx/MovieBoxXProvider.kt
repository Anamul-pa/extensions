package com.movieboxx

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Metadata/discovery only. Jikan, TVmaze and TMDB metadata do not grant video rights.
 * No unverified stream resolver or fabricated playable episode URL is included.
 */
class MovieBoxXProvider : MainAPI() {
    override var mainUrl = "https://tmdb-embed-api-28es.onrender.com"
    override var name = "MovieBoxX"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private val tmdb = "https://tmdb-embed-api-28es.onrender.com"
    private val jikan = "https://api.jikan.moe/v4"
    private val tvmaze = "https://api.tvmaze.com"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun str(o: JSONObject, k: String): String? = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
    private fun poster(path: String?): String? = when {
        path.isNullOrBlank() -> null
        path.startsWith("http") -> path
        else -> "https://image.tmdb.org/t/p/w500$path"
    }
    private fun tvPoster(o: JSONObject): String? = o.optJSONObject("image")?.optString("medium")?.takeIf { it.startsWith("http") }

    private fun tmdbItem(o: JSONObject, defaultType: String? = null): SearchResponse? {
        val id = o.optInt("id", 0)
        if (id <= 0) return null
        val type = str(o, "media_type") ?: defaultType ?: return null
        val movie = type.equals("movie", true)
        if (!movie && !type.equals("tv", true)) return null
        val title = str(o, "title") ?: str(o, "name") ?: return null
        val url = if (movie) "$mainUrl/movie/$id" else "$mainUrl/tv/$id"
        return if (movie) newMovieSearchResponse(title, url, TvType.Movie) {
            posterUrl = poster(str(o, "poster_path"))
        } else newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
            posterUrl = poster(str(o, "poster_path"))
        }
    }
    private fun tvItem(o: JSONObject): SearchResponse? {
        val id = o.optInt("id", 0)
        val title = str(o, "name") ?: return null
        if (id <= 0) return null
        return newTvSeriesSearchResponse(title, "$mainUrl/tvmaze/$id", TvType.TvSeries) {
            posterUrl = tvPoster(o)
            year = str(o, "premiered")?.take(4)?.toIntOrNull()
        }
    }
    private fun animeItem(o: JSONObject): SearchResponse? {
        val id = o.optInt("mal_id", 0)
        if (id <= 0) return null
        val title = str(o, "title_english") ?: str(o, "title") ?: "Anime $id"
        val image = o.optJSONObject("images")?.optJSONObject("jpg")?.optString("image_url")
        return newAnimeSearchResponse(title, "$mainUrl/anime/$id", TvType.Anime) {
            posterUrl = image?.takeIf { it.startsWith("http") }
        }
    }

    override val mainPage = mainPageOf(
        "$tmdb/api/tmdb/list?category=trending" to "Trending Movies & TV",
        "$tmdb/api/tmdb/list?category=popular-movies" to "Popular Movies",
        "$tmdb/api/tmdb/list?category=popular-tv" to "Popular TV Shows",
        "mbx:tvmaze:page:0" to "Latest TV Shows",
        "mbx:jikan:now" to "Currently Airing Anime",
        "mbx:jikan:upcoming" to "Upcoming Anime"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse = try {
        when {
            request.data.startsWith("mbx:tvmaze:page:") -> {
                val p = request.data.substringAfterLast(":").toIntOrNull() ?: 0
                val arr = JSONArray(app.get("$tvmaze/shows?page=${p + page - 1}").text)
                val items = (0 until arr.length()).mapNotNull { tvItem(arr.optJSONObject(it) ?: return@mapNotNull null) }
                newHomePageResponse(request.name, items, hasNext = arr.length() >= 240)
            }
            request.data == "mbx:jikan:now" || request.data == "mbx:jikan:upcoming" -> {
                val season = if (request.data.endsWith("now")) "now" else "upcoming"
                val json = JSONObject(app.get("$jikan/seasons/$season?page=$page&limit=24&sfw=true").text)
                val arr = json.optJSONArray("data") ?: JSONArray()
                val items = (0 until arr.length()).mapNotNull { animeItem(arr.optJSONObject(it) ?: return@mapNotNull null) }
                newHomePageResponse(request.name, items, hasNext = json.optJSONObject("pagination")?.optBoolean("has_next_page") == true)
            }
            else -> {
                val separator = if (request.data.contains("?")) "&" else "?"
                val target = if (page > 1) "${request.data}${separator}page=$page" else request.data
                val json = JSONObject(app.get(target).text)
                val arr = json.optJSONArray("results") ?: JSONArray()
                val category = request.data.substringAfter("category=", "").substringBefore("&")
                val defaultType = when (category) { "popular-movies" -> "movie"; "popular-tv" -> "tv"; else -> null }
                val items = (0 until arr.length()).mapNotNull { tmdbItem(arr.optJSONObject(it) ?: return@mapNotNull null, defaultType) }
                newHomePageResponse(request.name, items, hasNext = json.optInt("page", page) < json.optInt("totalPages", page))
            }
        }
    } catch (_: Exception) { newHomePageResponse(request.name, emptyList()) }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val out = mutableListOf<SearchResponse>()
        try {
            val json = JSONObject(app.get("$tmdb/api/tmdb/search?query=${enc(query.trim())}").text)
            val arr = json.optJSONArray("results") ?: JSONArray()
            for (i in 0 until arr.length()) tmdbItem(arr.optJSONObject(i) ?: continue)?.let(out::add)
        } catch (_: Exception) { }
        try {
            val arr = JSONArray(app.get("$tvmaze/search/shows?q=${enc(query.trim())}").text)
            for (i in 0 until arr.length()) tvItem(arr.optJSONObject(i)?.optJSONObject("show") ?: continue)?.let(out::add)
        } catch (_: Exception) { }
        try {
            val json = JSONObject(app.get("$jikan/anime?q=${enc(query.trim())}&limit=15&sfw=true").text)
            val arr = json.optJSONArray("data") ?: JSONArray()
            for (i in 0 until arr.length()) animeItem(arr.optJSONObject(i) ?: continue)?.let(out::add)
        } catch (_: Exception) { }
        return out.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? = try {
        when {
            url.startsWith("$mainUrl/movie/") || url.startsWith("$mainUrl/tv/") -> {
                val movie = url.startsWith("$mainUrl/movie/")
                val id = url.substringAfterLast("/").toIntOrNull() ?: return null
                val endpoint = if (movie) "$tmdb/api/tmdb/movie/$id" else "$tmdb/api/tmdb/tv/$id"
                val json = JSONObject(app.get(endpoint).text)
                if (!json.optBoolean("success")) return null
                val title = str(json, "title") ?: str(json, "name") ?: return null
                val posterUrl = poster(str(json, "poster_path"))
                val backdrop = str(json, "backdrop_path")?.let { if (it.startsWith("http")) it else "https://image.tmdb.org/t/p/w1280$it" }
                val overview = str(json, "overview")
                val year = (str(json, "release_date") ?: str(json, "first_air_date"))?.take(4)?.toIntOrNull()
                val rating = json.optDouble("vote_average", 0.0)
                if (movie) newMovieLoadResponse(title, url, TvType.Movie, id.toString()) {
                    this.posterUrl = posterUrl; backgroundPosterUrl = backdrop; plot = overview; this.year = year
                    if (rating > 0) score = Score.from10(rating)
                } else {
                    val episodes = mutableListOf<Episode>()
                    val seasons = json.optJSONArray("seasons") ?: JSONArray()
                    for (i in 0 until seasons.length()) {
                        val seasonObject = seasons.optJSONObject(i) ?: continue
                        val sn = seasonObject.optInt("season_number", 0)
                        if (sn <= 0) continue
                        try {
                            val seasonResponse = JSONObject(app.get("$tmdb/api/tmdb/tv/$id/season/$sn").text)
                            val eps = seasonResponse.optJSONArray("episodes") ?: continue
                            for (j in 0 until eps.length()) {
                                val ep = eps.optJSONObject(j) ?: continue
                                val en = ep.optInt("episode_number", 0)
                                if (en <= 0) continue
                                episodes.add(newEpisode("mbx:metadata-only") {
                                    this.name = str(ep, "name") ?: "Episode $en"
                                    this.season = sn
                                    this.episode = en
                                    description = str(ep, "overview")
                                    this.posterUrl = poster(str(ep, "still_path")) ?: posterUrl
                                })
                            }
                        } catch (_: Exception) { }
                    }
                    newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                        this.posterUrl = posterUrl; backgroundPosterUrl = backdrop; plot = overview; this.year = year
                        if (rating > 0) score = Score.from10(rating)
                    }
                }
            }
            url.startsWith("$mainUrl/tvmaze/") -> {
                val id = url.substringAfterLast(":").toIntOrNull() ?: return null
                val json = JSONObject(app.get("$tvmaze/shows/$id?embed=episodes").text)
                val title = str(json, "name") ?: return null
                val arr = json.optJSONObject("_embedded")?.optJSONArray("episodes") ?: JSONArray()
                val episodes = mutableListOf<Episode>()
                for (i in 0 until arr.length()) {
                    val ep = arr.optJSONObject(i) ?: continue
                    val en = ep.optInt("number", 0); val sn = ep.optInt("season", 0)
                    if (en <= 0 || sn <= 0) continue
                    episodes.add(newEpisode("mbx:metadata-only") {
                        name = str(ep, "name") ?: "Episode $en"; season = sn; episode = en
                        description = str(ep, "summary")?.replace(Regex("<[^>]*>"), "")
                        posterUrl = tvPoster(ep)
                    })
                }
                newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                    posterUrl = tvPoster(json)
                    plot = str(json, "summary")?.replace(Regex("<[^>]*>"), "")
                    year = str(json, "premiered")?.take(4)?.toIntOrNull()
                }
            }
            url.startsWith("$mainUrl/anime/") -> {
                val id = url.substringAfterLast(":").toIntOrNull() ?: return null
                val json = JSONObject(app.get("$jikan/anime/$id/full").text)
                val data = json.optJSONObject("data") ?: return null
                val title = str(data, "title_english") ?: str(data, "title") ?: "Anime $id"
                val posterUrl = data.optJSONObject("images")?.optJSONObject("jpg")?.optString("large_image_url")?.takeIf { it.startsWith("http") }
                val episodes = mutableListOf<Episode>()
                val total = data.optInt("episodes", 0).coerceIn(0, 1000)
                for (n in 1..total) episodes.add(newEpisode("mbx:metadata-only") { name = "Episode $n"; episode = n })
                newAnimeLoadResponse(title, url, TvType.Anime) {
                    this.posterUrl = posterUrl; plot = str(data, "synopsis")
                    year = data.optJSONObject("aired")?.optString("from")?.take(4)?.toIntOrNull()
                    addEpisodes(DubStatus.Subbed, episodes)
                }
            }
            else -> null
        }
    } catch (_: Exception) { null }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = false
}