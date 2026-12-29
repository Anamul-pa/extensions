package com.myanimeroll

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class MyAnimeRollProvider : MainAPI() {
    override var mainUrl = "https://myanimeroll.in"
    override var name = "MyAnimeRoll"
    override val hasMainPage = true
    override var lang = "hi"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val gatewayBase = "https://love.myanimeroll.in"
    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private val defaultHeaders = mapOf(
        "User-Agent" to ua,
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
            val gatewayFallback = Regex(
                "href=[\"'](https?://love\\.myanimeroll\\.in/(?!wp-content|wp-includes)[^\"']+)[\"']",
                RegexOption.IGNORE_CASE
            ).find(html)?.groupValues?.getOrNull(1)?.replace("&amp;", "&") ?: fullUrl

            return newMovieLoadResponse(title, fullUrl, TvType.Movie, gatewayFallback) {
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

    private fun extractHubTargets(htmlChunk: String): LinkedHashMap<String, Pair<String, String>> {
        val targets = LinkedHashMap<String, Pair<String, String>>()
        val blocks = htmlChunk.split("mar-quality-card")

        for (block in blocks) {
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
                    targets.putIfAbsent("https://hubcloud.ist/$mode/$slug", qLabel to raw)
                }
            }

            Regex("data-mar-original=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .findAll(block).forEach { m ->
                    val orig = m.groupValues[1].trim()
                    if (orig.contains("hubcloud", ignoreCase = true)) {
                        val mode = if (orig.contains("/video/")) "video" else "drive"
                        val slug = orig.substringAfterLast("/").substringBefore("?")
                        if (slug.isNotBlank()) {
                            targets.putIfAbsent(
                                "https://hubcloud.ist/$mode/$slug",
                                qLabel to "$gatewayBase/hub/$mode/$slug"
                            )
                        }
                    }
                }
        }
        return targets
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val gatewayHtml = try {
            app.get(
                data,
                headers = mapOf(
                    "User-Agent" to ua,
                    "Referer" to "$mainUrl/"
                ),
                timeout = 20
            ).text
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

        var hubTargets = extractHubTargets(scopeHtml)
        if (hubTargets.isEmpty()) {
            hubTargets = extractHubTargets(gatewayHtml)
        }

        var found = false
        val emitted = java.util.Collections.synchronizedSet(HashSet<String>())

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

        // Resolve all HubCloud links in parallel
        hubTargets.entries.toList().apmap { (hubUrl, meta) ->
            val (qLabel, hubReferer) = meta
            var resolvedThis = false
            try {
                val encoded = URLEncoder.encode(hubUrl, "UTF-8")
                val apiUrl = "$gatewayBase/hub/hubcloud.php?url=$encoded&_t=${System.currentTimeMillis()}"
                val apiJson = app.get(
                    apiUrl,
                    headers = mapOf(
                        "User-Agent" to ua,
                        "Referer" to hubReferer,
                        "Accept" to "application/json, text/plain, */*"
                    ),
                    timeout = 20
                ).text.trim()

                val jsonStart = apiJson.indexOf('{')
                if (jsonStart >= 0) {
                    val obj = JSONObject(apiJson.substring(jsonStart))
                    val servers = obj.optJSONArray("servers")
                    if (servers != null) {
                        for (i in 0 until servers.length()) {
                            val sObj = servers.optJSONObject(i) ?: continue
                            val srvName = sObj.optString("server", "Server").trim()
                            val srvLink = sObj.optString("link", "").replace("\\/", "/").trim()
                            val lower = srvLink.lowercase()

                            if (srvLink.isBlank() || lower.contains("t.me/") || lower.contains("telegram")) continue
                            if (lower.contains("hubcloud.mov/drive/zd/")) continue

                            when {
                                lower.contains("pixeldrain.") && lower.contains("/u/") -> {
                                    val directPixel = srvLink.replace("/u/", "/api/file/")
                                    emitStream(directPixel, "PixelServer", qLabel, "")
                                    resolvedThis = true
                                }
                                lower.contains("r2.cloudflarestorage.com") ||
                                    lower.contains("fsl") ||
                                    srvName.contains("fsl", ignoreCase = true) ||
                                    srvName.contains("10gbps", ignoreCase = true) ||
                                    srvName.contains("buzz", ignoreCase = true) -> {
                                    emitStream(srvLink, srvName.replace("Download ", ""), qLabel, "")
                                    resolvedThis = true
                                }
                                lower.contains("gofile") -> {
                                    if (loadExtractor(srvLink, hubReferer, subtitleCallback, callback)) {
                                        found = true
                                        resolvedThis = true
                                    }
                                }
                                else -> {
                                    emitStream(srvLink, srvName.replace("Download ", ""), qLabel, hubReferer)
                                    resolvedThis = true
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }

            // Fallback: use CloudStream's built-in HubCloud extractor directly
            if (!resolvedThis) {
                try {
                    if (loadExtractor(hubUrl, data, subtitleCallback, callback)) {
                        found = true
                    }
                } catch (_: Exception) {
                }
            }
        }

        // Extra fallback: GDFlix / DoodStream if still nothing found
        if (!found) {
            val otherLinks = Regex(
                "href=[\"'](https?://(?:gdflix\\.[^\"'/]+/file|dood[^\"'/]*/[ed]/[^\"']+)[^\"']*)[\"']",
                RegexOption.IGNORE_CASE
            ).findAll(scopeHtml).map { it.groupValues[1].trim() }.distinct().toList()

            otherLinks.apmap { link ->
                try {
                    if (loadExtractor(link, data, subtitleCallback, callback)) {
                        found = true
                    }
                } catch (_: Exception) {
                }
            }
        }

        return found
    }
}
