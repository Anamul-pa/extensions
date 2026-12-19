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
        "popular" to "Popular",
        "ongoing" to "Ongoing Series",
        "completed" to "Completed Series",
        "category/fan-dubbed" to "Fan Dubbed",
        "language/hindi" to "Hindi Anime & Cartoons",
        "" to "Trending Now"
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

        val liBlocks = Regex(
            "<li[^>]*>(.*?)</li>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        ).findAll(html).map { it.groupValues[1] }.toList()

        val blocks = if (liBlocks.isNotEmpty()) liBlocks else listOf(html)

        for (block in blocks) {
            val postLinks = Regex(
                "href=[\"'](/posts/[^\"'?#]+)[\"']",
                RegexOption.IGNORE_CASE
            ).findAll(block).map { it.groupValues[1] }.distinct().toList()

            if (postLinks.isEmpty()) continue
            val href = postLinks.first()
            val fullUrl = toAbsoluteUrl(href) ?: continue
            if (!seenUrls.add(fullUrl)) continue

            val poster = Regex(
                "<img[^>]+src=[\"'](https?://media\\.deadbase\\.host[^\"']+|/[^\"']+)[\"']",
                RegexOption.IGNORE_CASE
            ).find(block)?.groupValues?.getOrNull(1)?.let { toAbsoluteUrl(it) }

            val hTitle = Regex("<h[1-4][^>]*>(.*?)</h[1-4]>", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.getOrNull(1)
            val altTitle = Regex("alt=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.getOrNull(1)
            val slugTitle = href.substringAfter("/posts/").replace("-", " ")
            val title = cleanText(hTitle) ?: cleanText(altTitle) ?: cleanText(slugTitle) ?: continue

            val rating = Regex("</svg>\\s*([0-9]+(?:\\.[0-9]+)?)\\s*</div>", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

            val isMovie = href.contains("movie", ignoreCase = true) ||
                Regex(">\\s*Movie\\s*<", RegexOption.IGNORE_CASE).containsMatchIn(block)

            if (isMovie) {
                results.add(
                    newMovieSearchResponse(title, fullUrl, TvType.Movie) {
                        posterUrl = poster
                        if (rating != null) score = Score.from10(rating)
                    }
                )
            } else {
                results.add(
                    newAnimeSearchResponse(title, fullUrl, TvType.Anime) {
                        posterUrl = poster
                        if (rating != null) score = Score.from10(rating)
                    }
                )
            }
        }

        if (results.isEmpty()) {
            val linkRegex = Regex("href=[\"'](/posts/[^\"'?#]+)[\"']", RegexOption.IGNORE_CASE)
            for (m in linkRegex.findAll(html)) {
                val href = m.groupValues[1]
                val fullUrl = toAbsoluteUrl(href) ?: continue
                if (!seenUrls.add(fullUrl)) continue
                val title = cleanText(href.substringAfter("/posts/").replace("-", " ")) ?: continue
                val isMovie = href.contains("movie", ignoreCase = true)
                results.add(
                    if (isMovie) newMovieSearchResponse(title, fullUrl, TvType.Movie)
                    else newAnimeSearchResponse(title, fullUrl, TvType.Anime)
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
        val hasNext = html.contains("page=${page + 1}", ignoreCase = true) || items.size >= 8
        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")

        val merged = LinkedHashMap<String, SearchResponse>()
        for (p in 1..3) {
            val url = if (p == 1) "$mainUrl/search?q=$encoded" else "$mainUrl/search?q=$encoded&page=$p"
            val html = try {
                app.get(url, headers = defaultHeaders).text
            } catch (_: Exception) {
                break
            }
            val pageItems = parsePostCards(html)
            if (pageItems.isEmpty()) break
            for (item in pageItems) {
                merged.putIfAbsent(item.url, item)
            }
            if (!html.contains("page=${p + 1}", ignoreCase = true)) break
        }
        return merged.values.toList()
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

    private fun extractServersFromWatchHtml(watchHtml: String): List<Pair<String, Int>> {
        val list = ArrayList<Pair<String, Int>>()
        val seenIds = HashSet<Int>()

        val unescaped = watchHtml.replace("\\\"", "\"").replace("\\/", "/")
        val jsonMatch = Regex("\"servers\"\\s*:\\s*(\\[.*?\\])", RegexOption.DOT_MATCHES_ALL).find(unescaped)
        if (jsonMatch != null) {
            try {
                val arr = JSONArray(jsonMatch.groupValues[1])
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val srvName = obj.optString("name", "Server ${i + 1}").trim()
                    val id = obj.optInt("link_server_id", -1)
                    if (id > 0 && seenIds.add(id)) {
                        list.add(srvName to id)
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (list.isEmpty()) {
            val idMatches = Regex("\"link_server_id\"\\s*:\\s*(\\d+)", RegexOption.IGNORE_CASE).findAll(unescaped)
            for (m in idMatches) {
                val id = m.groupValues[1].toIntOrNull() ?: continue
                if (seenIds.add(id)) {
                    val label = when (id) {
                        2041014 -> "EarnVids"
                        2041011 -> "Hydrax"
                        2041017 -> "StreamHG"
                        else -> "Server $id"
                    }
                    list.add(label to id)
                }
            }
        }

        if (list.isEmpty()) {
            list.add("EarnVids" to 2041014)
            list.add("Hydrax" to 2041011)
            list.add("StreamHG" to 2041017)
        }

        return list.sortedBy { (srvName, _) ->
            when {
                srvName.contains("earnvid", ignoreCase = true) || srvName.contains("abyss", ignoreCase = true) -> 0
                srvName.contains("hydrax", ignoreCase = true) -> 1
                srvName.contains("streamhg", ignoreCase = true) -> 2
                else -> 3
            }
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
                    return toAbsoluteUrl(v, aniDiskBase)
                }
            }
        }
        return null
    }

    private suspend fun resolveServerEmbedUrl(serverId: Int): String? {
        val candidates = listOf(
            "$deadbaseApiBase/api/v1/public/watch/$serverId/resolve",
            "$aniDiskBase/api/v1/public/watch/$serverId/resolve",
            "$aniDiskBase/api/resolve?link_server_id=$serverId"
        )

        for (endpoint in candidates) {
            try {
                val body = app.get(
                    endpoint,
                    headers = mapOf(
                        "Referer" to "$aniDiskBase/",
                        "Origin" to aniDiskBase,
                        "Accept" to "application/json, text/plain, */*",
                        "User-Agent" to defaultHeaders["User-Agent"]!!
                    )
                ).text
                extractEmbedUrlFromJson(body)?.let { return it }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private suspend fun emitStreamsFromText(
        text: String,
        embedUrl: String,
        srvName: String,
        seen: HashSet<String>,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var emitted = false
        val normalized = text.replace("\\/", "/").replace("\\u0026", "&")

        val streamMatches = Regex(
            "https?://[^\"'\\s<>\\\\]+\\.(?:m3u8|mp4)[^\"'\\s<>\\\\]*",
            RegexOption.IGNORE_CASE
        ).findAll(normalized)

        for (m in streamMatches) {
            val streamUrl = m.value.trim()
            if (!isValidStreamUrl(streamUrl) || !seen.add(streamUrl)) continue
            val isHls = streamUrl.contains(".m3u8", ignoreCase = true)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name - $srvName",
                    url = streamUrl,
                    type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.Unknown.value
                    this.referer = embedUrl
                }
            )
            emitted = true
        }
        return emitted
    }

    private suspend fun processEarnVids(
        embedUrl: String,
        srvName: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (loadExtractor(embedUrl, "$aniDiskBase/", subtitleCallback, callback)) return true

        return try {
            val html = app.get(
                embedUrl,
                headers = mapOf(
                    "Referer" to "$aniDiskBase/",
                    "Origin" to aniDiskBase,
                    "User-Agent" to defaultHeaders["User-Agent"]!!
                )
            ).text
            val seen = HashSet<String>()
            var emitted = emitStreamsFromText(html, embedUrl, srvName, seen, callback)

            if (!emitted) {
                val iframeUrls = Regex("<iframe[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .findAll(html)
                    .mapNotNull { toAbsoluteUrl(it.groupValues[1], embedUrl) }
                    .distinct()
                    .toList()
                for (iframe in iframeUrls) {
                    if (loadExtractor(iframe, embedUrl, subtitleCallback, callback)) emitted = true
                }
            }
            emitted
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun processStreamHg(
        embedUrl: String,
        srvName: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val html = app.get(
                embedUrl,
                headers = mapOf(
                    "Referer" to "$aniDiskBase/",
                    "Origin" to aniDiskBase,
                    "User-Agent" to defaultHeaders["User-Agent"]!!
                )
            ).text

            val seen = HashSet<String>()
            var emitted = emitStreamsFromText(html, embedUrl, srvName, seen, callback)

            val packedBlocks = Regex(
                "eval\\(function\\(p,a,c,k,e,[dr]\\).*?\\)\\)",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).findAll(html)

            for (blk in packedBlocks) {
                val unpacked = try {
                    getAndUnpack(blk.value)
                } catch (_: Exception) {
                    null
                }
                if (!unpacked.isNullOrBlank()) {
                    if (emitStreamsFromText(unpacked, embedUrl, srvName, seen, callback)) emitted = true
                    val vttMatches = Regex("https?://[^\"'\\s<>]+\\.vtt[^\"'\\s<>]*", RegexOption.IGNORE_CASE)
                        .findAll(unpacked)
                    for (vtt in vttMatches) {
                        subtitleCallback.invoke(
                            SubtitleFile(
                                lang = "English",
                                url = vtt.value.replace("\\/", "/")
                            )
                        )
                    }
                }
            }

            if (!emitted) {
                val extraMatches = Regex(
                    "https?://[^\"'\\s<>]+/stream/[^\"'\\s<>]+master\\.m3u8[^\"'\\s<>]*",
                    RegexOption.IGNORE_CASE
                ).findAll(html.replace("\\/", "/"))
                for (m in extraMatches) {
                    val u = m.value.trim()
                    if (seen.add(u)) {
                        callback.invoke(
                            newExtractorLink(
                                source = name,
                                name = "$name - $srvName",
                                url = u,
                                type = ExtractorLinkType.M3U8
                            ) {
                                this.quality = Qualities.Unknown.value
                                this.referer = embedUrl
                            }
                        )
                        emitted = true
                    }
                }
            }

            if (!emitted) {
                emitted = loadExtractor(embedUrl, "$aniDiskBase/", subtitleCallback, callback)
            }
            emitted
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun processHydrax(
        embedUrl: String,
        srvName: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (loadExtractor(embedUrl, "$aniDiskBase/", subtitleCallback, callback)) return true

        return try {
            val html = app.get(
                embedUrl,
                headers = mapOf(
                    "Referer" to "$aniDiskBase/",
                    "Origin" to aniDiskBase,
                    "User-Agent" to defaultHeaders["User-Agent"]!!
                )
            ).text
            val seen = HashSet<String>()
            var emitted = emitStreamsFromText(html, embedUrl, srvName, seen, callback)

            val packedBlocks = Regex(
                "eval\\(function\\(p,a,c,k,e,[dr]\\).*?\\)\\)",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).findAll(html)

            for (blk in packedBlocks) {
                val unpacked = try {
                    getAndUnpack(blk.value)
                } catch (_: Exception) {
                    null
                }
                if (!unpacked.isNullOrBlank() && emitStreamsFromText(unpacked, embedUrl, srvName, seen, callback)) {
                    emitted = true
                }
            }

            if (!emitted) {
                val iframeUrls = Regex("<iframe[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .findAll(html)
                    .mapNotNull { toAbsoluteUrl(it.groupValues[1], embedUrl) }
                    .distinct()
                    .toList()
                for (iframe in iframeUrls) {
                    if (loadExtractor(iframe, embedUrl, subtitleCallback, callback)) emitted = true
                }
            }
            emitted
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun processServer(
        srvName: String,
        serverId: Int,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (serverId <= 0) return false
        val embedUrl = resolveServerEmbedUrl(serverId) ?: return false

        val isStreamHg = embedUrl.contains("hgcloud.to", ignoreCase = true) ||
            srvName.contains("streamhg", ignoreCase = true)
        val isHydrax = srvName.contains("hydrax", ignoreCase = true) || serverId == 2041011

        return when {
            isStreamHg -> processStreamHg(embedUrl, srvName, subtitleCallback, callback)
            isHydrax -> processHydrax(embedUrl, srvName, subtitleCallback, callback)
            else -> processEarnVids(embedUrl, srvName, subtitleCallback, callback)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val targetUrl = toAbsoluteUrl(data) ?: return false
        var foundAny = false

        if (targetUrl.contains("anidisk.org/watch/")) {
            val watchHtml = try {
                app.get(
                    targetUrl,
                    headers = mapOf(
                        "Referer" to "$mainUrl/",
                        "User-Agent" to defaultHeaders["User-Agent"]!!
                    )
                ).text
            } catch (_: Exception) {
                ""
            }

            val servers = extractServersFromWatchHtml(watchHtml)
            for ((srvName, serverId) in servers) {
                try {
                    if (processServer(srvName, serverId, subtitleCallback, callback)) {
                        foundAny = true
                    }
                } catch (_: Exception) {
                }
            }
        }

        if (!foundAny) {
            foundAny = loadExtractor(targetUrl, "$mainUrl/", subtitleCallback, callback)
        }
        return foundAny
    }
}
