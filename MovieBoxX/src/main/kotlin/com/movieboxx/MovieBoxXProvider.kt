package com.movieboxx

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.json.JSONArray
import java.net.URLEncoder

/**
 * MovieBoxX uses:
 * - Internet Archive Advanced Search/metadata for freely accessible film records.
 * - Jikan (MyAnimeList's unofficial public API) for anime discovery and metadata.
 *
 * A stream is emitted only when the Internet Archive item explicitly declares
 * a public-domain or Creative Commons license. Jikan is metadata only.
 */
class MovieBoxXProvider : MainAPI() {
    override var mainUrl = "https://archive.org"
    override var name = "MovieBoxX"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime)

    private val jikan = "https://api.jikan.moe/v4"
    private val archiveSearch = "https://archive.org/advancedsearch.php"

    private fun str(o: JSONObject, key: String): String? =
        o.optString(key).takeIf { it.isNotBlank() && it != "null" }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun archiveSearchUrl(query: String, page: Int = 1): String {
        val q = "mediatype:movies AND (title:\"$query\" OR description:\"$query\")"
        return "$archiveSearch?q=${enc(q)}&fl[]=identifier,title,year,description&rows=24&page=$page&output=json"
    }

    private fun archiveItem(o: JSONObject): SearchResponse? {
        val id = str(o, "identifier") ?: return null
        val title = str(o, "title") ?: id
        val year = str(o, "year")?.take(4)?.toIntOrNull()
        return newMovieSearchResponse(title, "archive:$id", TvType.Movie) {
            posterUrl = "https://archive.org/services/img/$id"
            this.year = year
        }
    }

    private fun animeItem(o: JSONObject): SearchResponse? {
        val id = o.optInt("mal_id", 0)
        if (id <= 0) return null
        val title = str(o, "title_english") ?: str(o, "title") ?: "Anime $id"
        val image = o.optJSONObject("images")?.optJSONObject("jpg")?.optString("image_url")
        return newAnimeSearchResponse(title, "anime:$id", TvType.Anime) {
            posterUrl = image?.takeIf { it.startsWith("http") }
        }
    }

    override val mainPage = mainPageOf(
        "archive:feature" to "Public-Domain & Creative Commons Movies",
        "anime:top" to "Top Anime",
        "archive:classic" to "Classic Film Archive"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        return try {
            when {
                request.data == "anime:top" -> {
                    val json = JSONObject(app.get("$jikan/top/anime?page=$page&limit=24&sfw=true").text)
                    val arr = json.optJSONObject("data") ?: JSONObject()
                    val list = arr.optJSONArray("items") ?: JSONArray()
                    val items = (0 until list.length()).mapNotNull { animeItem(list.optJSONObject(it) ?: return@mapNotNull null) }
                    newHomePageResponse(request.name, items, hasNext = json.optJSONObject("pagination")?.optBoolean("has_next_page") == true)
                }
                else -> {
                    val term = if (request.data == "archive:classic") "classic film" else "public domain"
                    val json = JSONObject(app.get(archiveSearchUrl(term, page)).text)
                    val docs = json.optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
                    val items = (0 until docs.length()).mapNotNull { archiveItem(docs.optJSONObject(it) ?: return@mapNotNull null) }
                    newHomePageResponse(request.name, items, hasNext = docs.length() >= 24)
                }
            }
        } catch (_: Exception) {
            newHomePageResponse(request.name, emptyList())
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val results = mutableListOf<SearchResponse>()
        try {
            val json = JSONObject(app.get(archiveSearchUrl(query)).text)
            val docs = json.optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
            for (i in 0 until docs.length()) archiveItem(docs.optJSONObject(i) ?: continue)?.let(results::add)
        } catch (_: Exception) { }
        try {
            val json = JSONObject(app.get("$jikan/anime?q=${enc(query)}&limit=15&sfw=true").text)
            val data = json.optJSONArray("data") ?: JSONArray()
            for (i in 0 until data.length()) animeItem(data.optJSONObject(i) ?: continue)?.let(results::add)
        } catch (_: Exception) { }
        return results.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse? {
        return try {
            if (url.startsWith("anime:")) {
                val id = url.substringAfter("anime:").toIntOrNull() ?: return null
                val json = JSONObject(app.get("$jikan/anime/$id/full").text)
                val data = json.optJSONObject("data") ?: return null
                val title = str(data, "title_english") ?: str(data, "title") ?: "Anime $id"
                val images = data.optJSONObject("images")?.optJSONObject("jpg")
                val poster = images?.optString("large_image_url")?.takeIf { it.startsWith("http") }
                val synopsis = str(data, "synopsis")
                val year = data.optJSONObject("aired")?.optString("from")?.take(4)?.toIntOrNull()
                val eps = mutableListOf<Episode>()
                val total = data.optInt("episodes", 0).coerceAtMost(500)
                for (n in 1..total) eps.add(newEpisode("jikan:$id:$n") {
                    name = "Episode $n"; episode = n
                })
                newAnimeLoadResponse(title, url, TvType.Anime) {
                    this.posterUrl = poster
                    this.plot = synopsis
                    this.year = year
                    addEpisodes(DubStatus.Subbed, eps)
                }
            } else if (url.startsWith("archive:")) {
                val id = url.substringAfter("archive:")
                val json = JSONObject(app.get("https://archive.org/metadata/$id").text)
                val meta = json.optJSONObject("metadata") ?: JSONObject()
                val title = str(meta, "title") ?: id
                val license = (str(meta, "licenseurl") ?: str(meta, "rights") ?: "").lowercase()
                val allowed = license.contains("publicdomain") || license.contains("public-domain") ||
                    license.contains("creativecommons.org/licenses/by") ||
                    license.contains("creativecommons.org/publicdomain")
                newMovieLoadResponse(title, url, TvType.Movie, id) {
                    posterUrl = "https://archive.org/services/img/$id"
                    plot = str(meta, "description")
                    year = str(meta, "year")?.take(4)?.toIntOrNull()
                    tags = listOf(if (allowed) "License verified" else "Metadata only")
                }
            } else return null
        } catch (_: Exception) { null }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!data.startsWith("archive:")) return false
        val id = data.substringAfter("archive:")
        return try {
            val json = JSONObject(app.get("https://archive.org/metadata/$id").text)
            val meta = json.optJSONObject("metadata") ?: return false
            val license = (str(meta, "licenseurl") ?: str(meta, "rights") ?: "").lowercase()
            val allowed = license.contains("publicdomain") || license.contains("public-domain") ||
                license.contains("creativecommons.org/licenses/by") ||
                license.contains("creativecommons.org/publicdomain")
            if (!allowed) return false

            val files = json.optJSONArray("files") ?: return false
            var found = false
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val name = str(f, "name") ?: continue
                val lower = name.lowercase()
                if (!(lower.endsWith(".mp4") || lower.endsWith(".m3u8") || lower.endsWith(".webm"))) continue
                if (f.optString("private") == "true") continue
                val size = f.optString("size").toLongOrNull() ?: 0L
                if (size == 0L) continue
                val stream = "https://archive.org/download/$id/${enc(name).replace("+", "%20")}"
                val type = if (lower.endsWith(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                callback.invoke(newExtractorLink("Internet Archive", "Internet Archive - ${name.substringAfterLast('.').uppercase()}", stream, type) {
                    quality = Qualities.Unknown.value
                    referer = "https://archive.org/"
                })
                found = true
            }
            found
        } catch (_: Exception) { false }
    }
}
