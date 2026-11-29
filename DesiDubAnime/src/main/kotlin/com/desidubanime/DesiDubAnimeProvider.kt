
package com.desidubanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

class DesiDubAnimeProvider : MainAPI() {

    override var mainUrl = "https://www.desidubanime.me"
    override var name = "DesiDubAnime"
    override var lang = "hi"

    override val hasMainPage = false
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Anime)

    private val headers = mapOf(
        "User-Agent" to
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36",
        "Accept" to "application/json, text/plain, */*",
        "Referer" to "$mainUrl/"
    )

    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        if (query.isBlank()) return emptyList()

        return try {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")

            val apiUrl =
                "$mainUrl/wp-json/kiranime/v1/anime/search?query=$encodedQuery"

            val response = app.get(
                apiUrl,
                headers = headers
            )

            val json = JSONObject(response.text)
            val html = json.optString("result", "")

            if (html.isBlank()) {
                return listOf(
                    newAnimeSearchResponse(
                        "DEBUG: HTTP ${response.code} - Empty API result",
                        mainUrl,
                        TvType.Anime
                    )
                )
            }

            val document = Jsoup.parse(html)

            val results = document.select("a[href*=/anime/]")
                .mapNotNull { element ->

                    val title = element.select("h3").text()
                        .ifBlank {
                            element.select("img").attr("alt")
                        }
                        .trim()

                    val url = element.absUrl("href")

                    val poster = element.selectFirst("img")
                        ?.let {
                            it.attr("data-src")
                                .ifBlank { it.attr("src") }
                        }
                        ?: ""

                    if (title.isBlank() || url.isBlank()) {
                        null
                    } else {
                        newAnimeSearchResponse(
                            title,
                            url,
                            TvType.Anime
                        ) {
                            posterUrl = poster
                        }
                    }
                }

            val debugResult = newAnimeSearchResponse(
                "DEBUG: API OK | HTTP ${response.code} | Found ${results.size} anime",
                mainUrl,
                TvType.Anime
            )

            listOf(debugResult) + results

        } catch (e: Exception) {

            listOf(
                newAnimeSearchResponse(
                    "DEBUG ERROR: ${e.javaClass.simpleName}: ${e.message ?: "Unknown error"}",
                    mainUrl,
                    TvType.Anime
                )
            )
        }
    }
}
