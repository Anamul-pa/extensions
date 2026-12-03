package com.vidsrcwin

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class VidSrcWinProvider : MainAPI() {
    override var mainUrl = "https://vidsrc.win"
    override var name = "VidSrcWin"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val api = "https://moviepire.co"
    private val playerHost = "https://video.moviepire.co"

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
     * MoviePire's public VidSrcWin player is hosted separately from the
     * CAPTCHA-gated vidsrc.win/watch page:
     *   /embed/movie/{tmdb}
     *   /embed/tv/{tmdb}/{season}/{episode}
     *
     * Try CloudStream's registered extractors first. If the player exposes
     * media/iframe URLs in its initial HTML, inspect those as a fallback.
     */
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split("|")
        val id = parts.getOrNull(0)?.toIntOrNull() ?: return false

        val embedUrl = if (parts.size >= 3) {
            val season = parts[1].toIntOrNull() ?: return false
            val episode = parts[2].toIntOrNull() ?: return false
            "$playerHost/embed/tv/$id/$season/$episode"
        } else {
            "$playerHost/embed/movie/$id"
        }

        // Experimental Vidrock resolver fallback, using the approach observed in Zoryva.
        if (tryVidrock(id, parts, subtitleCallback, callback)) return true

        var emitted = false

        // Let CloudStream's supported extractors handle the player if possible.
        try {
            loadExtractor(embedUrl, embedUrl, subtitleCallback) { link ->
                emitted = true
                callback(link)
            }
        } catch (_: Exception) {
            // Continue with the HTML fallback below.
        }

        if (emitted) return true

        return try {
            val page = app.get(
                embedUrl,
                headers = mapOf(
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Referer" to "$mainUrl/",
                    "User-Agent" to requestHeaders()["User-Agent"].orEmpty()
                )
            )
            val document = page.document
            val candidates = linkedSetOf<String>()

            // Static player markup: direct media, source tags, or nested players.
            document.select("video[src], video source[src], source[src], iframe[src]").forEach { element ->
                val value = element.attr("src").trim()
                if (value.isNotBlank()) candidates.add(resolvePlayerUrl(value))
            }

            // Some player revisions put the URL in data attributes instead.
            document.select("[data-src], [data-url], [data-link]").forEach { element ->
                listOf("data-src", "data-url", "data-link").forEach { key ->
                    val value = element.attr(key).trim()
                    if (value.isNotBlank() && (value.startsWith("http") || value.startsWith("//") || value.startsWith("/"))) {
                        candidates.add(resolvePlayerUrl(value))
                    }
                }
            }

            // Last static fallback for HLS/MP4 URLs embedded in inline scripts or JSON.
            val normalizedHtml = page.text.replace("\\/", "/").replace("\\u0026", "&")
            val mediaPattern = Regex("""https?://[^\s"'<>]+?\.(?:m3u8|mp4)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)
            mediaPattern.findAll(normalizedHtml).forEach { match ->
                candidates.add(match.value)
            }

            for (candidate in candidates) {
                if (!candidate.startsWith("http://") && !candidate.startsWith("https://")) continue

                if (candidate.contains(".m3u8", true) || candidate.contains(".mp4", true)) {
                    callback(
                        newExtractorLink(
                            name,
                            "$name - Direct source",
                            candidate,
                            ExtractorLinkType.VIDEO
                        ) {
                            this.referer = embedUrl
                        }
                    )
                    emitted = true
                } else {
                    try {
                        loadExtractor(candidate, embedUrl, subtitleCallback) { link ->
                            emitted = true
                            callback(link)
                        }
                    } catch (_: Exception) {
                        // Ignore unsupported player frames and try the next candidate.
                    }
                }
            }

            emitted
        } catch (_: Exception) {
            emitted
        }
    }


    private suspend fun tryVidrock(id: Int, parts: List<String>, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        return try {
            val key = fetchVidrockKey() ?: return false
            val season = parts.getOrNull(1)?.toIntOrNull()
            val episode = parts.getOrNull(2)?.toIntOrNull()
            val kind = if (season != null && episode != null) "tv" else "movie"
            val plainId = if (kind == "tv") id.toString() + "_" + season + "_" + episode else id.toString()
            val encryptedId = encryptVidrockId(plainId, key) ?: return false
            val response = app.get("https://vidrock.net/api/$kind/$encryptedId", headers = mapOf(
                "User-Agent" to requestHeaders()["User-Agent"].orEmpty(),
                "Accept" to "application/json,text/plain,*/*;q=0.8",
                "Origin" to "https://vidrock.net",
                "Referer" to "https://vidrock.net/"
            ))
            if (response.code !in 200..399) return false
            val candidates = linkedSetOf<String>()
            fun walk(value: Any?) {
                when (value) {
                    is JSONObject -> {
                        val keys = value.keys()
                        while (keys.hasNext()) {
                            val child = value.opt(keys.next())
                            if (child is String) normalizeVidrockUrl(child)?.let(candidates::add)
                            walk(child)
                        }
                    }
                    is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
                    is String -> Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(value).forEach {
                        normalizeVidrockUrl(it.value)?.let(candidates::add)
                    }
                }
            }
            runCatching { walk(JSONObject(response.text)) }
            runCatching { walk(JSONArray(response.text)) }
            Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(response.text).forEach {
                normalizeVidrockUrl(it.value)?.let(candidates::add)
            }
            var found = false
            for (candidate in candidates) {
                val lower = candidate.lowercase()
                if (listOf(".m3u8", ".mp4", ".mkv", ".webm").any { lower.contains(it) }) {
                    callback(newExtractorLink(name, "$name - Vidrock", candidate, ExtractorLinkType.VIDEO) {
                        this.referer = "https://vidrock.net/"
                    })
                    found = true
                } else {
                    runCatching {
                        loadExtractor(candidate, "https://vidrock.net/", subtitleCallback) { link ->
                            found = true
                            callback(link)
                        }
                    }
                }
            }
            found
        } catch (_: Exception) { false }
    }

    private suspend fun fetchVidrockKey(): String? {
        return try {
            val page = app.get("https://vidrock.net/", headers = mapOf(
                "User-Agent" to requestHeaders()["User-Agent"].orEmpty(),
                "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
                "Referer" to "https://vidrock.net/"
            ))
            if (page.code !in 200..399) return null
            val scripts = linkedSetOf<String>()
            page.document.select("script[src]").forEach {
                val url = it.absUrl("src")
                if (url.startsWith("http")) scripts.add(url)
            }
            val bodies = scripts.take(18).mapNotNull { url ->
                runCatching { app.get(url, headers = mapOf(
                    "User-Agent" to requestHeaders()["User-Agent"].orEmpty(),
                    "Referer" to "https://vidrock.net/"
                )).text }.getOrNull()
            }
            val patterns = listOf(
                Regex("""(?i)(?:const|let|var)\s+qw\s*=\s*["']([^"']+)["']"""),
                Regex("""(?i)["']qw["']\s*[:=]\s*["']([^"']+)["']""")
            )
            for (body in bodies) for (pattern in patterns) {
                val key = pattern.find(body)?.groupValues?.getOrNull(1)
                if (!key.isNullOrBlank() && key.length >= 16) return key
            }
            null
        } catch (_: Exception) { null }
    }

    private fun encryptVidrockId(value: String, key: String): String? = runCatching {
        val rawKey = key.toByteArray(Charsets.UTF_8)
        if (rawKey.size < 16) return null
        val aesKey = if (rawKey.size == 16 || rawKey.size == 24 || rawKey.size == 32) rawKey
            else MessageDigest.getInstance("SHA-256").digest(rawKey)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(rawKey.copyOfRange(0, 16)))
        Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }.getOrNull()

    private fun normalizeVidrockUrl(raw: String): String? {
        val value = raw.trim().trim('"', '\'').replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        return when {
            value.startsWith("https://", true) || value.startsWith("http://", true) -> value
            value.startsWith("//") -> "https:$value"
            else -> null
        }
    }

    private fun resolvePlayerUrl(value: String): String {
        val clean = value.trim().replace("&amp;", "&")
        return when {
            clean.startsWith("https://", true) || clean.startsWith("http://", true) -> clean
            clean.startsWith("//") -> "https:$clean"
            clean.startsWith("/") -> "$playerHost$clean"
            else -> "$playerHost/$clean"
        }
    }
}
