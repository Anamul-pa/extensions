package com.myanimeroll

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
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
        val t = raw?.trim() ?: return null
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
        val gatewayHtml = try {
            app.get(data, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!, "Referer" to "$mainUrl/")).text
        } catch (_: Exception) {
            return false
        }

        val epParam = Regex("[?&]ep=(\\d+)").find(data)?.groupValues?.getOrNull(1)
        val scopeHtml = if (epParam != null) {
            Regex(
                "id=\"mar-ep-section-$epParam\"[^>]*>(.*?)</div>\\s*</div>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).find(gatewayHtml)?.groupValues?.getOrNull(1) ?: gatewayHtml
        } else {
            gatewayHtml
        }

        val mirrorUrls = ArrayList<String>()

        val origHubs = Regex("data-mar-original=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .findAll(scopeHtml).map { it.groupValues[1] }.toList()
        mirrorUrls.addAll(origHubs)

        val otherMirrors = Regex(
            "href=[\"'](https?://(?:gdflix\\.dev|fpgo\\.xyz|mega\\.nz|love\\.myanimeroll\\.in/hub/drive)/[^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        ).findAll(scopeHtml).map { it.groupValues[1] }.toList()
        mirrorUrls.addAll(otherMirrors)

        var found = false
        for (u in mirrorUrls.distinct()) {
            try {
                if (u.contains("hubcloud", ignoreCase = true) || u.contains("/hub/drive/")) {
                    val hubTarget = if (u.contains("love.myanimeroll.in/hub/drive/")) {
                        "https://hubcloud.mov/drive/" + u.substringAfter("/hub/drive/")
                    } else {
                        u
                    }
                    val hubHtml = app.get(hubTarget, headers = mapOf("User-Agent" to defaultHeaders["User-Agent"]!!)).text
                    val directLinks = Regex("href=[\"'](https?://[^\"']+(?:\\.mp4|\\.mkv|\\.m3u8)[^\"']*)[\"']", RegexOption.IGNORE_CASE)
                        .findAll(hubHtml).map { it.groupValues[1] }.distinct().toList()
                    for (dl in directLinks) {
                        callback.invoke(
                            newExtractorLink(
                                source = name,
                                name = "$name - HubCloud",
                                url = dl,
                                type = if (dl.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            ) {
                                this.quality = Qualities.Unknown.value
                                this.referer = hubTarget
                            }
                        )
                        found = true
                    }
                    if (loadExtractor(hubTarget, "$mainUrl/", subtitleCallback, callback)) found = true
                } else {
                    if (loadExtractor(u, data, subtitleCallback, callback)) found = true
                }
            } catch (_: Exception) {
            }
        }
        return found
    }
}
