package com.myanimeroll

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

class MyAnimeRollProvider : MainAPI() {
    override var mainUrl = "https://myanimeroll.in"
    override var name = "MyAnimeRoll"
    override val hasMainPage = true
    override var lang = "hi"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    override val mainPage = mainPageOf(
        "" to "Latest Releases",
        "category/running-anime/" to "Running Anime",
        "category/hindi-anime-download/" to "Hindi Dubbed Anime",
        "category/dual-audio/" to "Dual Audio Anime",
        "category/complete-series/" to "Complete Season Packs",
        "category/anime-movies/" to "Anime Movies",
        "category/crunchyroll/" to "Crunchyroll",
        "category/netflix/" to "Netflix",
        "category/action/" to "Action",
        "category/isekai/" to "Isekai",
        "category/fantasy/" to "Fantasy",
        "category/romance/" to "Romance"
    )

    private fun cleanText(raw: String?): String? {
        if (raw == null) return null
        val t = raw
            .replace("&amp;", "&")
            .replace("&#8217;", "'")
            .replace("&#038;", "&")
            .replace("&quot;", "\"")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (t.isEmpty()) null else t
    }

    private fun toAbsoluteUrl(raw: String?, base: String = mainUrl): String? {
        val t = raw?.replace("\\/", "/")?.replace("&amp;", "&")?.trim() ?: return null
        if (t.isEmpty()) return null
        return when {
            t.startsWith("https://") || t.startsWith("http://") -> t
            t.startsWith("//") -> "https:$t"
            t.startsWith("/") -> "$base$t"
            else -> "$base/$t"
        }
    }

    private fun extractOrigin(url: String, fallback: String = mainUrl): String {
        return try {
            val uri = URI(url)
            if (uri.scheme != null && uri.host != null) "${uri.scheme}://${uri.host}" else fallback
        } catch (_: Exception) {
            fallback
        }
    }

    private fun isDirectMediaUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("/embed/") || lower.contains("/e/") || lower.contains("/drive/")) return false
        return lower.contains(".mp4") ||
            lower.contains(".mkv") ||
            lower.contains(".m3u8") ||
            lower.contains("master.m3u8") ||
            lower.contains("playlist.m3u8")
    }

    private fun parseCards(html: String): List<SearchResponse> {
        val results = ArrayList<SearchResponse>()
        val seen = HashSet<String>()

        val cardRegex = Regex(
            "<div class=\"post-card\"[^>]*>(.*?)</div>\\s*</div>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )

        for (m in cardRegex.findAll(html)) {
            val block = m.groupValues[1]
            val href = Regex("href=[\"']([^\"']+)[\"']").find(block)?.groupValues?.getOrNull(1) ?: continue
            val fullUrl = toAbsoluteUrl(href) ?: continue
            if (!seen.add(fullUrl)) continue

            val poster = Regex("<img[^>]+src=[\"']([^\"']+)[\"']")
                .find(block)?.groupValues?.getOrNull(1)
                ?.let { toAbsoluteUrl(it) }

            val title = cleanText(
                Regex("<h[1-4][^>]*>(.*?)</h[1-4]>", RegexOption.DOT_MATCHES_ALL)
                    .find(block)?.groupValues?.getOrNull(1)
                    ?: Regex("alt=[\"']([^\"']+)[\"']").find(block)?.groupValues?.getOrNull(1)
            ) ?: continue

            val isMovie = fullUrl.contains("movie", ignoreCase = true) ||
                title.contains("movie", ignoreCase = true)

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
        val url = when {
            path.isEmpty() && page <= 1 -> "$mainUrl/"
            path.isEmpty() -> "$mainUrl/page/$page/"
            page <= 1 -> "$mainUrl/$path/"
            else -> "$mainUrl/$path/page/$page/"
        }

        val html = app.get(url, headers = defaultHeaders).text
        val items = parseCards(html)
        val hasNext = html.contains("/page/${page + 1}/") || items.size >= 10
        return newHomePageResponse(listOf(HomePageList(request.name, items)), hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val html = app.get("$mainUrl/?s=$encoded", headers = defaultHeaders).text
        return parseCards(html)
    }

    override suspend fun load(url: String): LoadResponse? {
        val fullUrl = toAbsoluteUrl(url) ?: return null
        val html = app.get(fullUrl, headers = defaultHeaders).text

        val title = cleanText(
            Regex("<h1[^>]*class=\"post-h1-title\"[^>]*>(.*?)</h1>", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.getOrNull(1)
        ) ?: return null

        val poster = Regex("<meta[^>]+property=[\"']og:image[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)
            ?.let { toAbsoluteUrl(it) }

        val plot = cleanText(
            Regex("<meta[^>]+name=[\"']description[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.getOrNull(1)
        )

        val epLinks = Regex(
            "href=[\"'](https?://love\\.myanimeroll\\.in/[^\"']*\\?ep=\\d+)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(html)
            .map { it.groupValues[1].replace("&amp;", "&") }
            .distinct()
            .toList()

        if (epLinks.isEmpty()) {
            return newMovieLoadResponse(title, fullUrl, TvType.Movie, fullUrl) {
                posterUrl = poster
                backgroundPosterUrl = poster
                this.plot = plot
            }
        }

        val episodes = epLinks.mapIndexed { idx, epUrl ->
            val epNum = Regex("[?&]ep=(\\d+)").find(epUrl)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: (idx + 1)
            newEpisode(epUrl) {
                name = "Episode $epNum"
                episode = epNum
                posterUrl = poster
            }
        }

        return newAnimeLoadResponse(title, fullUrl, TvType.Anime) {
            posterUrl = poster
            backgroundPosterUrl = poster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val uaHeaders = mapOf(
            "User-Agent" to defaultHeaders["User-Agent"]!!,
            "Referer" to "$mainUrl/"
        )

        val gatewayHtml = try {
            app.get(data, headers = uaHeaders).text
        } catch (_: Exception) {
            return false
        }

        val epParam = Regex("[?&]ep=(\\d+)").find(data)?.groupValues?.getOrNull(1)
        val scopeHtml = if (epParam != null) {
            val startMarker = "id=\"mar-ep-section-$epParam\""
            val startIdx = gatewayHtml.indexOf(startMarker)
            if (startIdx >= 0) {
                val nextIdx = gatewayHtml.indexOf("id=\"mar-ep-section-", startIdx + startMarker.length)
                if (nextIdx > startIdx) gatewayHtml.substring(startIdx, nextIdx)
                else gatewayHtml.substring(startIdx)
            } else {
                gatewayHtml
            }
        } else {
            gatewayHtml
        }

        val candidates = LinkedHashSet<String>()
        Regex("data-mar-original=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .findAll(scopeHtml).forEach { candidates.add(it.groupValues[1].trim()) }

        Regex(
            "href=[\"'](https?://(?:love\\.myanimeroll\\.in/hub/drive|hubcloud\\.[^\"'/]+/drive|gdflix\\.[^\"'/]+/file|fpgo\\.[^\"'/]+/file|dood[^\"'/]*/[ed]/[^\"']+)[^\"']*)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(scopeHtml).forEach { candidates.add(it.groupValues[1].trim()) }

        var found = false
        val emittedUrls = HashSet<String>()
        val visitedPages = HashSet<String>()

        suspend fun emitVideo(url: String, label: String, referer: String) {
            val clean = url.replace("\\/", "/").replace("&amp;", "&").trim()
            if (!isDirectMediaUrl(clean) || !emittedUrls.add(clean)) return
            val isM3u8 = clean.contains(".m3u8", ignoreCase = true)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name - $label",
                    url = clean,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.Unknown.value
                    this.referer = referer
                }
            )
            found = true
        }

        suspend fun processGdFlix(gdUrl: String, referer: String) {
            if (!visitedPages.add(gdUrl)) return
            val res = app.get(gdUrl, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!, "Referer" to referer))
            val finalUrl = res.url.ifBlank { gdUrl }
            val origin = extractOrigin(finalUrl, "https://new12.gdflix.io")
            val gdHtml = res.text

            // 1) /cloud/... quick download link
            Regex("href=[\"'](/cloud/[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .findAll(gdHtml)
                .mapNotNull { toAbsoluteUrl(it.groupValues[1], origin) }
                .distinct()
                .forEach { cloudUrl ->
                    try {
                        val cRes = app.get(cloudUrl, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!, "Referer" to finalUrl))
                        Regex("https?://[^\"'\\s<>]+\\.(?:mp4|mkv|m3u8)[^\"'\\s<>]*", RegexOption.IGNORE_CASE)
                            .findAll(cRes.text)
                            .forEach { emitVideo(it.value, "GDFlix Cloud", cRes.url.ifBlank { cloudUrl }) }
                        if (loadExtractor(cRes.url.ifBlank { cloudUrl }, finalUrl, subtitleCallback, callback)) found = true
                    } catch (_: Exception) {
                    }
                }

            // 2) GoFile / Multiup mirrors
            Regex("href=[\"'](https?://validate\\.multiup2\\.workers\\.dev/[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .findAll(gdHtml)
                .map { it.groupValues[1].replace("&amp;", "&") }
                .distinct()
                .forEach { mUrl ->
                    try {
                        if (loadExtractor(mUrl, finalUrl, subtitleCallback, callback)) found = true
                    } catch (_: Exception) {
                    }
                }

            // 3) Dynamic POST fallback using key from page
            val key = Regex("formData\\.append\\(\"key\",\\s*\"([^\"]+)\"\\)").find(gdHtml)?.groupValues?.getOrNull(1)
            if (!key.isNullOrBlank()) {
                val path = try { URI(finalUrl).rawPath } catch (_: Exception) { "" }
                if (path.isNotBlank()) {
                    for (action in listOf("original", "direct")) {
                        try {
                            val postBody = app.post(
                                "$origin$path",
                                headers = mapOf(
                                    "User-Agent" to defaultHeaders["User-Agent"]!!,
                                    "Referer" to finalUrl,
                                    "x-token" to URI(finalUrl).host
                                ),
                                data = mapOf(
                                    "action" to action,
                                    "key" to key,
                                    "action_token" to ""
                                )
                            ).text
                            if (postBody.trim().startsWith("{")) {
                                val obj = JSONObject(postBody)
                                val resolved = obj.optString("visit_url", "").ifBlank { obj.optString("url", "") }
                                if (resolved.isNotBlank()) {
                                    emitVideo(resolved, "GDFlix", finalUrl)
                                    if (loadExtractor(resolved, finalUrl, subtitleCallback, callback)) found = true
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }

        suspend fun processDood(doodUrl: String, referer: String) {
            if (!visitedPages.add(doodUrl)) return
            val res = app.get(doodUrl, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!, "Referer" to referer))
            val finalUrl = res.url.ifBlank { doodUrl }
            val origin = extractOrigin(finalUrl, "https://doodstream.com")
            val html = res.text

            if (loadExtractor(finalUrl, referer, subtitleCallback, callback)) found = true

            Regex("<iframe[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .findAll(html)
                .mapNotNull { toAbsoluteUrl(it.groupValues[1], origin) }
                .distinct()
                .forEach { iframeUrl ->
                    try {
                        if (loadExtractor(iframeUrl, finalUrl, subtitleCallback, callback)) found = true
                    } catch (_: Exception) {
                    }
                }
        }

        for (rawUrl in candidates) {
            try {
                if (rawUrl.contains("mega.nz", ignoreCase = true)) continue

                val target = if (rawUrl.contains("love.myanimeroll.in/hub/drive/")) {
                    "https://hubcloud.mov/drive/" + rawUrl.substringAfter("/hub/drive/")
                } else {
                    rawUrl
                }

                when {
                    target.contains("gdflix", ignoreCase = true) -> processGdFlix(target, data)
                    target.contains("dood", ignoreCase = true) -> processDood(target, data)
                    target.contains("hubcloud", ignoreCase = true) -> {
                        if (!visitedPages.add(target)) continue
                        val res = app.get(target, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!, "Referer" to data))
                        val hubHtml = res.text
                        val finalHubUrl = res.url.ifBlank { target }

                        Regex("https?://[^\"'\\s<>]+\\.(?:mp4|mkv|m3u8)[^\"'\\s<>]*", RegexOption.IGNORE_CASE)
                            .findAll(hubHtml)
                            .forEach { emitVideo(it.value, "HubCloud", finalHubUrl) }

                        val subLinks = Regex(
                            "href=[\"'](https?://[^\"']*(?:gdflix|dood|pixel|gofile)[^\"']*)[\"']",
                            RegexOption.IGNORE_CASE
                        ).findAll(hubHtml)
                            .map { it.groupValues[1].replace("&amp;", "&") }
                            .distinct()
                            .toList()

                        for (sub in subLinks) {
                            when {
                                sub.contains("gdflix", true) -> processGdFlix(sub, finalHubUrl)
                                sub.contains("dood", true) -> processDood(sub, finalHubUrl)
                                else -> if (loadExtractor(sub, finalHubUrl, subtitleCallback, callback)) found = true
                            }
                        }

                        if (loadExtractor(finalHubUrl, data, subtitleCallback, callback)) found = true
                    }
                    else -> {
                        if (loadExtractor(target, data, subtitleCallback, callback)) found = true
                    }
                }
            } catch (_: Exception) {
            }
        }

        return found
    }
}
