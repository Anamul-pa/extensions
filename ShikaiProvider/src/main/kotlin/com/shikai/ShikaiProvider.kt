package com.shikai

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

class ShikaiProvider : MainAPI() {
    override var mainUrl = "https://shikai.biz"
    override var name = "Shikai"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val apiBase = "https://api.shikai.biz"
    private val aniListUrl = "https://graphql.anilist.co"
    private val providers = listOf("Goku", "Karl - 1", "Koto", "Nexus")
    private val audioModes = listOf("sub", "dub")

    private val mediaFields = """
        id
        idMal
        title {
          romaji
          english
          native
        }
        coverImage {
          extraLarge
          large
          medium
        }
        bannerImage
        description(asHtml: false)
        status
        episodes
        seasonYear
        format
        genres
    """.trimIndent()

    override val mainPage = mainPageOf(
        "TRENDING_DESC" to "Trending Now",
        "POPULARITY_DESC" to "Most Popular",
        "SCORE_DESC" to "Top Rated",
        "MOVIE" to "Anime Movies"
    )

    private fun pickTitle(titleObj: JSONObject?): String {
        if (titleObj == null) return "Unknown Anime"
        val eng = titleObj.optString("english").trim()
        if (eng.isNotEmpty() && eng != "null") return eng
        val rom = titleObj.optString("romaji").trim()
        if (rom.isNotEmpty() && rom != "null") return rom
        val nat = titleObj.optString("native").trim()
        if (nat.isNotEmpty() && nat != "null") return nat
        return "Unknown Anime"
    }

    private fun isValidHttpUrl(value: String?): Boolean {
        val v = value?.trim() ?: return false
        return v.isNotEmpty() && v != "null" && v.startsWith("http")
    }

    private fun pickCover(mediaObj: JSONObject): String? {
        val coverObj = mediaObj.optJSONObject("coverImage")
        val candidates = listOf(
            coverObj?.optString("extraLarge"),
            coverObj?.optString("large"),
            coverObj?.optString("medium"),
            mediaObj.optString("bannerImage")
        )
        for (item in candidates) {
            if (isValidHttpUrl(item)) return item?.trim()
        }
        return null
    }

    private fun toSearchResponse(mediaObj: JSONObject): SearchResponse? {
        val id = mediaObj.optInt("id", -1)
        if (id <= 0) return null
        val title = pickTitle(mediaObj.optJSONObject("title"))
        val poster = pickCover(mediaObj)
        val format = mediaObj.optString("format").uppercase()
        val url = "$mainUrl/?watch=$id&ep=1"
        return if (format == "MOVIE") {
            newMovieSearchResponse(title, url, TvType.Movie) {
                posterUrl = poster
            }
        } else {
            newAnimeSearchResponse(title, url, TvType.Anime) {
                posterUrl = poster
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val isMovie = request.data == "MOVIE"
        val query = if (isMovie) {
            """
            query (${'$'}page: Int, ${'$'}perPage: Int) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                pageInfo { hasNextPage }
                media(type: ANIME, format: MOVIE, sort: [POPULARITY_DESC, SCORE_DESC], isAdult: false) {
                  $mediaFields
                }
              }
            }
            """.trimIndent()
        } else {
            """
            query (${'$'}page: Int, ${'$'}perPage: Int, ${'$'}sort: [MediaSort]) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                pageInfo { hasNextPage }
                media(type: ANIME, sort: ${'$'}sort, isAdult: false) {
                  $mediaFields
                }
              }
            }
            """.trimIndent()
        }

        val variables = JSONObject().apply {
            put("page", page)
            put("perPage", 24)
            if (!isMovie) {
                put("sort", JSONArray().put(request.data))
            }
        }

        val headers = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "Referer" to "$mainUrl/"
        )

        val body = JSONObject().apply {
            put("query", query)
            put("variables", variables)
        }.toString()

        val responseText = app.post(aniListUrl, headers = headers, requestBody = body.toRequestBody()).text
        val root = JSONObject(responseText)
        val pageObj = root.optJSONObject("data")?.optJSONObject("Page")
        val mediaArr = pageObj?.optJSONArray("media") ?: JSONArray()
        val hasNext = pageObj?.optJSONObject("pageInfo")?.optBoolean("hasNextPage", false) ?: false

        val list = ArrayList<SearchResponse>()
        for (i in 0 until mediaArr.length()) {
            val item = mediaArr.optJSONObject(i) ?: continue
            toSearchResponse(item)?.let { list.add(it) }
        }

        return newHomePageResponse(request.name, list, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val gqlQuery = """
            query (${'$'}search: String, ${'$'}page: Int, ${'$'}perPage: Int) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                media(search: ${'$'}search, type: ANIME, sort: POPULARITY_DESC, isAdult: false) {
                  $mediaFields
                }
              }
            }
        """.trimIndent()

        val variables = JSONObject().apply {
            put("search", trimmed)
            put("page", 1)
            put("perPage", 24)
        }

        val headers = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "Referer" to "$mainUrl/"
        )

        val body = JSONObject().apply {
            put("query", gqlQuery)
            put("variables", variables)
        }.toString()

        val responseText = app.post(aniListUrl, headers = headers, requestBody = body.toRequestBody()).text
        val mediaArr = JSONObject(responseText)
            .optJSONObject("data")
            ?.optJSONObject("Page")
            ?.optJSONArray("media") ?: JSONArray()

        val results = ArrayList<SearchResponse>()
        for (i in 0 until mediaArr.length()) {
            val item = mediaArr.optJSONObject(i) ?: continue
            toSearchResponse(item)?.let { results.add(it) }
        }
        return results
    }

    private fun extractAnimeId(url: String): Int? {
        val watchMatch = Regex("[?&]watch=(\\d+)").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (watchMatch != null && watchMatch > 0) return watchMatch
        val idMatch = Regex("[?&]id=(\\d+)").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (idMatch != null && idMatch > 0) return idMatch
        return null
    }

    override suspend fun load(url: String): LoadResponse? {
        val animeId = extractAnimeId(url) ?: return null

        val gqlQuery = """
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                $mediaFields
              }
            }
        """.trimIndent()

        val variables = JSONObject().apply {
            put("id", animeId)
        }

        val headers = mapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "Referer" to "$mainUrl/"
        )

        val body = JSONObject().apply {
            put("query", gqlQuery)
            put("variables", variables)
        }.toString()

        var title = "Anime $animeId"
        var poster: String? = null
        var backdrop: String? = null
        var plot: String? = null
        var year: Int? = null
        var totalEpCount = 1
        var format = ""
        val tags = ArrayList<String>()

        try {
            val metaText = app.post(aniListUrl, headers = headers, requestBody = body.toRequestBody()).text
            val mediaObj = JSONObject(metaText).optJSONObject("data")?.optJSONObject("Media")
            if (mediaObj != null) {
                title = pickTitle(mediaObj.optJSONObject("title"))
                poster = pickCover(mediaObj)
                val rawBanner = mediaObj.optString("bannerImage").trim()
                backdrop = if (isValidHttpUrl(rawBanner)) rawBanner else poster
                val rawDesc = mediaObj.optString("description").trim()
                if (rawDesc.isNotEmpty() && rawDesc != "null") {
                    plot = rawDesc.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                }
                val y = mediaObj.optInt("seasonYear", -1)
                if (y > 1900) year = y
                val epCount = mediaObj.optInt("episodes", 0)
                if (epCount > 0) totalEpCount = epCount
                format = mediaObj.optString("format").uppercase()
                val genresArr = mediaObj.optJSONArray("genres")
                if (genresArr != null) {
                    for (i in 0 until genresArr.length()) {
                        val g = genresArr.optString(i).trim()
                        if (g.isNotEmpty() && !tags.contains(g)) tags.add(g)
                    }
                }
            }
        } catch (_: Exception) {
        }

        val episodes = ArrayList<Episode>()
        try {
            val epApiUrl = "$apiBase/api/episodes/$animeId"
            val epText = app.get(epApiUrl, referer = "$mainUrl/?watch=$animeId&ep=1").text
            val epJson = JSONObject(epText)
            val epArr = epJson.optJSONArray("episodes")
            if (epArr != null && epArr.length() > 0) {
                for (i in 0 until epArr.length()) {
                    val epObj = epArr.optJSONObject(i) ?: continue
                    val epNum = epObj.optInt("number", i + 1)
                    val epTitle = epObj.optString("title").trim().takeIf { it.isNotEmpty() && it != "null" }
                        ?: "Episode $epNum"
                    val epImg = epObj.optString("image").trim().takeIf { isValidHttpUrl(it) } ?: poster
                    val epDesc = epObj.optString("description").trim().takeIf { it.isNotEmpty() && it != "null" }
                    episodes.add(
                        newEpisode("$animeId:$epNum") {
                            name = epTitle
                            season = 1
                            episode = epNum
                            posterUrl = epImg
                            description = epDesc
                        }
                    )
                }
            }
        } catch (_: Exception) {
        }

        if (episodes.isEmpty()) {
            val countToBuild = if (format == "MOVIE") 1 else totalEpCount.coerceAtLeast(1)
            for (epNum in 1..countToBuild) {
                episodes.add(
                    newEpisode("$animeId:$epNum") {
                        name = "Episode $epNum"
                        season = 1
                        episode = epNum
                        posterUrl = poster
                    }
                )
            }
        } else {
            episodes.sortBy { it.episode ?: Int.MAX_VALUE }
        }

        return newAnimeLoadResponse(title, url, TvType.Anime) {
            posterUrl = poster
            backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = year
            this.tags = tags
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun resolveSubtitleUrl(rawSubUrl: String): String? {
        val trimmed = rawSubUrl.trim()
        if (trimmed.isEmpty() || trimmed == "null") return null
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("/")) return "$apiBase$trimmed"
        return "$apiBase/$trimmed"
    }

    private fun unpackEval(html: String): String {
        val startIdx = html.indexOf("eval(function(p,a,c,k,e,d)")
        if (startIdx < 0) return html
        val snippet = html.substring(startIdx).take(12000)
        val splitMarker = "'.split('|')"
        val splitPos = snippet.indexOf(splitMarker)
        if (splitPos < 0) return html

        val afterSplit = snippet.substring(splitPos + splitMarker.length)
        val argsMatch = Regex("""^\s*\(\s*(\d+)\s*,\s*(\d+)\s*,\s*\{\s*\}\s*\)""").find(afterSplit)
            ?: return html

        val beforeSplit = snippet.substring(0, splitPos)
        val headerMatch = Regex(
            """eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*d\s*\)\s*\{.*?\}\s*\(\s*'"""
        ).find(beforeSplit) ?: return html

        val payloadStart = headerMatch.range.last + 1
        val tailPattern = Regex("""'\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*'(.*)$""", RegexOption.DOT_MATCHES_ALL)
        val bodyPart = beforeSplit.substring(payloadStart)
        val tailMatch = tailPattern.find(bodyPart) ?: return html

        var payload = bodyPart.substring(0, tailMatch.range.first)
            .replace("\\'", "'")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
        val radix = tailMatch.groupValues[1].toIntOrNull() ?: argsMatch.groupValues[1].toIntOrNull() ?: 62
        val count = tailMatch.groupValues[2].toIntOrNull() ?: argsMatch.groupValues[2].toIntOrNull() ?: return html
        val syms = tailMatch.groupValues[3].split("|")

        fun encodeIndex(num: Int): String {
            val prefix = if (num < radix) "" else encodeIndex(num / radix)
            val rem = num % radix
            val ch = if (rem > 35) (rem + 29).toChar().toString() else rem.toString(36)
            return prefix + ch
        }

        for (i in count - 1 downTo 0) {
            val sym = syms.getOrNull(i)
            if (!sym.isNullOrEmpty()) {
                val token = encodeIndex(i)
                payload = payload.replace(Regex("\\b${Regex.escape(token)}\\b"), Regex.escapeReplacement(sym))
            }
        }
        return "$html\n$payload"
    }

    private fun extractMediaUrlsFromText(text: String): List<String> {
        val found = LinkedHashSet<String>()
        val unescaped = text
            .replace("\\/", "/")
            .replace("\\u0026", "&")

        Regex("""https?://[^\s"'<>\\)]+\.m3u8[^\s"'<>\\)]*""", RegexOption.IGNORE_CASE)
            .findAll(unescaped)
            .forEach { found.add(it.value.trimEnd(',', ';')) }

        Regex("""https?://[^\s"'<>\\)]+\.mp4[^\s"'<>\\)]*""", RegexOption.IGNORE_CASE)
            .findAll(unescaped)
            .forEach { found.add(it.value.trimEnd(',', ';')) }

        return found.toList()
    }

    private fun extractSubtitlesFromPlayerJs(html: String): List<Pair<String, String>> {
        val subs = ArrayList<Pair<String, String>>()
        val subVarRegex = Regex("var\\s+playerjsSubtitle\\s*=\\s*\"([^\"]+)\"")
        val subVarMatch = subVarRegex.find(html)
        if (subVarMatch != null) {
            subVarMatch.groupValues[1].split(",").forEach { entry ->
                val item = entry.trim()
                val labelMatch = Regex("^\\[([^\\]]+)\\](.+)$").find(item)
                if (labelMatch != null) {
                    val lbl = labelMatch.groupValues[1].trim()
                    val u = labelMatch.groupValues[2].trim()
                    if (u.startsWith("http")) subs.add(lbl to u)
                }
            }
        }
        return subs
    }

    private suspend fun emitStreamLink(
        label: String,
        candidateUrl: String,
        refererUrl: String,
        seenStreams: HashSet<String>,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val cleanUrl = candidateUrl.trim()
        if (cleanUrl.isEmpty() || cleanUrl == "null") return false

        val isDirectMedia = cleanUrl.contains(".m3u8", ignoreCase = true) ||
            cleanUrl.contains(".mp4", ignoreCase = true)

        if (isDirectMedia) {
            if (!seenStreams.add(cleanUrl)) return true
            val isM3u8 = cleanUrl.contains(".m3u8", ignoreCase = true)
            val streamRef = when {
                cleanUrl.contains("flixcloud.cc", ignoreCase = true) -> "https://flixcloud.cc/"
                cleanUrl.contains("ravok.buzz", ignoreCase = true) -> "https://ravok.buzz/"
                cleanUrl.contains("yumezone.live", ignoreCase = true) -> "https://yumezone.live/"
                else -> refererUrl
            }
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$label (${if (isM3u8) "HLS" else "MP4"})",
                    url = cleanUrl,
                    type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.Unknown.value
                    this.referer = streamRef
                    this.headers = mapOf(
                        "Origin" to streamRef.trimEnd('/'),
                        "Referer" to streamRef
                    )
                }
            )
            return true
        }

        if (cleanUrl.contains("ravok.buzz", ignoreCase = true) || cleanUrl.contains("yumezone.live", ignoreCase = true)) {
            if (!seenStreams.add("page:$cleanUrl")) return false
            try {
                val pageResp = app.get(
                    cleanUrl,
                    headers = mapOf(
                        "Referer" to refererUrl,
                        "Origin" to refererUrl.trimEnd('/')
                    )
                )
                val expanded = unpackEval(pageResp.text)
                extractSubtitlesFromPlayerJs(expanded).forEach { (lbl, subU) ->
                    subtitleCallback.invoke(newSubtitleFile(lang = lbl, url = subU))
                }
                val mediaUrls = extractMediaUrlsFromText(expanded)
                var emitted = false
                for (mUrl in mediaUrls) {
                    if (emitStreamLink(label, mUrl, cleanUrl, seenStreams, subtitleCallback, callback)) {
                        emitted = true
                    }
                }
                if (emitted) return true
            } catch (_: Exception) {
            }
        }

        if (!seenStreams.add("ext:$cleanUrl")) return false
        return try {
            loadExtractor(cleanUrl, refererUrl, subtitleCallback, callback)
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split(":")
        val animeId = parts.getOrNull(0)?.trim()?.toIntOrNull()
            ?: extractAnimeId(data)
        val epNum = parts.getOrNull(1)?.trim()?.toIntOrNull()
            ?: Regex("[?&]ep=(\\d+)").find(data)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: 1

        var foundAny = false
        val seenStreams = HashSet<String>()
        val seenSubs = HashSet<String>()

        if (animeId != null && animeId > 0) {
            val reqHeaders = mapOf(
                "Accept" to "*/*",
                "Origin" to mainUrl,
                "Referer" to "$mainUrl/?watch=$animeId&ep=$epNum"
            )

            for (audio in audioModes) {
                for (providerName in providers) {
                    try {
                        val encodedProvider = URLEncoder.encode(providerName, "UTF-8")
                        val directUrl = "$apiBase/api/stream/direct?animeId=$animeId&episode=$epNum&provider=$encodedProvider&audio=$audio"
                        val resText = app.get(directUrl, headers = reqHeaders).text
                        val json = JSONObject(resText)
                        if (!json.optBoolean("success", false)) continue

                        val actualProvider = json.optString("provider").trim()
                            .takeIf { it.isNotEmpty() && it != "null" }
                            ?: providerName
                        val streamUrl = json.optString("streamUrl").trim()
                            .takeIf { it.isNotEmpty() && it != "null" }
                        val embedUrl = json.optString("embedUrl").trim()
                            .takeIf { it.isNotEmpty() && it != "null" }

                        val subArr = json.optJSONArray("subtitles")
                        if (subArr != null) {
                            for (i in 0 until subArr.length()) {
                                val subObj = subArr.optJSONObject(i) ?: continue
                                val subUrlCandidate = resolveSubtitleUrl(subObj.optString("url"))
                                    ?: resolveSubtitleUrl(subObj.optString("rawUrl"))
                                    ?: continue
                                if (seenSubs.add(subUrlCandidate)) {
                                    val decodedQueryUrl = Regex("[?&]url=([^&]+)")
                                        .find(subUrlCandidate)?.groupValues?.getOrNull(1)
                                        ?.let {
                                            try {
                                                URLDecoder.decode(it, "UTF-8")
                                            } catch (_: Exception) {
                                                null
                                            }
                                        }
                                    val finalSubUrl = if (!decodedQueryUrl.isNullOrBlank() && decodedQueryUrl.startsWith("http")) {
                                        decodedQueryUrl
                                    } else {
                                        subUrlCandidate
                                    }
                                    val langLabel = subObj.optString("label").trim()
                                        .takeIf { it.isNotEmpty() && it != "null" }
                                        ?: subObj.optString("language").trim()
                                            .takeIf { it.isNotEmpty() && it != "null" }
                                        ?: "Subtitles"
                                    subtitleCallback.invoke(
                                        newSubtitleFile(
                                            lang = "$langLabel (${audio.uppercase()})",
                                            url = finalSubUrl
                                        )
                                    )
                                }
                            }
                        }

                        val linkLabel = "$actualProvider (${audio.uppercase()})"
                        if (streamUrl != null) {
                            if (emitStreamLink(linkLabel, streamUrl, "$mainUrl/?watch=$animeId&ep=$epNum", seenStreams, subtitleCallback, callback)) {
                                foundAny = true
                            }
                        }
                        if (embedUrl != null) {
                            if (emitStreamLink(linkLabel, embedUrl, "$mainUrl/?watch=$animeId&ep=$epNum", seenStreams, subtitleCallback, callback)) {
                                foundAny = true
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }

        if (!foundAny && data.startsWith("http", ignoreCase = true)) {
            if (emitStreamLink(name, data, "$mainUrl/", seenStreams, subtitleCallback, callback)) {
                foundAny = true
            }
        }

        return foundAny
    }
}
