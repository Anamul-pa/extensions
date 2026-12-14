package com.movielinkbd

import com.fasterxml.jackson.annotation.JsonProperty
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
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "$mainUrl/movies/" to "Latest Movies",
        "$mainUrl/tvshows/" to "TV Series",
        "$mainUrl/genre/bangla/" to "Bangla Movies",
        "$mainUrl/genre/hindi-dubbed/" to "Hindi Dubbed",
        "$mainUrl/genre/dual-audio/" to "Dual Audio"
    )

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = this.selectFirst("a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        if (href == mainUrl || href == "$mainUrl/") return null

        val title = (
            this.selectFirst(".data h3, .title, h3, h2, .entry-title")?.text()
                ?: anchor.attr("title")
                ?: this.selectFirst("img")?.attr("alt")
            )?.trim()?.takeIf { it.isNotBlank() } ?: return null

        val posterUrl = fixUrlNull(
            this.selectFirst("img")?.let { img ->
                img.attr("data-src").ifBlank {
                    img.attr("data-lazy-src").ifBlank {
                        img.attr("src")
                    }
                }
            }
        )

        val isTv = href.contains("/tvshows/") || href.contains("/series/") ||
            this.selectFirst(".tvshows, .badge-tv")?.text()?.contains("TV", ignoreCase = true) == true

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
        val items = doc.select("article.item, .items .item, .movies-list .ml-item, article.post")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

        val hasNext = doc.selectFirst(".pagination .next, a.nextpostslink, .nav-previous a") != null || items.size >= 12
        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "$mainUrl/?s=$encoded"
        val doc = app.get(url).document

        return doc.select(".result-item article, article.item, .items .item, article.post")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document

        val title = (
            doc.selectFirst(".sheader .data h1, h1.entry-title, .info h1, h1")?.text()
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
            )?.trim() ?: return null

        val poster = fixUrlNull(
            doc.selectFirst(".sheader .poster img, .poster img, meta[property=og:image]")?.let { el ->
                if (el.tagName() == "meta") el.attr("content")
                else el.attr("data-src").ifBlank { el.attr("src") }
            }
        )

        val backdrop = fixUrlNull(
            doc.selectFirst(".g-item a[href], .backdrop img, meta[property=og:image]")?.let { el ->
                when (el.tagName()) {
                    "a" -> el.attr("href")
                    "meta" -> el.attr("content")
                    else -> el.attr("data-src").ifBlank { el.attr("src") }
                }
            }
        )

        val plot = doc.selectFirst(".wp-content p, #info .wp-content, .entry-content p, meta[name=description]")?.let { el ->
            if (el.tagName() == "meta") el.attr("content") else el.text()
        }?.trim()

        val year = doc.selectFirst(".sheader .extra .date, .year, .release")?.text()
            ?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() }

        val tags = doc.select(".sgeneros a, .genres a, a[rel=tag]").map { it.text().trim() }.filter { it.isNotBlank() }

        val episodeElements = doc.select("#seasons .se-c .episodios li, .episodios li, .seasons-list .episode-item")
        val isTv = url.contains("/tvshows/") || url.contains("/series/") || episodeElements.isNotEmpty()

        return if (isTv) {
            val episodes = mutableListOf<Episode>()

            val seasonBlocks = doc.select("#seasons .se-c")
            if (seasonBlocks.isNotEmpty()) {
                seasonBlocks.forEachIndexed { sIdx, block ->
                    val seasonNum = block.selectFirst(".se-q .se-t")?.text()?.trim()?.toIntOrNull() ?: (sIdx + 1)
                    block.select(".episodios li").forEachIndexed { eIdx, li ->
                        val epAnchor = li.selectFirst(".episodiotitle a, a[href]") ?: return@forEachIndexed
                        val epUrl = fixUrlNull(epAnchor.attr("href")) ?: return@forEachIndexed
                        val numerando = li.selectFirst(".numerando")?.text()?.trim() ?: ""
                        val epNum = Regex("(\\d+)$").find(numerando)?.value?.toIntOrNull() ?: (eIdx + 1)
                        val epTitle = epAnchor.text().trim().ifBlank { "Episode $epNum" }
                        val epThumb = fixUrlNull(
                            li.selectFirst(".imagen img, img")?.let { img ->
                                img.attr("data-src").ifBlank { img.attr("src") }
                            }
                        )

                        episodes.add(
                            newEpisode(epUrl) {
                                this.name = epTitle
                                this.season = seasonNum
                                this.episode = epNum
                                this.posterUrl = epThumb ?: poster
                            }
                        )
                    }
                }
            } else {
                episodeElements.forEachIndexed { idx, el ->
                    val epAnchor = el.selectFirst("a[href]") ?: return@forEachIndexed
                    val epUrl = fixUrlNull(epAnchor.attr("href")) ?: return@forEachIndexed
                    val epTitle = epAnchor.text().trim().ifBlank { "Episode ${idx + 1}" }
                    episodes.add(
                        newEpisode(epUrl) {
                            this.name = epTitle
                            this.season = 1
                            this.episode = idx + 1
                            this.posterUrl = poster
                        }
                    )
                }
            }

            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
            }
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

        // 1. Direct iframe embeds on page
        doc.select("iframe[src], .pframe iframe[src], #playex iframe[src], .video-container iframe[src]").forEach { iframe ->
            val src = fixUrlNull(iframe.attr("src")) ?: return@forEach
            if (!src.contains("googletagmanager") && !src.contains("facebook.com")) {
                if (handleEmbedOrDirect(src, data, subtitleCallback, callback)) {
                    found = true
                }
            }
        }

        // 2. DooPlay AJAX player options (#playeroptionsul li)
        doc.select("#playeroptionsul li[data-post], .dooplay_player_option[data-post]").forEach { opt ->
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

        // 3. Direct stream or download links in page HTML/scripts
        val html = doc.html()
        val mediaRegex = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4|mkv)(?:\?[^\s"'<>\\]*)?""")
        mediaRegex.findAll(html).map { it.value }.distinct().forEach { streamUrl ->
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

        // 4. Download table / button links (e.g., GDToT, HubCloud, FilePress, direct links)
        doc.select("#download a[href], .links_table a[href], .download-links a[href], a.button[href]").forEach { linkEl ->
            val dlUrl = fixUrlNull(linkEl.attr("href")) ?: return@forEach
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
