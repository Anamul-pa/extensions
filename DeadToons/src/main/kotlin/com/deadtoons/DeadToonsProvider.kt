package com.deadtoons

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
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
            val uri = URI(url)
            if (uri.scheme != null && uri.host != null) "${uri.scheme}://${uri.host}" else aniDiskBase
        } catch (_: Exception) {
            aniDiskBase
        }
    }

    private fun isValidStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("/embed/") || lower.contains("/e/")) return false
        if (lower.contains("google.com") || lower.contains("cloudflare.com")) return false
        return lower.contains(".m3u8") ||
            lower.contains(".mp4") ||
            lower.contains("master.m3u8") ||
            lower.contains("playlist.m3u8")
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
                    newMovieSearchResponse(title
