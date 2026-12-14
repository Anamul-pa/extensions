package com.movielinkbd

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MovieLinkBdProvider : MainAPI() {
    override var mainUrl = "https://movielinkbd.tv"
    override var name = "MovieLinkBD"
    override val hasMainPage = true
    override var lang = "bn"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val yearRegex = Regex("(19|20)\\d{2}")
    private val epNumRegex = Regex("(\\d+)$")
    private val mediaUrlRegex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mkv)(?:\?[^\s"'<>\\]*)?""")

    override val mainPage = mainPageOf(
        "$mainUrl/movies/" to "Latest Movies",
        "$mainUrl/tvshows/" to "TV Series",
        "$mainUrl/genre/bangla/" to "Bangla Movies",
        "$mainUrl/genre/hindi-dubbed/" to "Hindi Dubbed",
        "$mainUrl/genre/dual-audio/" to "Dual Audio"
    )

    private fun extractImageUrl(el: Element?): String? {
        if (el == null) return null
        if (el.tagName() == "meta") {
            return fixUrlNull(el.attr("content"))
        }
        val raw = el.attr("data-src")
            .ifBlank { el.attr("data-lazy-src") }
            .ifBlank { el.attr("src") }
        return fixUrlNull(raw)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        if (href == mainUrl || href == "$mainUrl/") return null

        val headingText = selectFirst(".data h3, .title, h3, h2, .entry-title")?.text()?.trim()
        val altTitle = anchor.attr("title").trim().ifBlank { selectFirst("img")?.attr("alt")?.trim() ?: "" }
        val title = if (!headingText.isNullOrBlank()) headingText else altTitle
        if (title.isBlank()) return null

        val posterUrl = extractImageUrl(selectFirst("img"))
        val badgeText = selectFirst(".tvshows, .badge-tv")?.text() ?: ""
        val isTv = href.contains("/tvshows/") ||
            href.contains("/series/") ||
            badgeText.contains("TV", ignoreCase = true)

        return if (isTv) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = posterUrl
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = posterUrl
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) {
            request.data
        } else {
            "${request.data.trimEnd('/')}/page/$page/"
        }

        val doc = app.get(url).document
        val elements = doc.select("article.item, .items .item, .movies-list .ml-item, article.post")
        val items = mutableListOf<SearchResponse>()
        val seenUrls = HashSet<String>()

        for (el in elements) {
            val sr = el.toSearchResult() ?: continue
            if (seenUrls.add(sr.url)) {
                items.add(sr)
            }
        }

        val hasNext = doc.selectFirst(".pagination .next, a.nextpostslink, .nav-previous a") != null || items.size >= 12
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/?s=$encoded"
        val doc = app.get(url).document
        val elements = doc.select(".result-item article, article.item, .items .item, article.post")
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

    private suspend fun parseEpisodes(doc: Document, fallbackPoster: String?): List<Episode> {
        val episodes = mutableListOf<Episode>()
        val seasonBlocks = doc.select("#seasons .se-c")

        if (seasonBlocks.isNotEmpty()) {
            for (sIdx in seasonBlocks.indices) {
                val block = seasonBlocks[sIdx]
                val seasonNum = block.selectFirst(".se-q .se-t")?.text()?.trim()?.toIntOrNull() ?: (sIdx + 1)
                val epItems = block.select(".episodios li")

                for (eIdx in epItems.indices) {
                    val li = epItems[eIdx]
                    val epAnchor = li.selectFirst(".episodiotitle a, a[href]") ?: continue
                    val epUrl = fixUrlNull(epAnchor.attr("href")) ?: continue
                    val numerando = li.selectFirst(".numerando")?.text()?.trim() ?: ""
                    val epNum = epNumRegex.find(numerando)?.value?.toIntOrNull() ?: (eIdx + 1)
                    val epTitle = epAnchor.text().trim().ifBlank { "Episode $epNum" }
                    val epThumb = extractImageUrl(li.selectFirst(".imagen img, img")) ?: fallbackPoster

                    episodes.add(
                        newEpisode(epUrl) {
                            name = epTitle
                            season = seasonNum
                            episode = epNum
                            posterUrl = epThumb
                        }
                    )
                }
            }
            return episodes
        }

        val fallbackItems = doc.select("#seasons .se-c .episodios li, .episodios li, .seasons-list .episode-item")
        for (idx in fallbackItems.indices) {
            val el = fallbackItems[idx]
            val epAnchor = el.selectFirst("a[href]") ?: continue
            val epUrl = fixUrlNull(epAnchor.attr("href")) ?: continue
            val epTitle = epAnchor.text().trim().ifBlank { "Episode ${idx + 1}" }

            episodes.add(
                newEpisode(epUrl) {
                    name = epTitle
                    season = 1
                    episode = idx + 1
                    posterUrl = fallbackPoster
                }
            )
        }
        return episodes
    }

    private suspend fun buildTvResponse(
        title: String,
        url: String,
        poster: String?,
        backdrop: String?,
        plot: String?,
        year: Int?,
        tags: List<String>,
        episodes: List<Episode>
    ): TvSeriesLoadResponse {
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            posterUrl = poster
            backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.tags = tags
        }
    }

    private suspend fun buildMovieResponse(
        title: String,
        url: String,
        poster: String?,
        backdrop: String?,
        plot: String?,
        year: Int?,
        tags: List<String>
    ): MovieLoadResponse {
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            posterUrl = poster
            backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.tags = tags
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val response = app.get(url)
        val doc = response.document

        val rawTitle = doc.selectFirst(".sheader .data h1, h1.entry-title, .info h1, h1")?.text()?.trim()
        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
        val title = if (!rawTitle.isNullOrBlank()) rawTitle else ogTitle
        if (title.isNullOrBlank()) return null

        val poster = extractImageUrl(doc.selectFirst(".sheader .poster img, .poster img, meta[property=og:image]"))
        val backdrop = extractImageUrl(doc.selectFirst(".g-item a[href], .backdrop img, meta[property=og:image]"))

        val plotEl = doc.selectFirst(".wp-content p, #info .wp-content, .entry-content p, meta[name=description]")
        val plot = if (plotEl?.tagName() == "meta") {
            plotEl.attr("content").trim().ifBlank { null }
        } else {
            plotEl?.text()?.trim()?.ifBlank { null }
        }

        val dateText = doc.selectFirst(".sheader .extra .date, .year, .release")?.text() ?: ""
        val year = yearRegex.find(dateText)?.value?.toIntOrNull()

        val tags = mutableListOf<String>()
        for (tagEl in doc.select(".sgeneros a, .genres a, a[rel=tag]")) {
            val t = tagEl.text().trim()
            if (t.isNotBlank()) tags.add(t)
        }

        val hasEpisodeNodes = doc.selectFirst("#seasons .se-c .episodios li, .episodios li, .seasons-list .episode-item") != null
        val isTv = url.contains("/tvshows/") || url.contains("/series/") || hasEpisodeNodes

        return if (isTv) {
            val episodes = parseEpisodes(doc, poster)
            buildTvResponse(title, url, poster, backdrop, plot, year, tags, episodes)
        } else {
            buildMovieResponse(title, url, poster, backdrop, plot, year, tags)
        }
    }

    data class DooPlayerResponse(
        @JsonProperty("embed_url") val embedUrl: String? = null,
        @JsonProperty("type") val type: String? = null
    )

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data).document
        var found = false

        val iframes = doc.select("iframe[src], .pframe iframe[src], #playex iframe[src], .video-container iframe[src]")
        for (iframe in iframes) {
            val src = fixUrlNull(iframe.attr("src")) ?: continue
            if (!src.contains("googletagmanager") && !src.contains("facebook.com")) {
                if (handleEmbedOrDirect(src, data, subtitleCallback, callback)) {
                    found = true
                }
            }
        }

        val playerOptions = doc.select("#playeroptionsul li[data-post], .dooplay_player_option[data-post]")
        for (opt in playerOptions) {
            val postId = opt.attr("data-post")
            val nume = opt.attr("data-nume")
            val type = opt.attr("data-type").ifBlank { "movie" }
            if (postId.isNotBlank() && nume.isNotBlank() && nume != "trailer") {
                val res = app.post(
                    "$mainUrl/wp-admin/admin-ajax.php",
                    data = mapOf(
                        "action" to "doo_player_ajax",
                        "post" to postId,
                        "nume" to nume,
                        "type" to type
                    ),
                    referer = data,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest")
                ).parsedSafe<DooPlayerResponse>()

                val embedUrl = fixUrlNull(res?.embedUrl)
                if (!embedUrl.isNullOrBlank()) {
                    if (handleEmbedOrDirect(embedUrl, data, subtitleCallback, callback)) {
                        found = true
                    }
                }
            }
        }

        val html = doc.html()
        val directUrls = mediaUrlRegex.findAll(html).map { it.value }.distinct().toList()
        for (streamUrl in directUrls) {
            val isM3u8 = streamUrl.contains(".m3u8", ignoreCase = true)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name Direct",
                    url = streamUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = data
                    this.quality = Qualities.Unknown.value
                }
            )
            found = true
        }

        val downloadLinks = doc.select("#download a[href], .links_table a[href], .download-links a[href], a.button[href]")
        for (linkEl in downloadLinks) {
            val dlUrl = fixUrlNull(linkEl.attr("href")) ?: continue
            if (dlUrl.startsWith("http") && !dlUrl.startsWith(mainUrl)) {
                if (handleEmbedOrDirect(dlUrl, data, subtitleCallback, callback)) {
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
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val cleanUrl = url.trim()
        if (cleanUrl.contains(".m3u8", ignoreCase = true) || cleanUrl.contains(".mp4", ignoreCase = true)) {
            val isM3u8 = cleanUrl.contains(".m3u8", ignoreCase = true)
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = name,
                    url = cleanUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = referer
                    this.quality = Qualities.Unknown.value
                }
            )
            return true
        }
        return loadExtractor(cleanUrl, referer, subtitleCallback, callback)
    }
}
