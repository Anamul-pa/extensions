package com.myanimeroll

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

class MyAnimeRollProvider : MainAPI() {
    override var mainUrl = "https://myanimeroll.in"
    override var name = "MyAnimeRoll"
    override val hasMainPage = true
    override var lang = "hi"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val gatewayBase = "https://love.myanimeroll.in"
    private val cfKiller by lazy { CloudflareKiller() }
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

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data.trim('/')
        val url = when {
            path.isEmpty() && page <= 1 -> "$mainUrl/"
            path.isEmpty() -> "$mainUrl/page/$page/"
            page <= 1 -> "$mainUrl/$path/"
            else -> "$mainUrl/$path/page/$page/"
        }

        val doc = app.get(url, headers = defaultHeaders).document
        val items = doc.select("div.post-card").mapNotNull { card ->
            val linkEl = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = fixUrl(linkEl.attr("href"))
            val title = card.selectFirst("h2.card-title, h3, h4")?.text()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            val poster = card.selectFirst("img")?.attr("src")?.let { fixUrlNull(it) }

            val isMovie = href.contains("movie", ignoreCase = true) || title.contains("movie", ignoreCase = true)
            if (isMovie) {
                newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster }
            } else {
                newAnimeSearchResponse(title, href, TvType.Anime) { posterUrl = poster }
            }
        }.distinctBy { it.url }

        val hasNext = doc.selectFirst("a.next.page-numbers") != null || items.size >= 10
        return newHomePageResponse(listOf(HomePageList(request.name, items)), hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", headers = defaultHeaders).document
        return doc.select("div.post-card").mapNotNull { card ->
            val linkEl = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = fixUrl(linkEl.attr("href"))
            val title = card.selectFirst("h2.card-title, h3, h4")?.text()?.trim()
                ?: card.selectFirst("img")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            val poster = card.selectFirst("img")?.attr("src")?.let { fixUrlNull(it) }
            newAnimeSearchResponse(title, href, TvType.Anime) { posterUrl = poster }
        }.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        val fullUrl = fixUrl(url)
        val doc = app.get(fullUrl, headers = defaultHeaders).document

        val title = doc.selectFirst("h1.post-h1-title")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { fixUrlNull(it) }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()

        val epLinks = doc.select("a[href*='love.myanimeroll.in'][href*='ep=']")
            .map { it.attr("href").trim() }
            .distinct()

        if (epLinks.isEmpty()) {
            val fallbackGateway = doc.select("a[href*='love.myanimeroll.in']")
                .map { it.attr("href").trim() }
                .firstOrNull { !it.contains("wp-content") && !it.contains("wp-includes") }
                ?: fullUrl

            return newMovieLoadResponse(title, fullUrl, TvType.Movie, fallbackGateway) {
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

    private fun extractHubUrls(rawHtml: String): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()

        Regex("https?://love\\.myanimeroll\\.in/hub/(drive|video)/([a-zA-Z0-9_-]+)", RegexOption.IGNORE_CASE)
            .findAll(rawHtml).forEach { m ->
                val mode = m.groupValues[1].lowercase()
                val slug = m.groupValues[2]
                result.putIfAbsent("https://hubcloud.ist/$mode/$slug", "HD")
            }

        Regex("https?://hubcloud\\.[a-z0-9.-]+/(drive|video)/([a-zA-Z0-9_-]+)", RegexOption.IGNORE_CASE)
            .findAll(rawHtml).forEach { m ->
                val mode = m.groupValues[1].lowercase()
                val slug = m.groupValues[2]
                result.putIfAbsent("https://hubcloud.ist/$mode/$slug", "HD")
            }

        return result
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.e("MAR_DEBUG", "loadLinks START data=$data")

        val res = try {
            app.get(
                data,
                headers = mapOf("Referer" to "$mainUrl/"),
                interceptor = cfKiller,
                timeout = 30
            )
        } catch (e: Exception) {
            Log.e("MAR_DEBUG", "Gateway fetch FAILED: ${e.javaClass.simpleName}: ${e.message}")
            return false
        }

        val fullHtml = res.text
        Log.e("MAR_DEBUG", "Gateway HTTP=${res.code} len=${fullHtml.length}")

        val doc = res.document
        val epParam = Regex("[?&]ep=(\\d+)").find(data)?.groupValues?.getOrNull(1)
        val epContainer = if (epParam != null) {
            doc.selectFirst("#mar-ep-section-$epParam") ?: doc
        } else {
            doc
        }

        val hubTargets = LinkedHashMap<String, String>()
        val qualityCards = epContainer.select(".mar-quality-card")
        val scopes = if (qualityCards.isNotEmpty()) qualityCards else listOf(epContainer)

        for (card in scopes) {
            val cardText = card.text()
            val qLabel = when {
                cardText.contains("1080p", ignoreCase = true) -> "1080p"
                cardText.contains("720p", ignoreCase = true) -> "720p"
                cardText.contains("480p", ignoreCase = true) -> "480p"
                else -> "HD"
            }

            for (a in card.select("a[href]")) {
                val href = a.attr("href").trim()
                val orig = a.attr("data-mar-original").trim()

                if (href.contains("/hub/drive/") || href.contains("/hub/video/")) {
                    val mode = if (href.contains("/hub/video/")) "video" else "drive"
                    val slug = href.substringAfterLast("/").substringBefore("?")
                    if (slug.isNotBlank()) {
                        hubTargets.putIfAbsent("https://hubcloud.ist/$mode/$slug", qLabel)
                    }
                } else if (orig.contains("hubcloud", ignoreCase = true)) {
                    val mode = if (orig.contains("/video/")) "video" else "drive"
                    val slug = orig.substringAfterLast("/").substringBefore("?")
                    if (slug.isNotBlank()) {
                        hubTargets.putIfAbsent("https://hubcloud.ist/$mode/$slug", qLabel)
                    }
                }
            }
        }

        if (hubTargets.isEmpty()) {
            hubTargets.putAll(extractHubUrls(epContainer.html()))
        }
        if (hubTargets.isEmpty()) {
            hubTargets.putAll(extractHubUrls(fullHtml))
        }

        Log.e("MAR_DEBUG", "hubTargets count=${hubTargets.size} keys=${hubTargets.keys}")

        val found = AtomicBoolean(false)
        val emitted = Collections.synchronizedSet(HashSet<String>())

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
            Log.e("MAR_DEBUG", "EMIT [$label][$qualityStr] -> $clean")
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
            found.set(true)
        }

        hubTargets.entries.toList().amap { (hubUrl, qLabel) ->
            var resolved = false
            try {
                val encoded = URLEncoder.encode(hubUrl, "UTF-8")
                val apiUrl = "$gatewayBase/hub/hubcloud.php?url=$encoded"
                val apiRes = app.get(
                    apiUrl,
                    headers = mapOf("Referer" to data),
                    interceptor = cfKiller,
                    timeout = 30
                )
                val apiText = apiRes.text.trim()
                Log.e("MAR_DEBUG", "hubcloud.php HTTP=${apiRes.code} body=${apiText.take(200)}")

                val jsonStart = apiText.indexOf('{')
                if (jsonStart >= 0) {
                    val obj = JSONObject(apiText.substring(jsonStart))
                    val servers = obj.optJSONArray("servers")
                    if (servers != null) {
                        val pixelList = ArrayList<Pair<String, String>>()
                        val otherList = ArrayList<Pair<String, String>>()

                        for (i in 0 until servers.length()) {
                            val sObj = servers.optJSONObject(i) ?: continue
                            val srvName = sObj.optString("server", "Server").replace("Download ", "").trim()
                            val srvLink = sObj.optString("link", "").replace("\\/", "/").trim()
                            val lower = srvLink.lowercase()

                            if (srvLink.isBlank() || lower.contains("t.me/") || lower.contains("telegram")) continue
                            if (lower.contains("hubcloud.mov/drive/zd/")) continue

                            if (lower.contains("pixeldrain.") && lower.contains("/u/")) {
                                pixelList.add("PixelServer" to srvLink.replace("/u/", "/api/file/"))
                            } else {
                                otherList.add(srvName to srvLink)
                            }
                        }

                        for ((label, link) in pixelList) {
                            emitStream(link, label, qLabel, "")
                            resolved = true
                        }
                        for ((label, link) in otherList) {
                            val lower = link.lowercase()
                            if (lower.contains("gofile")) {
                                if (loadExtractor(link, "$gatewayBase/", subtitleCallback, callback)) {
                                    found.set(true)
                                    resolved = true
                                }
                            } else {
                                emitStream(link, label, qLabel, "")
                                resolved = true
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("MAR_DEBUG", "hubcloud.php FAILED for $hubUrl: ${e.javaClass.simpleName}: ${e.message}")
            }

            if (!resolved) {
                try {
                    if (loadExtractor(hubUrl, data, subtitleCallback, callback)) {
                        found.set(true)
                    }
                } catch (e: Exception) {
                    Log.e("MAR_DEBUG", "loadExtractor FAILED for $hubUrl: ${e.message}")
                }
            }
        }

        Log.e("MAR_DEBUG", "loadLinks END found=${found.get()}")
        return found.get()
    }
}
