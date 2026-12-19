package com.deadtoons

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class DeadToonsProvider : MainAPI() {
    override var mainUrl = "https://deadtoons.sbs"
    override var name = "Deadtoons"
    override val hasMainPage = true
    override var lang = "hi"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val aniDiskBase = "https://anidisk.org"
    private val deadbaseApiBase = "https://api.deadbase.host"
    private val defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    override val mainPage = mainPageOf(
        "" to "Recently Updated",
        "category/live-action" to "Live Action",
        "category/eng-subbed" to "Eng Subbed",
        "category/fan-dubbed" to "Fan Dubbed",
        "genre/action" to "Action"
    )

    private fun cleanText(raw: String?): String? {
        if (raw == null) return null
        val t = raw
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (t.isEmpty()) null else t
    }

    private fun toAbsoluteUrl(raw: String?, base: String = mainUrl): String? {
        val t = raw?.replace("\\/", "/")?.trim() ?: return null
        if (t.isEmpty()) return null
        return when {
            t.startsWith("https://") || t.startsWith("http://") -> t
            t.startsWith("//") -> "https:$t"
            t.startsWith("/") -> "$base$t"
            else -> "$base/$t"
        }
    }

    private fun extractOrigin(url: String): String {
        return try {
            val uri = java.net.URI(url)
            if (uri.scheme != null && uri.host != null) "${uri.scheme}://${uri.host}" else aniDiskBase
        } catch (_: Exception) {
            aniDiskBase
        }
    }

    private fun isValidStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("/embed/") || lower.contains("/e/")) return false
        if (lower.contains("google.com") || lower.contains("cloudflare.com")) return false
        return lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains("master.m3u8") || lower.contains("playlist.m3u8")
    }

    private fun parsePostCards(html: String): List<SearchResponse> {
        val results = ArrayList<SearchResponse>()
        val seenUrls = HashSet<String>()

        val cardRegex = Regex(
            "<a[^>]+href=[\"'](/posts/[^\"']+)[\"'][^>]*>(.*?)</a>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )

        for (match in cardRegex.findAll(html)) {
            val href = match.groupValues[1]
            val inner = match.groupValues[2]
            val fullUrl = toAbsoluteUrl(href) ?: continue
            if (!seenUrls.add(fullUrl)) continue

            val poster = Regex("<img[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(inner)?.groupValues?.getOrNull(1)
                ?.let { toAbsoluteUrl(it) }

            val snippetEnd = (match.range.last + 1200).coerceAtMost(html.length)
            val titleMatch = Regex("<h[1-4][^>]*>(.*?)</h[1-4]>", RegexOption.DOT_MATCHES_ALL)
                .find(html.substring(match.range.first, snippetEnd))
            val rawTitle = titleMatch?.groupValues?.getOrNull(1)
                ?: Regex("alt=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(inner)?.groupValues?.getOrNull(1)
            val title = cleanText(rawTitle) ?: continue

            val isMovie = href.contains("movie", ignoreCase = true) || inner.contains(">Movie<", ignoreCase = true)
            if (isMovie) {
                results.add(
                    newMovieSearchResponse(title, fullUrl, TvType.Movie) {
                        posterUrl = poster
                    }
                )
            } else {
                results.add(
                    newAnimeSearchResponse(title, fullUrl, TvType.Anime) {
                        posterUrl = poster
                    }
                )
            }
        }
        return results
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data.trim('/')
        val url = if (path.isEmpty()) {
            if (page <= 1) "$mainUrl/" else "$mainUrl/?page=$page"
        } else {
            if (page <= 1) "$mainUrl/$path" else "$mainUrl/$path?page=$page"
        }

        val html = app.get(url, headers = defaultHeaders).text
        val items = parsePostCards(html)
        val hasNext = html.contains("page=${page + 1}", ignoreCase = true) || items.size >= 10
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val url = "$mainUrl/search?q=$encoded"
        val html = app.get(url, headers = defaultHeaders).text
        return parsePostCards(html)
    }

    override suspend fun load(url: String): LoadResponse? {
        val fullUrl = toAbsoluteUrl(url) ?: return null
        val html = app.get(fullUrl, headers = defaultHeaders).text

        val title = cleanText(
            Regex("<h1[^>]*>(.*?)</h1>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.getOrNull(1)
                ?: Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.getOrNull(1)
        ) ?: return null

        val poster = Regex("<meta[^>]+property=[\"']og:image[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)
            ?.let { toAbsoluteUrl(it) }

        val plot = cleanText(
            Regex("<meta[^>]+name=[\"']description[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
        )

        val year = Regex("Year:\\s*</strong>\\s*(\\d{4})", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val rating = Regex("Rating:\\s*</strong>\\s*([0-9.]+)", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

        val episodes = ArrayList<Episode>()
        val seenEpUrls = HashSet<String>()
        val epRegex = Regex("https?://anidisk\\.org/watch/[^\"'\\s<>]+", RegexOption.IGNORE_CASE)

        for (m in epRegex.findAll(html)) {
            val epUrl = m.value.replace("&amp;", "&")
            if (!seenEpUrls.add(epUrl)) continue

            val segs = epUrl.substringAfter("/watch/").split("/")
            val seasonNum = segs.getOrNull(1)?.toIntOrNull() ?: 1
            val epNum = segs.getOrNull(2)?.toIntOrNull() ?: (episodes.size + 1)

            episodes.add(
                newEpisode(epUrl) {
                    name = "Episode $epNum"
                    season = seasonNum
                    episode = epNum
                    posterUrl = poster
                }
            )
        }

        if (episodes.isEmpty()) {
            return newMovieLoadResponse(title, fullUrl, TvType.Movie, fullUrl) {
                posterUrl = poster
                backgroundPosterUrl = poster
                this.plot = plot
                this.year = year
                if (rating != null) score = Score.from10(rating)
            }
        }

        return newAnimeLoadResponse(title, fullUrl, TvType.Anime) {
            posterUrl = poster
            backgroundPosterUrl = poster
            this.plot = plot
            this.year = year
            if (rating != null) score = Score.from10(rating)
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun extractServersJson(watchHtml: String): JSONArray? {
        val unescaped = watchHtml
            .replace("\\\"", "\"")
            .replace("\\/", "/")
        val match = Regex("\"servers\"\\s*:\\s*(\\[.*?\\])", RegexOption.DOT_MATCHES_ALL)
            .find(unescaped) ?: return null
        return try {
            JSONArray(match.groupValues[1])
        } catch (_: Exception) {
            null
        }
    }

    private fun extractEmbedUrlFromJson(body: String): String? {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            return null
        }

        val keys = listOf("embed_url", "embedUrl", "stream_url", "streamUrl", "iframe_url", "url", "link")
        for (k in keys) {
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                return toAbsoluteUrl(v, aniDiskBase)
            }
        }

        val dataObj = obj.optJSONObject("data")
        if (dataObj != null) {
            for (k in keys) {
                val v = dataObj.optString(k, "").trim()
                if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
