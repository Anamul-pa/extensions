package com.internetarchive

import android.net.Uri
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class InternetArchiveProvider : MainAPI() {
    override var mainUrl = "https://archive.org"
    override var name = "Internet Archive"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie)

    private val searchFields = listOf(
        "identifier", "title", "description", "year", "licenseurl"
    )

    // Only list items whose uploader-supplied metadata declares a permissive
    // license suitable for redistribution. This is a filter, not a legal
    // guarantee: users should verify the item page and license before use.
    private fun isAllowedLicense(license: String?): Boolean {
        val value = license?.lowercase()?.trim().orEmpty()
        if (value.isBlank()) return false
        if (value.contains("by-nc") || value.contains("by-nd")) return false

        return value.contains("publicdomain") ||
            value.contains("/zero/") ||
            value.contains("/licenses/by/") ||
            value.contains("/licenses/by-sa/")
    }

    private fun encoded(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun lucenePhrase(value: String): String =
        value.trim().replace("\\", "\\\\").replace("\"", "\\\"")

    private fun searchUrl(query: String, page: Int): String {
        val fields = searchFields.joinToString("&") { "fl[]=$it" }
        return "$mainUrl/advancedsearch.php?q=${encoded(query)}&$fields" +
            "&rows=50&page=$page&output=json"
    }

    private fun parseDocs(raw: String): List<JSONObject> {
        val response = JSONObject(raw)
        val docs = response.optJSONObject("response")
            ?.optJSONArray("docs") ?: return emptyList()

        return (0 until docs.length()).mapNotNull { docs.optJSONObject(it) }
    }

    private fun JSONObject.toSearchResponse(): SearchResponse? {
        val identifier = optString("identifier").takeIf {
            it.isNotBlank() && it != "null"
        } ?: return null
        val title = optString("title").takeIf {
            it.isNotBlank() && it != "null"
        } ?: identifier
        val license = optString("licenseurl")
        if (!isAllowedLicense(license)) return null

        return newMovieSearchResponse(
            title,
            "$mainUrl/details/$identifier",
            TvType.Movie
        ) {
            this.posterUrl = "$mainUrl/services/img/$identifier"
        }
    }

    override val mainPage = mainPageOf(
        "mediatype:movies" to "Licensed Movies",
        "mediatype:movies AND subject:animation" to "Animation"
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val raw = app.get(searchUrl(request.data, page)).text
        val items = parseDocs(raw).mapNotNull { it.toSearchResponse() }

        return newHomePageResponse(
            request.name,
            items,
            hasNext = items.isNotEmpty() && items.size >= 20
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val phrase = lucenePhrase(query)
        val luceneQuery =
            "mediatype:movies AND (title:\"$phrase\" OR description:\"$phrase\")"
        val raw = app.get(searchUrl(luceneQuery, 1)).text
        return parseDocs(raw).mapNotNull { it.toSearchResponse() }
    }

    private suspend fun getItemMetadata(identifier: String): JSONObject? {
        val response = app.get("$mainUrl/metadata/$identifier").text
        return try {
            JSONObject(response)
        } catch (_: Exception) {
            null
        }
    }

    private fun JSONObject.itemLicense(): String {
        val metadata = optJSONObject("metadata") ?: return ""
        return metadata.optString("licenseurl").takeIf {
            it.isNotBlank() && it != "null"
        } ?: metadata.optString("license")
    }

    override suspend fun load(url: String): LoadResponse? {
        val identifier = url.substringBefore("?").trimEnd('/')
            .substringAfterLast("/")
            .takeIf { it.isNotBlank() } ?: return null

        val item = getItemMetadata(identifier) ?: return null
        val license = item.itemLicense()
        if (!isAllowedLicense(license)) return null

        val metadata = item.optJSONObject("metadata") ?: return null
        val title = metadata.optString("title").takeIf {
            it.isNotBlank() && it != "null"
        } ?: identifier
        val description = metadata.optString("description")
            .takeIf { it.isNotBlank() && it != "null" }
        val year = metadata.optString("year").toIntOrNull()
            ?: metadata.optString("date").take(4).toIntOrNull()

        return newMovieLoadResponse(
            title,
            "$mainUrl/details/$identifier",
            TvType.Movie,
            identifier
        ) {
            this.posterUrl = "$mainUrl/services/img/$identifier"
            this.plot = listOfNotNull(
                description,
                "Declared license: $license",
                "Please verify the item's license on Internet Archive before reuse."
            ).joinToString("\n\n")
            this.year = year
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val identifier = data.trim().takeIf {
            it.isNotBlank() && !it.contains("/")
        } ?: return false

        val item = getItemMetadata(identifier) ?: return false
        if (!isAllowedLicense(item.itemLicense())) return false

        val files = item.optJSONArray("files") ?: return false
        val candidates = mutableListOf<Pair<String, String>>()

        for (index in 0 until files.length()) {
            val file = files.optJSONObject(index) ?: continue
            val fileName = file.optString("name")
            if (fileName.isBlank() || fileName == "null") continue

            val lowerName = fileName.lowercase()
            val format = file.optString("format").lowercase()
            val isPlayableVideo =
                lowerName.endsWith(".mp4") ||
                lowerName.endsWith(".webm") ||
                lowerName.endsWith(".ogv") ||
                format.contains("mpeg4") ||
                format.contains("webm") ||
                format.contains("ogg video")

            if (isPlayableVideo) {
                candidates.add(fileName to format)
            }
        }

        val selected = candidates.distinctBy { it.first }
            .sortedBy { if (it.first.lowercase().endsWith(".mp4")) 0 else 1 }
            .firstOrNull() ?: return false

        val streamUrl =
            "$mainUrl/download/$identifier/${Uri.encode(selected.first)}"

        callback.invoke(
            newExtractorLink(
                source = name,
                name = "Internet Archive",
                url = streamUrl,
                type = ExtractorLinkType.VIDEO
            ) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.Unknown.value
            }
        )

        return true
    }
}
