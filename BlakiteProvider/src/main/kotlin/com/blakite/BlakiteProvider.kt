package com.blakite

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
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

    private fun validUrl(raw: String?): String? {
        val t = cleanText(raw) ?: return null
        if (t.startsWith("https://") || t.startsWith("http://")) return t
        if (t.startsWith("//")) return "https:$t"
        return null
    }

    private fun decodeHtmlEntities(raw: String): String {
        return raw
            .replace("&amp;", "&")
            .replace("\\/", "/")
            .replace("\\u0026", "&")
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

    private fun detectQualityAndLabelFromUrl(url: String, fallbackLabel: String? = null): Pair<String, Int> {
        val lower = url.lowercase()
        return when {
            lower.contains(".oaa.tar") || lower.contains("240p") -> "240p" to Qualities.P240.value
            lower.contains(".baa.tar") || lower.contains("360p") -> "360p" to Qualities.P360.value
            lower.contains(".caa.tar") || lower.contains("480p") -> "480p" to Qualities.P480.value
            lower.contains(".gaa.tar") || lower.contains("720p") -> "720p" to Qualities.P720.value
            lower.contains(".haa.tar") || lower.contains("1080p") -> "1080p" to Qualities.P1080.value
            else -> {
                val lbl = cleanText(fallbackLabel) ?: "HLS"
                lbl to parseQualityFromLabel(lbl)
            }
        }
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
        val sb = StringBuilder("$mainUrl/2026/12/streaming.html?type=${entry.categoryType}&id=${entry.key}")
        if (seasonNum != null) sb.append("&s=$seasonNum")
        if (epNum != null) sb.append("&episode=$epNum")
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

    private fun extractQualityButtons(html: String): List<ExtractedStream> {
        val result = ArrayList<ExtractedStream>()
        var searchPos = 0
        while (searchPos < html.length) {
            val btnStart = html.indexOf("quality-btn", searchPos, ignoreCase = true)
            if (btnStart < 0)
