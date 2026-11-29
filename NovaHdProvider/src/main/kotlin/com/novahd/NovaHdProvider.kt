
private fun parseSourceResponse(
    raw: String,
    sources: MutableList<NovaSourceItem>,
    subtitles: MutableList<NovaSubtitleItem>
) {
    fun readArray(array: org.json.JSONArray?) {
        if (array == null) return

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue

            val url = sequenceOf("url", "file", "link", "src")
                .map { item.optString(it, "") }
                .firstOrNull { it.isNotBlank() && it != "null" }
                ?: continue

            sources.add(
                NovaSourceItem(
                    url = url,
                    quality = item.optString("quality", ""),
                    language = item.optString("language", ""),
                    provider = item.optString("provider", ""),
                    type = item.optString("type", "")
                )
            )
        }
    }

    fun readSubtitles(array: org.json.JSONArray?) {
        if (array == null) return

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.optString("url", "")
            if (url.isBlank() || url == "null") continue

            subtitles.add(
                NovaSubtitleItem(
                    url = url,
                    lang = item.optString("lang", ""),
                    language = item.optString("language", ""),
                    label = item.optString("label", "")
                )
            )
        }
    }

    try {
        val json = JSONObject(raw)

        readArray(json.optJSONArray("sources"))
        readSubtitles(json.optJSONArray("subtitles"))

        // Handle nested API responses
        listOf("data", "result", "response").forEach { key ->
            val nested = json.optJSONObject(key) ?: return@forEach
            readArray(nested.optJSONArray("sources"))
            readSubtitles(nested.optJSONArray("subtitles"))
        }
    } catch (_: Exception) {
        try {
            val array = org.json.JSONArray(raw)
            readArray(array)
        } catch (_: Exception) {
            // Try parsing individual lines below.
        }
    }
}

override suspend fun loadLinks(
    data: String,
    isCasting: Boolean,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit
): Boolean {
    val parts = data.split("|")

    if (parts.isEmpty() || parts[0].isBlank()) return false

    val apiUrl = if (parts.size >= 3) {
        val tmdbId = parts[0].trim()
        val season = parts[1].trim()
        val episode = parts[2].trim()

        if (
            tmdbId.toIntOrNull() == null ||
            season.toIntOrNull() == null ||
            episode.toIntOrNull() == null
        ) return false

        "$mainUrl/api/sources?type=show&tmdbId=$tmdbId&season=$season&episode=$episode"
    } else {
        val tmdbId = parts[0].trim()
        if (tmdbId.toIntOrNull() == null) return false

        "$mainUrl/api/sources?type=movie&tmdbId=$tmdbId"
    }

    val allSources = mutableListOf<NovaSourceItem>()
    val allSubtitles = mutableListOf<NovaSubtitleItem>()

    // Retry when the API temporarily returns an empty response.
    repeat(3) {
        if (allSources.isNotEmpty()) return@repeat

        val responseText = try {
            app.get(
                apiUrl,
                headers = defaultHeaders(
                    "application/json, application/x-ndjson, text/plain, */*"
                )
            ).text
        } catch (_: Exception) {
            return@repeat
        }

        if (responseText.isBlank()) return@repeat

        parseSourceResponse(
            responseText,
            allSources,
            allSubtitles
        )

        // Handle NDJSON and SSE responses.
        if (allSources.isEmpty()) {
            responseText.lines().forEach { rawLine ->
                var line = rawLine.trim()

                if (line.isBlank() || line.startsWith(":")) {
                    return@forEach
                }

                if (line.startsWith("data:")) {
                    line = line.removePrefix("data:").trim()
                }

                if (line.isNotBlank()) {
                    parseSourceResponse(
                        line,
                        allSources,
                        allSubtitles
                    )
                }
            }
        }
    }

    // Remove duplicate source URLs.
    val uniqueSources = allSources.distinctBy {
        it.url?.trim()
    }

    val uniqueSubtitles = allSubtitles.distinctBy {
        it.url?.trim()
    }

    uniqueSubtitles.forEach { sub ->
        val subUrl = sub.url?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return@forEach

        val fullUrl = if (
            subUrl.startsWith("http://") ||
            subUrl.startsWith("https://")
        ) {
            subUrl
        } else {
            "$mainUrl${if (subUrl.startsWith("/")) "" else "/"}$subUrl"
        }

        val language = sub.label
            ?.takeIf { it.isNotBlank() }
            ?: sub.language
                ?.takeIf { it.isNotBlank() }
            ?: sub.lang
                ?.takeIf { it.isNotBlank() }
            ?: "English"

        subtitleCallback.invoke(
            SubtitleFile(language, fullUrl)
        )
    }

    var added = 0

    uniqueSources.forEach { src ->
        var streamUrl = src.url?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return@forEach

        if (streamUrl.startsWith("/")) {
            streamUrl = "$mainUrl$streamUrl"
        }

        if (
            !streamUrl.startsWith("https://") &&
            !streamUrl.startsWith("http://")
        ) return@forEach

        val provider = src.provider
            ?.takeIf { it.isNotBlank() }
            ?: name

        val language = src.language
            ?.takeIf { it.isNotBlank() }

        val label = if (language != null) {
            "$provider ($language)"
        } else {
            provider
        }

        val quality = Regex("(\\d{3,4})")
            .find(src.quality ?: "")
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: Qualities.Unknown.value

        val isHls =
            src.type.equals("hls", ignoreCase = true) ||
            streamUrl.contains(".m3u8", ignoreCase = true) ||
            streamUrl.contains("/api/gs-hls", ignoreCase = true)

        callback.invoke(
            newExtractorLink(
                source = provider,
                name = label,
                url = streamUrl,
                type = if (isHls) {
                    ExtractorLinkType.M3U8
                } else {
                    ExtractorLinkType.VIDEO
                }
            ) {
                this.referer = "$mainUrl/"
                this.quality = quality
            }
        )

        added++
    }

    return added > 0
}
