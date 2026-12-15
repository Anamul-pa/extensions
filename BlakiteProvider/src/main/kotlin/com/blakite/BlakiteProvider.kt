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
        val seasonsObj = item.optJSONObject("seasons
