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
        val ratingDouble: Double?,
        val genres: List<String>,
        val tmdbId: String?,
        val movieRid: String?,
        val seasonsObj: JSONObject?,
        val sortTime: Long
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
                val year = extractFourDigitYear(relDate)

                val ratingDouble = tmdbObj?.optString("rating")?.toDoubleOrNull()
                    ?: tmdbObj?.optString("vote_average")?.toDoubleOrNull()

                val genresList = parseGenres(tmdbObj)
                val tmdbId = cleanText(item.optString("tmdbId"))
                    ?: cleanText(tmdbObj?.optString("id"))
                val movieRid = cleanText(item.optString("rid"))
                val seasonsObj = item.optJSONObject("seasons")
                val sortTime = computeSortTime(item, seasonsObj, relDate)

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
                        ratingDouble = ratingDouble,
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
        val
