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
    private val epNumRegex = Regex("(\\d+)")
    private val resRegex = Regex("(2160|1440|1080|720|480)p", RegexOption.IGNORE_CASE)
    private val mediaUrlRegex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mkv)(?:\?[^\s"'<>\\]*)?""")
    private val iframeUrlRegex = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val adOrJunkUrlRegex = Regex(
        """(?i)(mlbd-1dm-guide|/vid/mlbd-|how2download|how2unzip|doubleclick|googlesyndication|googletagmanager|monetag|popunder|adsterra|juicyads|trafficjunky|exoclick|analytics|beacon|/ads?/|/promo|/pre-roll)"""
    )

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

    private fun isLikelyAdOrJunk(url: String): Boolean {
        return adOrJunkUrlRegex.containsMatchIn(url)
    }

    private fun parseQuality(text: String?): Int {
        if (text.isNullOrBlank()) return Qualities.Unknown.value
        val match = resRegex.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return when (match) {
            2160 -> Qualities.P2160.value
            1440 -> Qualities.P1440.value
            1080 -> Qualities.P1080.value
            720 -> Qualities.P720.value
            480 -> Qualities.P480.value
            else -> Qualities.Unknown.value
        }
    }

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
        val epBadge = selectFirst(".ep-badge")?.text()?.lowercase() ?: ""
        val isAnime = href.contains("/anime/") || typeBadge.contains("anime")
        val isTv = href.contains("/series/") ||
            href.contains("/drama/") ||
            typeBadge.contains("series") ||
            typeBadge.contains("drama") ||
            epBadge.contains("ep") ||
            Regex("""\bS\d{1,2}\b""", RegexOption.IGNORE_CASE).containsMatchIn(title)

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

        val hdEpButtons = doc.select("#mlbdHdGrid .mlbd-hdep, .mlbd-hdeps-grid .mlbd-hdep")
        val epCards = doc.select("#mlbdEpisodeDownloadGrid .ep-card, .ep-card")
        val hasEpisodes = hdEpButtons.isNotEmpty() || epCards.isNotEmpty()
        val isAnime = url.contains("/anime/")
        val isTv = url.contains("/series/") || url.contains("/drama/") || hasEpisodes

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
        val seenEpKeys = HashSet<String>()

        if (hdEpButtons.isNotEmpty()) {
            for (idx in hdEpButtons.indices) {
                val btn = hdEpButtons[idx]
                val epNum = btn.attr("data-num").trim().toIntOrNull()
                    ?: epNumRegex.find(btn.text())?.value?.toIntOrNull()
                    ?: (idx + 1)
                val seasonNum = btn.attr("data-season").trim().toIntOrNull()?.takeIf { it > 0 } ?: 1
                val labelText = btn.selectFirst(".mlbd-hdep-t")?.text()?.replace(Regex("\\s+"), " ")?.trim()
                    ?: btn.text().replace(Regex("\\s+"), " ").trim()
                val epName = labelText.ifBlank { "Episode $epNum" }
                val epData = "$url#ep=$epNum"

                if (seenEpKeys.add("$seasonNum:$epNum")) {
                    episodes.add(
                        newEpisode(epData) {
                            name = epName
                            season = seasonNum
                            episode = epNum
                            posterUrl = poster
                        }
                    )
                }
            }
        } else if (epCards.isNotEmpty()) {
            for (idx in epCards.indices) {
                val card = epCards[idx]
                val epNum = card.attr("data-episode-number").trim().toIntOrNull()
                    ?: epNumRegex.find(card.selectFirst(".mlbd-episode-title")?.text() ?: "")?.value?.toIntOrNull()
                    ?: (idx + 1)
                val seasonNum = card.attr("data-season-number").trim().toIntOrNull()?.takeIf { it > 0 } ?: 1
                val epName = card.selectFirst(".mlbd-episode-title")?.text()?.replace(Regex("\\s+"), " ")?.trim()
                    ?: "Episode $epNum"
                val epData = "$url#ep=$epNum"

                if (seenEpKeys.add("$seasonNum:$epNum")) {
                    episodes.add(
                        newEpisode(epData) {
                            name = epName
                            season = seasonNum
                            episode = epNum
                            posterUrl = poster
                        }
                    )
                }
            }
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
        } else {
            episodes.sortWith(compareBy({ it.season ?: 1 }, { it.episode ?: Int.MAX_VALUE }))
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
        val targetEp = Regex("#ep=(\\d+)").find(data)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val pageUrl = data.substringBefore("#")
        val doc = app.get(pageUrl).document
        var found = false
        val visitedUrls = HashSet<String>()

        if (targetEp != null) {
            val matchingCards = doc.select("#mlbdEpisodeDownloadGrid .ep-card, .ep-card").filter { card ->
                val num = card.attr("data-episode-number").trim().toIntOrNull()
                    ?: epNumRegex.find(card.selectFirst(".mlbd-episode-title")?.text() ?: "")?.value?.toIntOrNull()
                num == targetEp
            }

            for (card in matchingCards) {
                val epLabel = card.selectFirst(".mlbd-episode-title")?.text()?.replace(Regex("\\s+"), " ")?.trim()
                    ?: "Episode $targetEp"
                for (dlEl in card.select("a[data-dl]")) {
                    val qualityText = dlEl.selectFirst(".btn-text")?.text()?.replace(Regex("\\s+"), " ")?.trim()
                        ?: dlEl.text().replace(Regex("\\s+"), " ").trim()
                    val decoded = decodeMlbdLink(
                        b64 = dlEl.attr("data-dl"),
                        seedHex = dlEl.attr("data-ds"),
                        roundsStr = dlEl.attr("data-dr")
                    )
                    val resolvedUrl = fixUrlNull(decoded) ?: continue
                    if (isLikelyAdOrJunk(resolvedUrl)) continue
                    if (visitedUrls.add(resolvedUrl)) {
                        if (handleEmbedOrDirect(resolvedUrl, pageUrl, subtitleCallback, callback, "$epLabel - $qualityText")) {
                            found = true
                        }
                    }
                }
            }
        }

        val generalDlElements = if (targetEp != null) {
            doc.select(".movie-origin-details a[data-dl], .mlbd-origin-details a[data-dl]")
                .filter { it.closest(".ep-card") == null }
        } else {
            doc.select("a[data-dl]")
        }

        for (dlEl in generalDlElements) {
            val label = dlEl.selectFirst(".btn-text")?.text()?.replace(Regex("\\s+"), " ")?.trim()
                ?: dlEl.text().replace(Regex("\\s+"), " ").trim().ifBlank { "$name Link" }
            val decoded = decodeMlbdLink(
                b64 = dlEl.attr("data-dl"),
                seedHex = dlEl.attr("data-ds"),
                roundsStr = dlEl.attr("data-dr")
            )
            val resolvedUrl = fixUrlNull(decoded) ?: continue
            if (resolvedUrl == mainUrl || resolvedUrl == "$mainUrl/" || isLikelyAdOrJunk(resolvedUrl)) continue
            if (visitedUrls.add(resolvedUrl)) {
                if (handleEmbedOrDirect(resolvedUrl, pageUrl, subtitleCallback, callback, label)) {
                    found = true
                }
            }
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
        if (cleanUrl.isBlank() || isLikelyAdOrJunk(cleanUrl)) return false

        if (cleanUrl.contains(".m3u8", ignoreCase = true) ||
            cleanUrl.contains(".mp4", ignoreCase = true) ||
            cleanUrl.contains(".mkv", ignoreCase = true) ||
            cleanUrl.contains("r2.cloudflarestorage.com", ignoreCase = true)
        ) {
            val isM3u8 = cleanUrl.contains(".m3u8", ignoreCase = true)
            val qualityValue = parseQuality("$customName $cleanUrl")
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = customName,
                    url = cleanUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = qualityValue
                    this.referer = referer
                }
            )
            return true
        }

        if (loadExtractor(cleanUrl, referer, subtitleCallback, callback)) {
            return true
        }

        return try {
            val response = app.get(cleanUrl, referer = referer)
            val finalUrl = response.url
            if (!finalUrl.isNullOrBlank() &&
                finalUrl != cleanUrl &&
                !isLikelyAdOrJunk(finalUrl) &&
                (finalUrl.contains(".m3u8", ignoreCase = true) ||
                    finalUrl.contains(".mp4", ignoreCase = true) ||
                    finalUrl.contains(".mkv", ignoreCase = true) ||
                    finalUrl.contains("r2.cloudflarestorage.com", ignoreCase = true))
            ) {
                val isM3u8 = finalUrl.contains(".m3u8", ignoreCase = true)
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = customName,
                        url = finalUrl,
                        type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        this.quality = parseQuality("$customName $finalUrl")
                        this.referer = cleanUrl
                    }
                )
                return true
            }

            val subDoc = response.document
            val subHtml = response.text
            var subFound = false

            // 1. Direct MP4 / Fast Cloud buttons on final download page (e.g. check_3.txt)
            val fileTitle = subDoc.selectFirst(".dlh-htitle, .mlbd-exact-filename")?.text()?.trim()
            val ctaLinks = subDoc.select("a.dlh-cta.mp4[href], a.dlh-cta[href], a[href*='r2.cloudflarestorage.com']")
            for (cta in ctaLinks) {
                val href = fixUrlNull(cta.attr("href")) ?: continue
                if (isLikelyAdOrJunk(href)) continue
                val btnLabel = cta.attr("data-btn").trim()
                    .ifBlank { cta.text().replace(Regex("\\s+"), " ").trim() }
                    .ifBlank { "$customName Fast Cloud" }
                val displayName = if (!fileTitle.isNullOrBlank()) "$btnLabel ($fileTitle)" else btnLabel
                val isM3u8 = href.contains(".m3u8", ignoreCase = true)

                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = displayName,
                        url = href,
                        type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        this.quality = parseQuality("$displayName $href")
                        this.referer = cleanUrl
                    }
                )
                subFound = true
            }

            if (subFound) return true

            // 2. Clean media URLs in subHtml (excluding guide/ad URLs)
            for (match in mediaUrlRegex.findAll(subHtml)) {
                val mediaUrl = match.value.replace("&amp;", "&")
                if (isLikelyAdOrJunk(mediaUrl)) continue
                val isM3u8 = mediaUrl.contains(".m3u8", ignoreCase = true)
                callback.invoke(
                    newExtractorLink(
                        source = name,
                        name = "$customName Stream",
                        url = mediaUrl,
                        type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        this.quality = parseQuality("$customName $mediaUrl")
                        this.referer = cleanUrl
                    }
                )
                subFound = true
            }

            // 3. Download/watch links or inner iframes on intermediate page
            for (dlAnchor in subDoc.select("a[href]")) {
                val href = fixUrlNull(dlAnchor.attr("href")) ?: continue
                if (href == cleanUrl || isLikelyAdOrJunk(href)) continue
                val textLower = dlAnchor.text().lowercase()
                val hrefLower = href.lowercase()
                if (hrefLower.endsWith(".mp4") ||
                    hrefLower.endsWith(".m3u8") ||
                    hrefLower.endsWith(".mkv") ||
                    hrefLower.contains("r2.cloudflarestorage.com") ||
                    hrefLower.contains("download") ||
                    hrefLower.contains("stream") ||
                    textLower.contains("download") ||
                    textLower.contains("watch") ||
                    textLower.contains("stream")
                ) {
                    if (hrefLower.endsWith(".mp4") ||
                        hrefLower.endsWith(".m3u8") ||
                        hrefLower.endsWith(".mkv") ||
                        hrefLower.contains("r2.cloudflarestorage.com")
                    ) {
                        val isM3u8 = hrefLower.endsWith(".m3u8")
                        val anchorName = dlAnchor.text().replace(Regex("\\s+"), " ").trim().ifBlank { "$customName File" }
                        callback.invoke(
                            newExtractorLink(
                                source = name,
                                name = anchorName,
                                url = href,
                                type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            ) {
                                this.quality = parseQuality("$anchorName $href")
                                this.referer = cleanUrl
                            }
                        )
                        subFound = true
                    } else if (!href.startsWith(mainUrl) && loadExtractor(href, cleanUrl, subtitleCallback, callback)) {
                        subFound = true
                    }
                }
            }

            for (match in iframeUrlRegex.findAll(subHtml)) {
                val innerSrc = fixUrlNull(match.groupValues.getOrNull(1)) ?: continue
                if (innerSrc != cleanUrl && !isLikelyAdOrJunk(innerSrc)) {
                    if (loadExtractor(innerSrc, cleanUrl, subtitleCallback, callback)) {
                        subFound = true
                    }
                }
            }

            subFound
        } catch (_: Exception) {
            false
        }
    }
}
