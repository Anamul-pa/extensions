package com.blakite

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

class BlakiteProvider : MainAPI() {
    override var mainUrl = "https://www.blakiteanime.buzz"
    override var name = "Blakite Anime"
    override val hasMainPage = true
    override var lang = "hi"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val apiUrl = "https://blakiteapi.xyz/api/getAllAnime.php"
    private val serverBase = "https://blakiteapi.xyz"
    private val primaryEmbedBase = "https://iframe985413457.blogspot.com/"
    private val rumbleCdnBase = "https://hugh.cdn.rumble.cloud/video"

    private val rumbleHeaders = mapOf(
        "Referer" to "https://rumble.com/",
        "Origin" to "https://rumble.com",
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    )

    override val mainPage = mainPageOf(
        "all" to "Recently Updated",
        "ongoing" to "Ongoing Anime",
        "movies" to "Movies Collection",
        "series" to "Anime Series",
        "dramas" to "Drama & Live Action"
    )

    private data class MediaEntry(
        val key: String,
        val categoryType: String,
        val title: String,
        val poster: String?,
        val backdrop: String?,
        val synopsis: String?,
        val language: String,
        val status: String,
        val year: Int?,
        val ratingScore: Double?,
        val genres: List<String>,
        val tmdbId: String?,
        val movieRid: String?,
        val seasonsObj: JSONObject?,
        val sortTime: Long
    )

    private data class ExtractedStream(
        val label: String,
        val url: String,
        val isM3u8: Boolean,
        val qualityInt: Int
    )

    private fun cleanText(raw: String?): String? {
        if (raw == null) return null
        val t = raw.trim()
        if (t.isEmpty() || t.equals("null", ignoreCase = true)) return null
        return t
    }

    private fun isBrokenOrTemplateUrl(url: String): Boolean {
        return url.contains("$") ||
            url.contains("`") ||
            url.contains("%7B", ignoreCase = true) ||
            url.contains("%7D", ignoreCase = true) ||
            url.contains("%60", ignoreCase = true) ||
            url.contains("{") ||
            url.contains("}")
    }

    private fun hasValidRumbleRangeIfNeeded(url: String): Boolean {
        if (!url.contains("rumble.cloud", ignoreCase = true)) return true
        if (!url.contains("chunklist.m3u8", ignoreCase = true)) return true
        val match = Regex("[?&]r_range=([0-9]+-[0-9]+)").find(url) ?: return false
        val parts = match.groupValues[1].split("-")
        if (parts.size != 2) return false
        val start = parts[0].toLongOrNull() ?: return false
        val end = parts[1].toLongOrNull() ?: return false
        return end > start
    }

    private fun validUrl(raw: String?): String? {
        val t = cleanText(raw) ?: return null
        if (isBrokenOrTemplateUrl(t)) return null
        if (!hasValidRumbleRangeIfNeeded(t)) return null
        if (t.startsWith("https://") || t.startsWith("http://")) return t
        if (t.startsWith("//")) return "https:$t"
        return null
    }

    private fun decodeEscapes(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\n", "\n")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
    }

    private fun parseQualityFromLabel(label: String): Int {
        val digits = label.filter { it.isDigit() }.toIntOrNull() ?: return Qualities.Unknown.value
        return when (digits) {
            240 -> Qualities.P240.value
            360 -> Qualities.P360.value
            480 -> Qualities.P480.value
            720 -> Qualities.P720.value
            1080 -> Qualities.P1080.value
            else -> digits
        }
    }

    private fun qualityToTarSuffix(qualityLabel: String): String? {
        return when (qualityLabel.filter { it.isDigit() }) {
            "240" -> "oaa"
            "360" -> "baa"
            "480" -> "caa"
            "720" -> "gaa"
            "1080" -> "haa"
            else -> null
        }
    }

    private fun detectQualityAndLabelFromUrl(url: String, fallbackLabel: String? = null): Pair<String, Int> {
        val lower = url.lowercase()
        if (lower.contains(".oaa.tar") || lower.contains("240p")) return "240p" to Qualities.P240.value
        if (lower.contains(".baa.tar") || lower.contains("360p")) return "360p" to Qualities.P360.value
        if (lower.contains(".caa.tar") || lower.contains("480p")) return "480p" to Qualities.P480.value
        if (lower.contains(".gaa.tar") || lower.contains("720p")) return "720p" to Qualities.P720.value
        if (lower.contains(".haa.tar") || lower.contains("1080p")) return "1080p" to Qualities.P1080.value
        val lbl = cleanText(fallbackLabel) ?: "HLS"
        return lbl to parseQualityFromLabel(lbl)
    }

    private fun parseTimestamp(raw: String?): Long {
        val t = cleanText(raw) ?: return 0L
        return try {
            java.time.Instant.parse(t).toEpochMilli()
        } catch (_: Exception) {
            try {
                java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli()
            } catch (_: Exception) {
                0L
            }
        }
    }

    private fun extractFourDigitYear(dateStr: String): Int? {
        val digits = dateStr.filter { it.isDigit() }
        if (digits.length < 4) return null
        return digits.take(4).toIntOrNull()
    }

    private fun parseGenres(tmdbObj: JSONObject?): List<String> {
        val genresList = ArrayList<String>()
        val genresArr: JSONArray? = tmdbObj?.optJSONArray("genres")
        if (genresArr != null) {
            for (i in 0 until genresArr.length()) {
                val gRaw = cleanText(genresArr.optString(i)) ?: continue
                val parts = gRaw.split("&")
                for (part in parts) {
                    val g = part.trim()
                    if (g.isNotEmpty() && !genresList.contains(g)) {
                        genresList.add(g)
                    }
                }
            }
        }
        return genresList
    }

    private fun computeSortTime(item: JSONObject, seasonsObj: JSONObject?, relDate: String): Long {
        var best = maxOf(
            parseTimestamp(item.optString("updatedAt")),
            parseTimestamp(item.optString("createdAt")),
            parseTimestamp(relDate)
        )
        if (seasonsObj != null) {
            val sKeys = seasonsObj.keys()
            while (sKeys.hasNext()) {
                val sObj = seasonsObj.optJSONObject(sKeys.next()) ?: continue
                best = maxOf(
                    best,
                    parseTimestamp(sObj.optString("updatedAt")),
                    parseTimestamp(sObj.optString("createdAt"))
                )
            }
        }
        return best
    }

    private fun parseSingleEntry(itemKey: String, item: JSONObject, typeName: String): MediaEntry {
        val title = cleanText(item.optString("title")) ?: "Unknown"
        val langStr = cleanText(item.optString("language")) ?: "Sub/Dub"
        val statusStr = cleanText(item.optString("status"))
            ?: if (typeName == "Movie") "Released" else "Ongoing"

        val imgObj = item.optJSONObject("IMAGES")
        val poster = validUrl(imgObj?.optString("poster"))
            ?: validUrl(imgObj?.optString("thumbnail"))
            ?: validUrl(imgObj?.optString("backdrop"))
        val backdrop = validUrl(imgObj?.optString("backdrop")) ?: poster

        val tmdbObj = item.optJSONObject("TMDB_DATA")
        val s1 = cleanText(tmdbObj?.optString("synopsis"))
        val s2 = cleanText(tmdbObj?.optString("overview"))
        val s3 = cleanText(item.optString("synopsis"))
        val synopsis = s1 ?: s2 ?: s3

        val relDate = cleanText(tmdbObj?.optString("releaseDate")) ?: ""
        val year = extractFourDigitYear(relDate)

        val r1 = tmdbObj?.optString("rating")?.toDoubleOrNull()
        val r2 = tmdbObj?.optString("vote_average")?.toDoubleOrNull()
        val ratingScore = r1 ?: r2

        val genresList = parseGenres(tmdbObj)
        val tmdbId = cleanText(item.optString("tmdbId")) ?: cleanText(tmdbObj?.optString("id"))
        val movieRid = cleanText(item.optString("rid"))
        val seasonsObj = item.optJSONObject("seasons")
        val sortTime = computeSortTime(item, seasonsObj, relDate)

        return MediaEntry(
            key = itemKey,
            categoryType = typeName,
            title = title,
            poster = poster,
            backdrop = backdrop,
            synopsis = synopsis,
            language = langStr,
            status = statusStr,
            year = year,
            ratingScore = ratingScore,
            genres = genresList,
            tmdbId = tmdbId,
            movieRid = movieRid,
            seasonsObj = seasonsObj,
            sortTime = sortTime
        )
    }

    private fun parseAllEntries(rootData: JSONObject): List<MediaEntry> {
        val result = ArrayList<MediaEntry>()
        val groups = listOf(
            "movies" to "Movie",
            "series" to "Series",
            "dramas" to "Drama"
        )

        for (pair in groups) {
            val objKey = pair.first
            val typeName = pair.second
            val mapObj = rootData.optJSONObject(objKey) ?: continue
            val keys = mapObj.keys()
            while (keys.hasNext()) {
                val itemKey = keys.next()
                val item = mapObj.optJSONObject(itemKey) ?: continue
                result.add(parseSingleEntry(itemKey, item, typeName))
            }
        }

        return result.sortedByDescending { it.sortTime }
    }

    private fun buildWatchUrl(entry: MediaEntry, seasonNum: Int? = null, epNum: Int? = null): String {
        val sb = StringBuilder()
        sb.append(mainUrl)
        sb.append("/2026/12/streaming.html?type=")
        sb.append(entry.categoryType)
        sb.append("&id=")
        sb.append(entry.key)
        if (seasonNum != null) {
            sb.append("&s=")
            sb.append(seasonNum)
        }
        if (epNum != null) {
            sb.append("&episode=")
            sb.append(epNum)
        }
        return sb.toString()
    }

    private fun toSearchResponse(entry: MediaEntry): SearchResponse {
        val watchUrl = buildWatchUrl(entry)
        val displayName = "${entry.title} [${entry.language}]"
        return when (entry.categoryType) {
            "Movie" -> newMovieSearchResponse(displayName, watchUrl, TvType.Movie) {
                posterUrl = entry.poster
            }
            "Drama" -> newTvSeriesSearchResponse(displayName, watchUrl, TvType.TvSeries) {
                posterUrl = entry.poster
            }
            else -> newAnimeSearchResponse(displayName, watchUrl, TvType.Anime) {
                posterUrl = entry.poster
            }
        }
    }

    private suspend fun fetchCatalog(): List<MediaEntry> {
        val respText = app.get(apiUrl, referer = "$mainUrl/").text
        val root = JSONObject(respText)
        if (!root.optBoolean("success", false)) return emptyList()
        val dataObj = root.optJSONObject("data") ?: return emptyList()
        return parseAllEntries(dataObj)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val all = fetchCatalog()
        val filtered = when (request.data) {
            "ongoing" -> all.filter { it.status.equals("Ongoing", ignoreCase = true) }
            "movies" -> all.filter { it.categoryType == "Movie" }
            "series" -> all.filter { it.categoryType == "Series" }
            "dramas" -> all.filter { it.categoryType == "Drama" }
            else -> all
        }

        val perPage = 24
        val fromIdx = ((page - 1) * perPage).coerceAtLeast(0)
        if (fromIdx >= filtered.size) {
            return newHomePageResponse(request.name, emptyList(), false)
        }
        val toIdx = (fromIdx + perPage).coerceAtMost(filtered.size)
        val pageItems = filtered.subList(fromIdx, toIdx).map { toSearchResponse(it) }
        val hasNext = toIdx < filtered.size

        return newHomePageResponse(request.name, pageItems, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val all = fetchCatalog()
        return all.filter { entry ->
            entry.title.lowercase().contains(q) ||
                entry.language.lowercase().contains(q) ||
                entry.genres.any { it.lowercase().contains(q) }
        }.map { toSearchResponse(it) }
    }

    private fun extractQueryParam(url: String, param: String): String? {
        val qIndex = url.indexOf('?')
        if (qIndex < 0) return null
        val queryStr = url.substring(qIndex + 1)
        val pairs = queryStr.split("&")
        for (p in pairs) {
            val eqIdx = p.indexOf('=')
            if (eqIdx > 0) {
                val k = p.substring(0, eqIdx)
                if (k == param) {
                    return p.substring(eqIdx + 1)
                }
            }
        }
        return null
    }

    override suspend fun load(url: String): LoadResponse? {
        val itemId = extractQueryParam(url, "id") ?: return null
        val itemType = extractQueryParam(url, "type")
        val all = fetchCatalog()
        val entry = all.firstOrNull {
            it.key == itemId && (itemType == null || it.categoryType.equals(itemType, ignoreCase = true))
        } ?: all.firstOrNull { it.key == itemId } ?: return null

        val rScore = entry.ratingScore

        if (entry.categoryType == "Movie") {
            val epData = "${entry.key}:Movie:1:1"
            return newMovieLoadResponse(entry.title, url, TvType.Movie, epData) {
                posterUrl = entry.poster
                backgroundPosterUrl = entry.backdrop
                plot = entry.synopsis
                year = entry.year
                if (rScore != null) {
                    score = Score.from10(rScore)
                }
                tags = entry.genres
            }
        }

        val episodes = ArrayList<Episode>()
        val seasonsObj = entry.seasonsObj
        if (seasonsObj != null && seasonsObj.length() > 0) {
            val sKeys = ArrayList<String>()
            val iter = seasonsObj.keys()
            while (iter.hasNext()) sKeys.add(iter.next())
            sKeys.sortBy { it.toIntOrNull() ?: Int.MAX_VALUE }

            for (sKey in sKeys) {
                val sObj = seasonsObj.optJSONObject(sKey) ?: continue
                val sNum = sObj.optInt("seasonNumber", sKey.toIntOrNull() ?: 1)
                val totalEps = sObj.optInt("totalEpisodes", 0)
                val ridMap = sObj.optJSONObject("rid")

                val epNumbers = LinkedHashSet<Int>()
                if (totalEps > 0) {
                    for (e in 1..totalEps) epNumbers.add(e)
                }
                if (ridMap != null) {
                    val rKeys = ridMap.keys()
                    while (rKeys.hasNext()) {
                        rKeys.next().toIntOrNull()?.let { epNumbers.add(it) }
                    }
                }
                if (epNumbers.isEmpty()) epNumbers.add(1)

                for (epNum in epNumbers.sorted()) {
                    episodes.add(
                        newEpisode("${entry.key}:${entry.categoryType}:$sNum:$epNum") {
                            name = "Episode $epNum"
                            season = sNum
                            episode = epNum
                            posterUrl = entry.poster
                        }
                    )
                }
            }
        }

        if (episodes.isEmpty()) {
            episodes.add(
                newEpisode("${entry.key}:${entry.categoryType}:1:1") {
                    name = "Episode 1"
                    season = 1
                    episode = 1
                    posterUrl = entry.poster
                }
            )
        }

        val loadTvType = if (entry.categoryType == "Drama") TvType.TvSeries else TvType.Anime
        return newAnimeLoadResponse(entry.title, url, loadTvType) {
            posterUrl = entry.poster
            backgroundPosterUrl = entry.backdrop
            plot = entry.synopsis
            year = entry.year
            if (rScore != null) {
                score = Score.from10(rScore)
            }
            tags = entry.genres
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun extractAttr(htmlSnippet: String, attrName: String): String? {
        val target = "$attrName="
        val idx = htmlSnippet.indexOf(target, ignoreCase = true)
        if (idx < 0) return null
        val after = htmlSnippet.substring(idx + target.length).trimStart()
        if (after.isEmpty()) return null
        val quote = after[0]
        if (quote != '"' && quote != '\'') return null
        val endQuote = after.indexOf(quote, 1)
        if (endQuote <= 1) return null
        return after.substring(1, endQuote)
    }

    private fun extractInnerText(htmlSnippet: String, className: String): String? {
        val clsIdx = htmlSnippet.indexOf(className, ignoreCase = true)
        if (clsIdx < 0) return null
        val gtIdx = htmlSnippet.indexOf('>', clsIdx)
        if (gtIdx < 0) return null
        val ltIdx = htmlSnippet.indexOf('<', gtIdx + 1)
        if (ltIdx <= gtIdx + 1) return null
        return htmlSnippet.substring(gtIdx + 1, ltIdx)
    }

    private fun sanitizeDataId(rawId: String?): String? {
        val cleaned = cleanText(rawId) ?: return null
        if (isBrokenOrTemplateUrl(cleaned)) return null
        val decoded = try {
            URLDecoder.decode(cleaned, "UTF-8")
        } catch (_: Exception) {
            cleaned
        }
        val trimmed = decoded.trim().trim('/')
        if (trimmed.isEmpty() || isBrokenOrTemplateUrl(trimmed)) return null
        return trimmed
    }

    private fun extractDataId(decodedText: String): String? {
        val jsonMatch = Regex("\"dataId\"\\s*:\\s*\"([^\"]+)\"").find(decodedText)
        if (jsonMatch != null) {
            sanitizeDataId(jsonMatch.groupValues[1])?.let { return it }
        }
        val queryMatch = Regex("[?&]did=([^&\"'\\s]+)").find(decodedText)
        if (queryMatch != null) {
            sanitizeDataId(queryMatch.groupValues[1])?.let { return it }
        }
        val cdnMatch = Regex("rumble\\.cloud/video/([^?\"'\\s]+?)\\.(?:oaa|baa|caa|gaa|haa)\\.tar").find(decodedText)
        if (cdnMatch != null) {
            sanitizeDataId(cdnMatch.groupValues[1])?.let { return it }
        }
        return null
    }

    private fun buildRumbleChunklistStreams(decodedText: String): List<ExtractedStream> {
        val dataId = extractDataId(decodedText) ?: return emptyList()
        val streams = ArrayList<ExtractedStream>()

        val rangesMatch = Regex("\"ranges\"\\s*:\\s*\"([^\"]+)\"").find(decodedText)
        val rangesRaw = rangesMatch?.groupValues?.getOrNull(1)
            ?: extractQueryParam(decodedText, "ranges")?.let {
                try {
                    URLDecoder.decode(it, "UTF-8")
                } catch (_: Exception) {
                    it
                }
            }

        if (!rangesRaw.isNullOrBlank()) {
            val lines = rangesRaw.split('\n', '\r')
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val m = Regex("([0-9]+-[0-9]+)\\s*\\(([^)]+)\\)").find(trimmed) ?: continue
                val rangeVal = m.groupValues[1].trim()
                val qRaw = m.groupValues[2].trim()
                val suffix = qualityToTarSuffix(qRaw) ?: continue
                val (qLabel, qInt) = detectQualityAndLabelFromUrl(qRaw, qRaw)
                val encRange = URLEncoder.encode(rangeVal, "UTF-8")
                val url = "$rumbleCdnBase/$dataId.$suffix.tar?r_file=chunklist.m3u8&r_type=application%2Fvnd.apple.mpegurl&r_range=$encRange"
                validUrl(url)?.let {
                    streams.add(ExtractedStream(qLabel, it, true, qInt))
                }
            }
        }

        // r_range chara broken link jate emit na hoy tai fallback loop remove kora hoyeche
        return streams
    }

    private fun extractQualityButtons(html: String): List<ExtractedStream> {
        val result = ArrayList<ExtractedStream>()
        var searchPos = 0
        while (searchPos < html.length) {
            val btnStart = html.indexOf("quality-btn", searchPos, ignoreCase = true)
            if (btnStart < 0) break
            val divOpen = html.lastIndexOf('<', btnStart).coerceAtLeast(0)
            val divClose = html.indexOf("</div>", btnStart, ignoreCase = true)
            if (divClose < 0) break
            val block = html.substring(divOpen, divClose + 6)

            val dataUrlAttr = extractAttr(block, "data-url")
                ?: extractAttr(block, "data-src")
                ?: extractAttr(block, "data-link")
            val decodedUrl = dataUrlAttr?.let { decodeEscapes(it).trim() }
            val validStreamUrl = validUrl(decodedUrl)

            if (validStreamUrl != null) {
                val rawLabel = extractInnerText(block, "quality-label")?.trim()
                    ?: extractAttr(block, "data-filename")?.substringAfter('[')?.substringBefore(']')
                val (qLabel, qInt) = detectQualityAndLabelFromUrl(validStreamUrl, rawLabel)
                val lowerBlock = block.lowercase()
                val isHls = validStreamUrl.contains(".m3u8", ignoreCase = true) ||
                    validStreamUrl.contains("chunklist", ignoreCase = true) ||
                    lowerBlock.contains("m3u8") ||
                    lowerBlock.contains("mpegurl")
                result.add(
                    ExtractedStream(
                        label = qLabel,
                        url = validStreamUrl,
                        isM3u8 = isHls,
                        qualityInt = qInt
                    )
                )
            }
            searchPos = divClose + 6
        }
        return result
    }

    private fun extractUrlTokens(text: String, marker: String): List<String> {
        val found = ArrayList<String>()
        val normalized = decodeEscapes(text)
        val lowerMarker = marker.lowercase()
        var idx = 0
        while (idx < normalized.length) {
            val foundIdx = normalized.lowercase().indexOf(lowerMarker, idx)
            if (foundIdx < 0) break
            var start = foundIdx
            while (start > 0) {
                val prev4 = if (start >= 4) normalized.substring(start - 4, start) else ""
                val prev5 = if (start >= 5) normalized.substring(start - 5, start) else ""
                if (prev4 == "http" || prev5 == "https") {
                    start = if (prev5 == "https") start - 5 else start - 4
                    break
                }
                start--
            }
            if (start >= 0 && (normalized.startsWith("http://", start) || normalized.startsWith("https://", start))) {
                var end = foundIdx + marker.length
                while (end < normalized.length) {
                    val ch = normalized[end]
                    if (ch.isWhitespace() || ch == '"' || ch == '\'' || ch == '<' || ch == '>' || ch == ')' || ch == '\\') {
                        break
                    }
                    end++
                }
                val candidate = normalized.substring(start, end).trimEnd(',', ';')
                val safeCandidate = validUrl(candidate)
                if (safeCandidate != null && !found.contains(safeCandidate)) {
                    found.add(safeCandidate)
                }
            }
            idx = foundIdx + marker.length
        }
        return found
    }

    private fun extractIframeSrcs(html: String): List<String> {
        val found = ArrayList<String>()
        val normalized = decodeEscapes(html)
        var pos = 0
        while (pos < normalized.length) {
            val iframeIdx = normalized.lowercase().indexOf("<iframe", pos)
            if (iframeIdx < 0) break
            val tagEnd = normalized.indexOf('>', iframeIdx)
            if (tagEnd < 0) break
            val tagStr = normalized.substring(iframeIdx, tagEnd + 1)
            val rawSrc = (extractAttr(tagStr, "src") ?: extractAttr(tagStr, "data-src"))?.trim()
            val fullSrc = validUrl(rawSrc)
                ?: if (rawSrc?.startsWith("/") == true) validUrl("$serverBase$rawSrc") else null
            if (fullSrc != null && !found.contains(fullSrc)) {
                found.add(fullSrc)
            }
            pos = tagEnd + 1
        }
        return found
    }

    private fun resolveRid(entry: MediaEntry?, isMovie: Boolean, seasonNum: Int, epNum: Int): String? {
        if (entry == null) return null
        if (isMovie) return entry.movieRid
        val sObj = entry.seasonsObj?.optJSONObject(seasonNum.toString())
            ?: entry.seasonsObj?.optJSONObject(seasonNum.toString().padStart(2, '0'))
        val rawRid = sObj?.optJSONObject("rid")?.optString(epNum.toString())
        return cleanText(rawRid)
    }

    private fun toSlug(title: String, isMovie: Boolean, seasonNum: Int, epNum: Int): String {
        val baseSlug = title.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        return if (isMovie) {
            baseSlug
        } else {
            val sStr = seasonNum.toString().padStart(2, '0')
            val eStr = epNum.toString().padStart(2, '0')
            "$baseSlug-s${sStr}-e${eStr}"
        }
    }

    private fun collectDownloadPhpUrls(
        entry: MediaEntry?,
        itemKey: String,
        isMovie: Boolean,
        seasonNum: Int,
        epNum: Int,
        tmdbId: String?
    ): List<String> {
        val urls = ArrayList<String>()
        val titleSlug = entry?.let { toSlug(it.title, isMovie, seasonNum, epNum) }
        val encKey = URLEncoder.encode(itemKey, "UTF-8")

        if (titleSlug != null && titleSlug.isNotEmpty()) {
            val encSlug = URLEncoder.encode(titleSlug, "UTF-8")
            urls.add("$serverBase/download.php?slug=$encSlug")
        }
        if (!tmdbId.isNullOrBlank()) {
            val encTmdb = URLEncoder.encode(tmdbId, "UTF-8")
            if (isMovie) {
                urls.add("$serverBase/download.php?tmdbId=$encTmdb")
                urls.add("$serverBase/download/$encTmdb")
            } else {
                val encEp = URLEncoder.encode("$seasonNum-$epNum", "UTF-8")
                urls.add("$serverBase/download.php?tmdbId=$encTmdb&ep=$encEp")
                urls.add("$serverBase/download/$encTmdb/$encEp")
            }
        }
        if (isMovie) {
            urls.add("$serverBase/download.php?id=$encKey")
            urls.add("$serverBase/download/$encKey")
        } else {
            val encEp = URLEncoder.encode("$seasonNum-$epNum", "UTF-8")
            urls.add("$serverBase/download.php?id=$encKey&ep=$encEp")
            urls.add("$serverBase/download/$encKey/$encEp")
        }
        return urls
    }

    private fun collectPlayerCandidates(
        isMovie: Boolean,
        seasonNum: Int,
        epNum: Int,
        tmdbId: String?,
        rid: String?
    ): List<Pair<String, String>> {
        val candidates = ArrayList<Pair<String, String>>()
        if (!rid.isNullOrBlank()) {
            val encRid = URLEncoder.encode(rid, "UTF-8")
            candidates.add("Prime" to "$serverBase/Player/p1.php?rid=$encRid")
            candidates.add("Ultra" to "$serverBase/Player/p2.php?rid=$encRid")
            candidates.add("Max" to "$serverBase/Player/p3.php?rid=$encRid")
        }
        if (!tmdbId.isNullOrBlank()) {
            val encTmdb = URLEncoder.encode(tmdbId, "UTF-8")
            if (isMovie) {
                candidates.add("Primary" to "${primaryEmbedBase}?tmdbId=$encTmdb")
                candidates.add("Blakite Embed" to "$serverBase/embed/$encTmdb")
            } else {
                val encEp = URLEncoder.encode("$seasonNum-$epNum", "UTF-8")
                candidates.add("Primary" to "${primaryEmbedBase}?tmdbId=$encTmdb&id=$encEp")
                candidates.add("Blakite Embed" to "$serverBase/embed/$encTmdb/$encEp")
            }
        }
        return candidates
    }

    private fun originOf(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return serverBase
        val hostStart = schemeEnd + 3
        val slashIdx = url.indexOf('/', hostStart)
        return if (slashIdx > hostStart) url.substring(0, slashIdx) else url
    }

    private suspend fun emitStream(
        streamUrl: String,
        displayName: String,
        qualityVal: Int,
        isHls: Boolean,
        fallbackReferer: String,
        seenUrls: HashSet<String>,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val safeUrl = validUrl(streamUrl) ?: return false
        if (!seenUrls.add(safeUrl)) return false
        val isRumble = safeUrl.contains("rumble.cloud", ignoreCase = true)
        callback.invoke(
            newExtractorLink(
                source = name,
                name = displayName,
                url = safeUrl,
                type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.quality = qualityVal
                this.referer = if (isRumble) "https://rumble.com/" else fallbackReferer
                this.headers = if (isRumble) {
                    rumbleHeaders
                } else {
                    mapOf(
                        "Referer" to fallbackReferer,
                        "Origin" to originOf(fallbackReferer)
                    )
                }
            }
        )
        return true
    }

    private suspend fun processPayload(
        sourceUrl: String,
        rawPayload: String,
        seenUrls: HashSet<String>,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val decoded = decodeEscapes(rawPayload)
        var emitted = false

        for (qs in extractQualityButtons(decoded)) {
            if (emitStream(
                    streamUrl = qs.url,
                    displayName = "$name - ${qs.label}",
                    qualityVal = qs.qualityInt,
                    isHls = qs.isM3u8,
                    fallbackReferer = sourceUrl,
                    seenUrls = seenUrls,
                    callback = callback
                )
            ) {
                emitted = true
            }
        }

        for (rs in buildRumbleChunklistStreams(decoded)) {
            if (emitStream(
                    streamUrl = rs.url,
                    displayName = "$name - ${rs.label}",
                    qualityVal = rs.qualityInt,
                    isHls = true,
                    fallbackReferer = sourceUrl,
                    seenUrls = seenUrls,
                    callback = callback
                )
            ) {
                emitted = true
            }
        }

        val hlsTokens = (extractUrlTokens(decoded, "chunklist.m3u8") + extractUrlTokens(decoded, ".m3u8")).distinct()
        for (mUrl in hlsTokens) {
            val (qLabel, qInt) = detectQualityAndLabelFromUrl(mUrl)
            if (emitStream(
                    streamUrl = mUrl,
                    displayName = "$name ($qLabel)",
                    qualityVal = qInt,
                    isHls = true,
                    fallbackReferer = sourceUrl,
                    seenUrls = seenUrls,
                    callback = callback
                )
            ) {
                emitted = true
            }
        }

        for (mp4Url in extractUrlTokens(decoded, ".mp4")) {
            if (emitStream(
                    streamUrl = mp4Url,
                    displayName = "$name (MP4)",
                    qualityVal = Qualities.Unknown.value,
                    isHls = false,
                    fallbackReferer = sourceUrl,
                    seenUrls = seenUrls,
                    callback = callback
                )
            ) {
                emitted = true
            }
        }

        return emitted
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split(":")
        val itemKey = parts.getOrNull(0)?.trim() ?: return false
        val itemType = parts.getOrNull(1)?.trim() ?: "Series"
        val seasonNum = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: 1
        val epNum = parts.getOrNull(3)?.trim()?.toIntOrNull() ?: 1
        val isMovie = itemType.equals("Movie", ignoreCase = true)

        val all = try {
            fetchCatalog()
        } catch (_: Exception) {
            emptyList()
        }
        val entry = all.firstOrNull { it.key == itemKey }
        val tmdbId = entry?.tmdbId
        val rid = resolveRid(entry, isMovie, seasonNum, epNum)

        var foundAny = false
        val seenUrls = HashSet<String>()
        val watchRef = "$mainUrl/2026/12/streaming.html?type=$itemType&id=$itemKey&s=$seasonNum&episode=$epNum"

        val downloadUrls = collectDownloadPhpUrls(entry, itemKey, isMovie, seasonNum, epNum, tmdbId)
        for (dlPageUrl in downloadUrls) {
            if (!seenUrls.add(dlPageUrl)) continue
            try {
                val dlHtml = app.get(dlPageUrl, referer = watchRef).text
                if (processPayload(dlPageUrl, dlHtml, seenUrls, callback)) {
                    foundAny = true
                }
            } catch (_: Exception) {
            }
        }

        val candidates = collectPlayerCandidates(isMovie, seasonNum, epNum, tmdbId, rid)
        for (cand in candidates) {
            val label = cand.first
            val targetUrl = cand.second
            if (!seenUrls.add(targetUrl)) continue
            try {
                val resp = app.get(targetUrl, referer = watchRef)
                val htmlText = resp.text
                var directEmitted = false

                if (processPayload(targetUrl, htmlText, seenUrls, callback)) {
                    directEmitted = true
                    foundAny = true
                }

                for (nestedDl in extractUrlTokens(htmlText, "download.php")) {
                    if (!seenUrls.add(nestedDl)) continue
                    try {
                        val nestedHtml = app.get(nestedDl, referer = targetUrl).text
                        if (processPayload(nestedDl, nestedHtml, seenUrls, callback)) {
                            directEmitted = true
                            foundAny = true
                        }
                    } catch (_: Exception) {
                    }
                }

                for (iframeUrl in extractIframeSrcs(htmlText)) {
                    if (!seenUrls.add(iframeUrl)) continue
                    val ok = loadExtractor(iframeUrl, targetUrl, subtitleCallback, callback)
                    if (ok) {
                        directEmitted = true
                        foundAny = true
                    }
                }

                if (!directEmitted) {
                    val ok = loadExtractor(targetUrl, watchRef, subtitleCallback, callback)
                    if (ok) foundAny = true
                }
            } catch (_: Exception) {
            }
        }

        return foundAny
    }
}
