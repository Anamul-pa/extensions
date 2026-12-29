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

    private val gatewayBase = "https://love.myanimeroll.in"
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

        // Pair of (hubcloudUrl, qualityLabel)
        val hubTargets = LinkedHashMap<String, String>()
        val otherCandidates = LinkedHashSet<String>()

        // Split by quality cards to preserve 1080p / 720p / 480p labels
        val qualityBlocks = scopeHtml.split("mar-quality-card")
        for (block in qualityBlocks) {
            val qLabel = when {
                block.contains("1080p", ignoreCase = true) -> "1080p"
                block.contains("720p", ignoreCase = true) -> "720p"
                block.contains("480p", ignoreCase = true) -> "480p"
                else -> "HD"
            }

            Regex(
                "href=[\"'](https?://love\\.myanimeroll\\.in/hub/(?:drive|video)/[^\"']+)[\"']",
                RegexOption.IGNORE_CASE
            ).findAll(block).forEach { m ->
                val raw = m.groupValues[1].trim()
                val mode = if (raw.contains("/hub/video/")) "video" else "drive"
                val slug = raw.substringAfterLast("/").substringBefore("?")
                if (slug.isNotBlank()) {
                    hubTargets.putIfAbsent("https://hubcloud.ist/$mode/$slug", qLabel)
                }
            }

            Regex("data-mar-original=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .findAll(block).forEach { m ->
                    val orig = m.groupValues[1].trim()
                    if (orig.contains("hubcloud", ignoreCase = true)) {
                        val mode = if (orig.contains("/video/")) "video" else "drive"
                        val slug = orig.substringAfterLast("/").substringBefore("?")
                        if (slug.isNotBlank()) {
                            hubTargets.putIfAbsent("https://hubcloud.ist/$mode/$slug", qLabel)
                        }
                    }
                }
        }

        Regex(
            "href=[\"'](https?://(?:gdflix\\.[^\"'/]+/file|dood[^\"'/]*/[ed]/[^\"']+)[^\"']*)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(scopeHtml).forEach { otherCandidates.add(it.groupValues[1].trim()) }

        var found = false
        val emitted = HashSet<String>()

        suspend fun emitStream(url: String, label: String, qualityStr: String, referer: String) {
            val clean = url.replace("\\/", "/").replace("&amp;", "&").trim()
            if (!clean.startsWith("http") || !emitted.add(clean)) return
            val isM3u8 = clean.contains(".m3u8", ignoreCase = true)
            val qual = when {
                qualityStr.contains("1080") -> Qualities.P1080.value
                qualityStr.contains("720") -> Qualities.P720.value
                qualityStr.contains("480") -> Qualities.P480.value
                else -> Qualities.Unknown.value
            }
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name - $label [$qualityStr]",
                    url = clean,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = qual
                    this.referer = referer
                }
            )
            found = true
        }

        // 1) Resolve HubCloud download links via MyAnimeRoll's own /hub/hubcloud.php API
        for ((hubUrl, qLabel) in hubTargets) {
            try {
                val encoded = URLEncoder.encode(hubUrl, "UTF-8")
                val apiUrl = "$gatewayBase/hub/hubcloud.php?url=$encoded&_t=${System.currentTimeMillis()}"
                val apiJson = app.get(
                    apiUrl,
                    headers = mapOf(
                        "User-Agent" to defaultHeaders["User-Agent"]!!,
                        "Referer" to "$gatewayBase/",
                        "Accept" to "application/json, text/plain, */*"
                    )
                ).text

                if (apiJson.trim().startsWith("{")) {
                    val obj = JSONObject(apiJson)
                    val servers = obj.optJSONArray("servers")
                    if (servers != null) {
                        for (i in 0 until servers.length()) {
                            val sObj = servers.optJSONObject(i) ?: continue
                            val srvName = sObj.optString("server", "Server").trim()
                            val srvLink = sObj.optString("link", "").replace("\\/", "/").trim()
                            val lower = srvLink.lowercase()

                            if (srvLink.isBlank() || lower.contains("t.me/") || lower.contains("telegram")) continue

                            if (lower.contains("gofile")) {
                                if (loadExtractor(srvLink, "$gatewayBase/", subtitleCallback, callback)) {
                                    found = true
                                }
                            } else {
                                // Direct download mirrors (10Gbps, FSL, Buzz, PixelServer) stream directly as VIDEO
                                emitStream(srvLink, srvName, qLabel, "$gatewayBase/")
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // 2) Fallback: GDFlix & DoodStream if HubCloud didn't return anything
        if (!found) {
            for (rawUrl in otherCandidates) {
                try {
                    if (rawUrl.contains("dood", ignoreCase = true)) {
                        if (loadExtractor(rawUrl, data, subtitleCallback, callback)) found = true
                    } else if (rawUrl.contains("gdflix", ignoreCase = true)) {
                        val res = app.get(rawUrl, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!, "Referer" to data))
                        val finalUrl = res.url.ifBlank { rawUrl }
                        val origin = extractOrigin(finalUrl, "https://new12.gdflix.io")
                        val gdHtml = res.text

                        Regex("href=[\"'](/cloud/[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                            .findAll(gdHtml)
                            .mapNotNull { toAbsoluteUrl(it.groupValues[1], origin) }
                            .distinct()
                            .forEach { cloudUrl ->
                                if (loadExtractor(cloudUrl, finalUrl, subtitleCallback, callback)) found = true
                            }
                    }
                } catch (_: Exception) {
                }
            }
        }

        return found
    }
}
