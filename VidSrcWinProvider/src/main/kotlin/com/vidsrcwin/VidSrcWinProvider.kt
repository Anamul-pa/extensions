package com.vidsrcwin

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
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
                            newEpisode(
                                JSONObject().apply {
                                    put("id", id)
                                    put("season", seasonNumber)
                                    put("episode", episodeNumber)
                                }.toString()
                            ) {
                                this.name = episodeItem.string("title") ?: "Episode $episodeNumber"
                                this.season = seasonNumber
                                this.episode = episodeNumber
                                this.description = episodeItem.string("description")
                                this.posterUrl = episodeItem.string("image") ?: poster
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

    /**
     * Brelix is VidSrcWin's default source. Its frontend builds:
     *   https://vidsrc.party/movie/{tmdbId}
     *   https://vidsrc.party/tv/{tmdbId}/{season}/{episode}
     *
     * The player requests its HLS playlist through /p/{videoId}/{base64url}.
     * The decoded payload contains the signed proxy URL (master.m3u8). Media
     * playlist entries are also /p/ URLs, but decode to segment.ts requests.
     */
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Episode metadata is stored as JSON to avoid fixUrl() changing it.
        val episodeData = runCatching { JSONObject(data) }.getOrNull()
        val legacyParts = data.substringAfterLast("/").split("|")
        val id = episodeData?.optInt("id", 0)?.takeIf { it > 0 }
            ?: legacyParts.getOrNull(0)?.toIntOrNull()
            ?: return false
        val season = episodeData?.optInt("season", 0)?.takeIf { it > 0 }
            ?: legacyParts.getOrNull(1)?.toIntOrNull()
        val episode = episodeData?.optInt("episode", 0)?.takeIf { it > 0 }
            ?: legacyParts.getOrNull(2)?.toIntOrNull()

        val isEpisode = season != null && episode != null
        val userAgent = requestHeaders()["User-Agent"].orEmpty()
        val emittedLinks = mutableListOf<ExtractorLink>()

        // Source 1: keep the existing Brelix resolver unchanged in behaviour.
        val brelixPlayerUrl = if (isEpisode) {
            "https://vidsrc.party/tv/$id/$season/$episode"
        } else {
            "https://vidsrc.party/movie/$id"
        }
        val brelixHeaders = mapOf(
            "Accept" to "*/*",
            "Referer" to brelixPlayerUrl,
            "Origin" to "https://vidsrc.party",
            "User-Agent" to userAgent
        )

        try {
            val brelixResolver = WebViewResolver(
                interceptUrl = Regex("""(?i)(?:\.m3u8(?:$|[?#])|/v/[^/?#]+/stream(?:/|$|[?#]))"""),
                additionalUrls = listOf(
                    Regex("""(?i)/p/[^/]+/"""),
                    Regex("""(?i)/v/[^/]+/stream(?:$|[?#])""")
                ),
                userAgent = userAgent,
                useOkhttp = false,
                timeout = 40_000L
            )

            val (intercepted, collected) = brelixResolver.resolveUsingWebView(
                url = brelixPlayerUrl,
                referer = brelixPlayerUrl,
                headers = brelixHeaders
            ) { request ->
                isPlaylistRequest(request.url.toString())
            }

            val playlistRequest = intercepted?.takeIf {
                isPlaylistRequest(it.url.toString())
            } ?: collected.firstOrNull {
                isPlaylistRequest(it.url.toString())
            }

            if (playlistRequest != null) {
                val streamHeaders = brelixHeaders.toMutableMap()
                listOf("User-Agent", "Referer", "Origin", "Cookie").forEach { header ->
                    playlistRequest.header(header)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { streamHeaders[header] = it }
                }

                val brelixLinks = M3u8Helper.generateM3u8(
                    source = "$name - Brelix",
                    streamUrl = playlistRequest.url.toString(),
                    referer = brelixPlayerUrl,
                    headers = streamHeaders,
                    name = "Brelix"
                )
                emittedLinks += brelixLinks
                brelixLinks.forEach(callback)
            }
        } catch (_: Exception) {
            // A failed Brelix attempt must not prevent the Bolt source below.
        }

        // Source 2: Bolt. The player creates a per-title, signed M3U8 URL.
        // Never hardcode the observed api_key or media ID: capture the live URL.
        val boltPlayerUrl = if (isEpisode) {
            "https://vidbolt.xyz/tv/$id/$season/$episode"
        } else {
            "https://vidbolt.xyz/movie/$id"
        }
        // Let Android WebView use its native user agent for Bolt. The old
        // desktop Chrome UA was copied from the catalogue request and can make
        // the embedded HLS player behave differently from a real mobile browser.
        val boltHeaders = mapOf(
            "Accept" to "*/*",
            "Referer" to "https://vidbolt.xyz/",
            "Origin" to "https://vidbolt.xyz"
        )

        try {
            val boltPlaylistPattern =
                Regex("""(?i)^https?://img\.rousav\.tech/.+\.m3u8(?:[?#].*)?$""")
            val boltResolver = WebViewResolver(
                interceptUrl = boltPlaylistPattern,
                additionalUrls = listOf(boltPlaylistPattern),
                userAgent = null,
                useOkhttp = false,
                timeout = 35_000L
            )

            val (intercepted, collected) = boltResolver.resolveUsingWebView(
                url = boltPlayerUrl,
                referer = boltPlayerUrl,
                headers = boltHeaders
            ) { request ->
                isBoltPlaylistRequest(request.url.toString())
            }

            val playlistRequest = intercepted?.takeIf {
                isBoltPlaylistRequest(it.url.toString())
            } ?: collected.firstOrNull {
                isBoltPlaylistRequest(it.url.toString())
            }

            if (playlistRequest != null) {
                val streamHeaders = boltHeaders.toMutableMap()
                listOf("User-Agent", "Referer", "Origin", "Cookie").forEach { header ->
                    playlistRequest.header(header)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { streamHeaders[header] = it }
                }

                val boltLinks = M3u8Helper.generateM3u8(
                    source = "$name - Bolt",
                    streamUrl = playlistRequest.url.toString(),
                    referer = "https://vidbolt.xyz/",
                    headers = streamHeaders,
                    name = "Bolt"
                )
                emittedLinks += boltLinks
                boltLinks.forEach(callback)
            }
        } catch (_: Exception) {
            // Bolt may be unavailable for a title; keep any Brelix link usable.
        }

        return emittedLinks.isNotEmpty()
    }

    /** Only accept Bolt's actual HLS playlists, not subtitle or media segments. */
    private fun isBoltPlaylistRequest(rawUrl: String): Boolean {
        return rawUrl.startsWith("https://img.rousav.tech/", ignoreCase = true) &&
            Regex("""(?i)\.m3u8(?:$|[?#])""").containsMatchIn(rawUrl)
    }

    /**
     * VidSrc Party wraps both the master playlist and every media segment in
     * /p/{id}/{base64url}. Only stop WebView on the playlist request, not on
     * the first segment.ts request.
     */
    private fun isPlaylistRequest(rawUrl: String): Boolean {
        if (rawUrl.contains(".m3u8", ignoreCase = true)) return true
        if (Regex("""(?i)/v/[^/]+/stream(?:$|[?#])""").containsMatchIn(rawUrl)) return true

        val encodedPayload = rawUrl
            .substringBefore("#")
            .substringBefore("?")
            .substringAfterLast("/")
            .trim()

        if (encodedPayload.isBlank()) return false

        val decoded = runCatching {
            val padded = encodedPayload + "=".repeat((4 - encodedPayload.length % 4) % 4)
            String(
                Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP),
                Charsets.UTF_8
            )
        }.getOrNull() ?: return false

        return decoded.contains(".m3u8", ignoreCase = true)
    }
}
