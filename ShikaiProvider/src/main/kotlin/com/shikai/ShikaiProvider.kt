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
                media(type: ANIME, sort: ${'$'}sort, isAdult: false) {$mediaFields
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
                media(search: ${'$'}search, type: ANIME, sort: POPULARITY_DESC, isAdult: false) {$mediaFields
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
              Media(id: ${'$'}id, type: ANIME) {$mediaFields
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
                
