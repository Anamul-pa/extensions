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
    private val fslWorkerRegex = Regex("""https?://[^\s"'<>\\]*(?:fsl-cdn|movielinkbdcdn1\.workers\.dev)[^\s"'<>\\]*""")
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

    private fun isDirectStreamOrFileUrl(url: String): Boolean {
        val u = url.lowercase()
        return u.contains(".m3u8") ||
            u.contains(".mp4") ||
            u.contains(".mkv") ||
            u.contains("r2.cloudflarestorage.com") ||
            u.contains("movielinkbdcdn1.workers.dev") ||
            u.contains("fsl-cdn")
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

        if (hdEpButtons.is
