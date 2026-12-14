package com.movielinkbd

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MovieLinkBdProvider : MainAPI() {
    override var mainUrl = "https://movielinkbd.tv"
    override var name = "MovieLinkBD"
    override val hasMainPage = true
    override var lang = "bn"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private val yearRegex = Regex("(19|20)\\d{2}")
    private val epNumRegex = Regex("Ep(?:isode)?\\s*0*(\\d+)", RegexOption.IGNORE_CASE)
    private val mediaUrlRegex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mkv)(?:\?[^\s"'<>\\]*)?""")
    private val iframeUrlRegex = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Recently Updated",
        "$mainUrl/type/movies" to "Movies",
        "$mainUrl/type/series" to "Web Series",
        "$mainUrl/language/bangla" to "Bangla",
        "$mainUrl/language/bangla-dubbed" to "Bangla Dubbed",
        "$mainUrl/language/hindi-dubbed" to "Hindi Dubbed",
        "$mainUrl/language/dual-audio" to "Dual Audio",
        "$mainUrl/drama" to "K/J/C Drama",
        "$mainUrl/anime" to "Anime"
    )

    private fun extractImageUrl(el: Element?): String? {
        if (el == null) return null
        if (el.tagName() == "meta") {
            return fixUrlNull(el.attr("content"))
        }
        val raw = el.attr("data-src")
            .ifBlank { el.attr("data-lazy-src") }
            .ifBlank { el.attr("src") }
        if (raw.startsWith("data:image")) return null
        return fixUrlNull(raw)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val titleAnchor = selectFirst(".content a.title[href], a.title[href]")
        val imgAnchor = selectFirst(".image-container a[href], a[href]")
        val href = fixUrlNull(titleAnchor?.attr("href") ?: imgAnchor?.attr("href")) ?: return null
        if (href == mainUrl || href == "$mainUrl/") return null

        val rawTitle = titleAnchor?.text()?.trim()
            ?: selectFirst(".content .title, .title")?.text()?.trim()
            ?: imgAnchor?.attr("title")?.trim()
            ?: selectFirst("img")?.attr("alt")?.trim()
            ?: ""
        val title = rawTitle.replace(Regex("\\s+"), " ").trim()
        if (title.isBlank()) return null

        val posterUrl = extractImageUrl(selectFirst("img.b-lazy, img"))
        val typeBadge = selectFirst(".type, .badge")?.text()?.lowercase() ?: ""
        val isAnime = href.contains("/anime/") || typeBadge.contains("anime")
        val isTv = href.contains("/series/") ||
            href.contains("/drama/") ||
            typeBadge.contains("series") ||
            typeBadge.contains("drama")

        return when {
            isAnime -> newAnimeSearchResponse(title, href, TvType.Anime) {
                this.posterUrl = posterUrl
            }
            isTv -> newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = posterUrl
            }
            else -> newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = request.data.trimEnd('/')
        val url = if (page <= 1) {
            if (request.data == "$mainUrl/") "$mainUrl/" else base
        } else {
            if (request.data == "$mainUrl/") "$mainUrl/page/$page" else "$base/page/$page"
        }

        val doc = app.get(url).document
        val elements = doc.select(".movie-cards-container > .movie-card, .movie-cards-container .movie-card, .mlbd-rail .movie-card")
        val items = mutableListOf<SearchResponse>()
        val seenUrls = HashSet<String>()

        for (el in elements) {
            val sr = el.toSearchResult() ?: continue
            if (seenUrls.add(sr.url)) {
                items.add(sr)
            }
        }

        val hasNext = doc.selectFirst("a[aria-label='Next page'], .mlbd-pagination a[href*='/page/']") != null || items.size >= 12
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/search?q=$encoded"
        val doc = app.get(url).document
        val elements = doc.select(".movie-cards-container > .movie-card, .movie-cards-container .movie-card, .mlbd-rail .movie-card, .movie-card")
        val results = mutableListOf<SearchResponse>()
        val seenUrls = HashSet<String>()

        for (el in elements) {
            val sr = el.toSearchResult() ?: continue
            if (seenUrls.add(sr.url)) {
                results.add(sr)
            }
        }
        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document

        val h1Text = doc.selectFirst(".movie-info-view h1, .movie-info-view h2, h1, h2")?.text()?.trim()
        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
        val title = (if (!h1Text.isNullOrBlank()) h1Text else ogTitle)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
        if (title.isNullOrBlank()) return null

        val poster = extractImageUrl(
            doc.selectFirst(".movie-card-view .image-container-view img, .image-container-view img, .poster img, meta[property=og:image]")
        )
        val backdrop = extractImageUrl(
            doc.selectFirst(".screenshot-img, .backdrop img, meta[property=og:image]")
        ) ?: poster

        val plot = doc.selectFirst(".story-text, .storyline-box p, .movie-extra-info, meta[name=description]")?.let { el ->
            if (el.tagName() == "meta") el.attr("content") else el.text()
        }?.replace(Regex("\\s+"), " ")?.trim()?.ifBlank { null }

        val year = yearRegex.find(title)?.value?.toIntOrNull()

        val tags = mutableListOf<String>()
        for (tagEl in doc.select(".movie-extra-info a, .badge, .language")) {
            val t = tagEl.text().replace(Regex("\\s+"), " ").trim()
            if (t.isNotBlank() && t.length <= 32 && !tags.contains(t)) {
                tags.add(t)
            }
        }

        val episodeAnchors = doc.select("a[href*='/episode/'], a[href*='/ep/'], a[href*='/watch/'], .episode-list a[href], .episodes a[href]")
        val isAnime = url.contains("/anime/")
        val isTv = url.contains("/series/") || url.contains("/drama/") || episodeAnchors.isNotEmpty()

        if (!isTv && !isAnime) {
            return newMovieLoadResponse(title, url, TvType.Movie, url) {
                posterUrl = poster
                backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
            }
        }

        val episodes = mutableListOf<Episode>()
        val seenEpUrls = HashSet<String>()
        var epCounter = 1
        for (epEl in episodeAnchors) {
            val epUrl = fixUrlNull(epEl.attr("href")) ?: continue
            if (epUrl == url || !seenEpUrls.add(epUrl)) continue
            val rawEpTitle = epEl.text().replace(Regex("\\s+"), " ").trim()
            val epNum = epNumRegex.find(rawEpTitle)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: epCounter
            val epName = rawEpTitle.ifBlank { "Episode $epNum" }

            episodes.add(
                newEpisode(epUrl) {
                    name = epName
                    season = 1
                    episode = epNum
                    posterUrl = poster
                }
            )
            epCounter++
        }

        if (episodes.isEmpty()) {
            episodes.add(
                newEpisode(url) {
                    name = title
                    season = 1
                    episode = 1
                    posterUrl = poster
                }
            )
        }

        return if (isAnime) {
            newAnimeLoadResponse(title, url, TvType.Anime) {
                posterUrl = poster
                backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                addEpisodes(DubStatus.None, episodes)
            }
        } else {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                posterUrl = poster
                backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
            }
        }
    }

    private fun decodeMlbdLink(b64: String?, seedHex: String?, roundsStr: String?): String? {
        if (b64.isNullOrBlank()) return null
        return try {
            var x = (seedHex?.trim()?.toLongOrNull(16) ?: 0L) and 0xFFFFFFFFL
            val rounds = roundsStr?.trim()?.toIntOrNull() ?: 0
            for (i in 0 until rounds) {
                x = (x * 1103515245L + 12345L) and 0xFFFFFFFFL
            }
            val raw = Base64.decode(b64.trim(), Base64.DEFAULT)
            val sb = StringBuilder(raw.size)
            for (byte in raw) {
                x = (x * 1103515245L + 12345L) and 0xFFFFFFFFL
                val keyByte = ((x ushr 16) and 255L).toInt()
                val decodedChar = ((byte.toInt() and 0xFF) xor keyByte).toChar()
                sb.append(decodedChar)
            }
            sb.toString().trim().takeIf { it.startsWith("http") || it.startsWith("/") }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data).document
        var found = false
        val visitedUrls = HashSet<String>()

        // 1. Watch player iframe (#mlbdHdFrame or other iframes)
        val iframes = doc.select("#mlbdHdFrame[src], iframe[src], iframe[data-src]")
        for (iframe in iframes) {
            val rawSrc = iframe.attr("src").ifBlank { iframe.attr("data-src") }
            val resolvedSrc = fixUrlNull(rawSrc) ?: continue
            if (resolvedSrc.contains("youtube-nocookie.com/embed/") ||
                resolvedSrc.contains("googletagmanager") ||
                resolvedSrc.contains("facebook.com")
            ) {
                continue
            }
            if (visitedUrls.add(resolvedSrc)) {
                if (handleEmbedOrDirect(resolvedSrc, data, subtitleCallback, callback)) {
                    found = true
                }
            }
        }

        // 2. Decoded a[data-dl] download/stream links
        val dlElements = doc.select("a[data-dl]")
        for (dlEl in dlElements) {
            val label = dlEl.text().replace(Regex("\\s+"), " ").trim().ifBlank { "$name Link" }
            val decoded = decodeMlbdLink(
                b64 = dlEl.attr("data-dl"),
                seedHex = dlEl.attr("data-ds"),
                roundsStr = dlEl.attr("data-dr")
            )
            val resolvedUrl = fixUrlNull(decoded) ?: continue
            if (visitedUrls.add(resolvedUrl)) {
                if (handleEmbedOrDirect(resolvedUrl, data, subtitleCallback, callback, label)) {
                    found = true
                }
            }
        }

        // 3. Direct stream links inside page HTML
        val directUrls = mediaUrlRegex.findAll(doc.html()).map { it.value }.distinct().toList()
        for (streamUrl in directUrls) {
            if (!visitedUrls.add(streamUrl)) continue
            val isM3u8 = streamUrl.contains(".m3u8", ignoreCase = true)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name Direct",
                    url = streamUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                )
            )
            found = true
        }

        return found
    }

    private suspend fun handleEmbedOrDirect(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        customName: String = name
    ): Boolean {
        val cleanUrl = url.trim()
        if (cleanUrl.contains(".m3u8", ignoreCase = true) || cleanUrl.contains(".mp4", ignoreCase = true)) {
            val isM3u8 = cleanUrl.contains(".m3u8", ignoreCase = true)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = customName,
                    url = cleanUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                )
            )
            return true
        }

        if (loadExtractor(cleanUrl, referer, subtitleCallback, callback)) {
            return true
        }

        // If /p/... or intermediate page returns HTML containing direct media or another iframe
        if (cleanUrl.startsWith(mainUrl)) {
            return try {
                val subHtml = app.get(cleanUrl, referer = referer).text
                var subFound = false

                for (match in mediaUrlRegex.findAll(subHtml)) {
                    val mediaUrl = match.value
                    val isM3u8 = mediaUrl.contains(".m3u8", ignoreCase = true)
                    callback.invoke(
                        newExtractorLink(
                            source = name,
                            name = "$customName Stream",
                            url = mediaUrl,
                            type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                        )
                    )
                    subFound = true
                }

                for (match in iframeUrlRegex.findAll(subHtml)) {
                    val innerSrc = fixUrlNull(match.groupValues.getOrNull(1)) ?: continue
                    if (innerSrc != cleanUrl && loadExtractor(innerSrc, cleanUrl, subtitleCallback, callback)) {
                        subFound = true
                    }
                }
                subFound
            } catch (_: Exception) {
                false
            }
        }

        return false
    }
}
