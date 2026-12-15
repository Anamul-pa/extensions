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
        val categoryType: String, // "Movie", "Series", "Drama"
        val title: String,
        val poster: String?,
        val backdrop: String?,
        val synopsis: String?,
        val language: String,
        val status: String,
        val year: Int?,
        val ratingScore: Int?,
        val genres: List<String>,
        val tmdbId: String?,
        val movieRid: String?,
        val seasonsObj: JSONObject?,
        val sortTime: Long
    )

    private fun cleanText(raw: String?): String? {
        if (raw == null) return null
        val t = raw.trim()
        return if (t.isEmpty() || t.equals("null", ignoreCase = true)) null else t
    }

    private fun validUrl(raw: String?): String? {
        val t = cleanText(raw) ?: return null
        return when {
            t.startsWith("https://") || t.startsWith("http://") -> t
            t.startsWith("//") -> "https:$t"
            else -> null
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

    private fun parseAllEntries(rootData: JSONObject): List<MediaEntry> {
        val result = ArrayList<MediaEntry>()
        val groups = listOf(
            "movies" to "Movie",
            "series" to "Series",
            "dramas" to "Drama"
        )

        for ((objKey, typeName) in groups) {
            val mapObj = rootData.optJSONObject(objKey) ?: continue
            val keys = mapObj.keys()
            while (keys.hasNext()) {
                val itemKey = keys.next()
                val item = mapObj.optJSONObject(itemKey) ?: continue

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
                val synopsis = cleanText(tmdbObj?.optString("synopsis"))
                    ?: cleanText(tmdbObj?.optString("overview"))
                    ?: cleanText(item.optString("synopsis"))

                val relDate = cleanText(tmdbObj?.optString("releaseDate")) ?: ""
                val year = Regex("(\\d{4})").find(relDate)?.groupValues?.getOrNull(1)?.toIntOrNull()

                val ratingDouble = tmdbObj?.optString("rating")?.toDoubleOrNull()
                    ?: tmdbObj?.optString("vote_average")?.toDoubleOrNull()
                val ratingScore = ratingDouble?.let { (it * 10).toInt().coerceIn(0, 100) }

                val genresList = ArrayList<String>()
                val genresArr: JSONArray? = tmdbObj?.optJSONArray("genres")
                if (genresArr != null) {
                    for (i in 0 until genresArr.length()) {
                        val gRaw = cleanText(genresArr.optString(i)) ?: continue
                        gRaw.split("&").forEach { part ->
                            val g = part.trim()
                            if (g.isNotEmpty() && !genresList.contains(g)) {
                                genresList.add(g)
                            }
                        }
                    }
                }

                val tmdbId = cleanText(item.optString("tmdbId"))
                    ?: cleanText(tmdbObj?.optString("id"))
                val movieRid = cleanText(item.optString("rid"))
                val seasonsObj = item.optJSONObject("seasons")

                var sortTime = maxOf(
                    parseTimestamp(item.optString("updatedAt")),
                    parseTimestamp(item.optString("createdAt")),
                    parseTimestamp(relDate)
                )

                if (seasonsObj != null) {
                    val sKeys = seasonsObj.keys()
                    while (sKeys.hasNext()) {
                        val sObj = seasonsObj.optJSONObject(sKeys.next()) ?: continue
                        sortTime = maxOf(
                            sortTime,
                            parseTimestamp(sObj.optString("updatedAt")),
                            parseTimestamp(sObj.optString("createdAt"))
                        )
                    }
                }

                result.add(
                    MediaEntry(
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
                )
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
        return Regex("[?&]${Regex.escape(param)}=([^&]+)")
            .find(url)?.groupValues?.getOrNull(1)
    }

    override suspend fun load(url: String): LoadResponse? {
        val itemId = extractQueryParam(url, "id") ?: return null
        val itemType = extractQueryParam(url, "type")
        val all = fetchCatalog()
        val entry = all.firstOrNull {
            it.key == itemId && (itemType == null || it.categoryType.equals(itemType, ignoreCase = true))
        } ?: all.firstOrNull { it.key == itemId } ?: return null

        if (entry.categoryType == "Movie") {
            val epData = "${entry.key}:Movie:1:1"
            return newMovieLoadResponse(entry.title, url, TvType.Movie, epData) {
                posterUrl = entry.poster
                backgroundPosterUrl = entry.backdrop
                plot = entry.synopsis
                year = entry.year
                score = entry.ratingDouble?.let { Score.from10(it) }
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
            score = entry.ratingDouble?.let { Score.from10(it) }
            tags = entry.genres
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun extractStreamsFromHtml(html: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val unescaped = html.replace("\\/", "/").replace("\\u0026", "&")

        Regex("""https?://[^\s"'<>\\)]+\.m3u8[^\s"'<>\\)]*""", RegexOption.IGNORE_CASE)
            .findAll(unescaped)
            .forEach { out.add("HLS" to it.value.trimEnd(',', ';')) }

        Regex("""https?://[^\s"'<>\\)]+\.mp4[^\s"'<>\\)]*""", RegexOption.IGNORE_CASE)
            .findAll(unescaped)
            .forEach { out.add("MP4" to it.value.trimEnd(',', ';')) }

        Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(unescaped)
            .forEach { m ->
                val rawSrc = m.groupValues.getOrNull(1)?.trim()
                val fullSrc = validUrl(rawSrc) ?: if (rawSrc?.startsWith("/") == true) "$serverBase$rawSrc" else null
                if (fullSrc != null) out.add("Embed" to fullSrc)
            }

        return out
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
        val rid: String? = if (entry != null) {
            if (isMovie) {
                entry.movieRid
            } else {
                val sObj = entry.seasonsObj?.optJSONObject(seasonNum.toString())
                    ?: entry.seasonsObj?.optJSONObject(seasonNum.toString().padStart(2, '0'))
                sObj?.optJSONObject("rid")?.optString(epNum.toString())?.takeIf {
                    it.isNotEmpty() && !it.equals("null", ignoreCase = true)
                }
            }
        } else {
            null
        }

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

        if (candidates.isEmpty()) return false

        var foundAny = false
        val seenUrls = HashSet<String>()
        val watchRef = "$mainUrl/2026/12/streaming.html?type=$itemType&id=$itemKey&s=$seasonNum&episode=$epNum"

        for ((label, targetUrl) in candidates) {
            if (!seenUrls.add(targetUrl)) continue
            try {
                val resp = app.get(targetUrl, referer = watchRef)
                val extracted = extractStreamsFromHtml(resp.text)
                var directEmitted = false

                for ((kind, streamCandidate) in extracted) {
                    if (!seenUrls.add(streamCandidate)) continue
                    if (kind == "HLS" || kind == "MP4") {
                        val isM3u8 = streamCandidate.contains(".m3u8", ignoreCase = true)
                        callback.invoke(
                            newExtractorLink(
                                source = name,
                                name = "$label ($kind)",
                                url = streamCandidate,
                                type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            ) {
                                this.quality = Qualities.Unknown.value
                                this.referer = targetUrl
                                this.headers = mapOf(
                                    "Referer" to targetUrl,
                                    "Origin" to targetUrl.substringBefore("/", targetUrl)
                                )
                            }
                        )
                        directEmitted = true
                        foundAny = true
                    } else if (kind == "Embed") {
                        val subResp = app.get(streamCandidate, referer = targetUrl)
                        val nestedMedia = extractStreamsFromHtml(subResp.text)
                        for ((nKind, nUrl) in nestedMedia) {
                            if ((nKind == "HLS" || nKind == "MP4") && seenUrls.add(nUrl)) {
                                val isM3u8 = nUrl.contains(".m3u8", ignoreCase = true)
                                callback.invoke(
                                    newExtractorLink(
                                        source = name,
                                        name = "$label ($nKind)",
                                        url = nUrl,
                                        type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                                    ) {
                                        this.quality = Qualities.Unknown.value
                                        this.referer = streamCandidate
                                        this.headers = mapOf("Referer" to streamCandidate)
                                    }
                                )
                                directEmitted = true
                                foundAny = true
                            }
                        }
                        if (!directEmitted) {
                            val ok = loadExtractor(streamCandidate, targetUrl, subtitleCallback, callback)
                            if (ok) foundAny = true
                        }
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
