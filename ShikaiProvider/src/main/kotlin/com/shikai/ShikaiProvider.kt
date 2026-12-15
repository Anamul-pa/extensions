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
        if (eng.isNotEmpty() && eng
