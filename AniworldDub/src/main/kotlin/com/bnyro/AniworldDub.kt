package com.bnyro

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.json.JSONObject
import org.jsoup.nodes.Document

class AniworldDub : MainAPI() {
    override var mainUrl = "https://aniworld.to"
    override var name = "AniWorld (Deutsch Dub)"
    override val hasMainPage = true
    override var lang = "de"
    override val hasQuickSearch = true
    override val hasDownloadSupport = false
    override val hasChromecastSupport = true
    override val supportedTypes = setOf(
        TvType.Anime, TvType.AnimeMovie, TvType.TvSeries, TvType.OVA
    )

    override val mainPage = mainPageOf(
        "ger" to "Alle Dub-Animes (A–Z)",
        "action" to "Action (Dub)",
        "abenteuer" to "Abenteuer (Dub)",
        "comedy" to "Comedy (Dub)",
        "drama" to "Drama (Dub)",
        "fantasy" to "Fantasy (Dub)",
        "horror" to "Horror (Dub)",
        "mystery" to "Mystery (Dub)",
        "romance" to "Romance (Dub)",
        "sci-fi" to "Sci-Fi (Dub)",
        "slice-of-life" to "Slice of Life (Dub)",
        "sport" to "Sport (Dub)"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = fetchGenre(request.data, page)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private suspend fun fetchGenre(slug: String, page: Int): List<SearchResponse> {
        val apiUrl = "$mainUrl/api/genre"
        val response = runCatching {
            app.get(apiUrl, params = mapOf("site" to "aniworld", "slug" to slug, "page" to page.toString())).text
        }.getOrNull() ?: return emptyList()

        return parseGenreApi(response)
    }

    private fun cleanUrl(raw: String): String? {
        val cleaned = raw.replace("\\/", "/").replace("\\", "").trim()
        if (cleaned.isBlank()) return null
        return if (cleaned.startsWith("http")) cleaned
        else "$mainUrl/${cleaned.trimStart('/')}"
    }

    private fun parseGenreApi(json: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        val seenUrls = mutableSetOf<String>()

        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val resultsArray = root.optJSONArray("results") ?: return emptyList()

        for (i in 0 until resultsArray.length()) {
            val obj = resultsArray.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim()
            val rawUrl = obj.optString("url").trim()
            if (title.isBlank() || rawUrl.isBlank()) continue

            val url = cleanUrl(rawUrl) ?: continue
            if (!seenUrls.add(url)) continue

            val poster = obj.optString("poster_url").takeIf { it.isNotBlank() }?.let { cleanUrl(it) }
            val type = if (url.contains("/filme/")) TvType.AnimeMovie else TvType.Anime

            results.add(newAnimeSearchResponse(title, url, type) {
                this.posterUrl = poster
            })
        }
        return results
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun search(query: String): List<SearchResponse> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()
        val response = runCatching {
            app.get("$mainUrl/api/search/suggest", params = mapOf("term" to cleaned)).text
        }.getOrNull() ?: return emptyList()

        return parseSuggestApi(response)
    }

    private fun parseSuggestApi(json: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        val seenUrls = mutableSetOf<String>()

        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val showsArray = root.optJSONArray("shows") ?: return emptyList()

        for (i in 0 until showsArray.length()) {
            val obj = showsArray.optJSONObject(i) ?: continue
            val title = obj.optString("name").trim()
            val rawUrl = obj.optString("url").trim()
            if (title.isBlank() || rawUrl.isBlank()) continue

            val url = cleanUrl(rawUrl) ?: continue
            if (!seenUrls.add(url)) continue

            val type = if (url.contains("/filme/")) TvType.AnimeMovie else TvType.Anime
            results.add(newAnimeSearchResponse(title, url, type) {
                this.posterUrl = null
            })
        }
        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        val fixedUrl = cleanUrl(url) ?: return null
        val doc = runCatching { app.get(fixedUrl).document }.getOrNull() ?: return null

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null

        val poster = fixUrlNull(
            doc.selectFirst("img[data-src]")?.attr("data-src")
                ?: doc.selectFirst("img[src*=/media/images/]")?.attr("src")
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        )

        val description = doc.selectFirst("[data-desc-body]")?.text()?.trim()
            ?: doc.selectFirst("p.series-desc")?.text()?.trim()

        val genres = doc.select("a.series-genre-tag").map { it.text().trim() }.filter { it.isNotBlank() }
        val isMovie = fixedUrl.contains("/filme/") || fixedUrl.contains("staffel-0")
        val type = if (isMovie) TvType.AnimeMovie else TvType.Anime

        val episodes = mutableListOf<Episode>()

        if (isMovie) {
            episodes.add(newEpisode(fixedUrl) {
                this.name = title
                this.season = 0
                this.episode = 1
                this.posterUrl = poster
            })
        } else {
            val seasonLinks = doc.select("nav#season-nav a[href*=/staffel-], a[href*=/staffel-]")
                .mapNotNull { cleanUrl(it.attr("href")) }
                .distinct()

            if (seasonLinks.isNotEmpty()) {
                for (seasonUrl in seasonLinks) {
                    val seasonDoc = runCatching { app.get(seasonUrl).document }.getOrNull() ?: continue
                    val seasonNumber = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                    parseEpisodesFromDoc(seasonDoc, seasonNumber, poster, episodes)
                }
            }

            if (episodes.isEmpty()) {
                parseEpisodesFromDoc(doc, 1, poster, episodes)
            }
        }

        return newAnimeLoadResponse(title, fixedUrl, type) {
            this.posterUrl = poster
            this.plot = description
            this.tags = genres
            addEpisodes(DubStatus.Dubbed, episodes)
        }
    }

    private fun parseEpisodesFromDoc(
        doc: Document,
        seasonNumber: Int,
        poster: String?,
        episodes: MutableList<Episode>
    ) {
        val rows = doc.select("tr.episode-row")
        if (rows.isNotEmpty()) {
            for (row in rows) {
                val epNum = row.selectFirst(".episode-number-cell")?.text()
                    ?.filter { it.isDigit() }?.toIntOrNull()
                    ?: Regex("episode-(\\d+)").find(row.selectFirst("a[href*=/episode-]")?.attr("href") ?: "")
                        ?.groupValues?.get(1)?.toIntOrNull()
                    ?: continue
                val epHref = cleanUrl(row.selectFirst("a[href*=/episode-]")?.attr("href") ?: "") ?: continue
                val epTitle = row.selectFirst(".episode-title-ger, .episode-title-eng, h3, strong")
                    ?.text()?.trim() ?: "Episode $epNum"
                episodes.add(newEpisode(epHref) {
                    this.name = epTitle
                    this.season = seasonNumber
                    this.episode = epNum
                    this.posterUrl = poster
                })
            }
        }

        if (episodes.isEmpty()) {
            val anchors = doc.select("a[href*=/episode-]")
            val seen = mutableSetOf<String>()
            for (a in anchors) {
                val epHref = cleanUrl(a.attr("href")) ?: continue
                if (!seen.add(epHref)) continue
                val epNum = Regex("episode-(\\d+)").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                    ?: a.text().filter { it.isDigit() }.toIntOrNull()
                    ?: (episodes.size + 1)
                val epTitle = a.selectFirst("h3, strong")?.text()?.trim()
                    ?: a.text().trim().ifBlank { "Episode $epNum" }
                episodes.add(newEpisode(epHref) {
                    this.name = epTitle
                    this.season = seasonNumber
                    this.episode = epNum
                    this.posterUrl = poster
                })
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val fixedData = cleanUrl(data) ?: return false
        val doc = runCatching { app.get(fixedData).document }.getOrNull() ?: return false

        val playButtons = doc.select("button[data-play-url]")
        val preferred = playButtons
            .filter { it.attr("data-provider-name").contains("Ger", ignoreCase = true) }
            .ifEmpty { playButtons }

        val linksToUse = if (preferred.isNotEmpty()) preferred
        else doc.select("li[data-lang-key='1'] a[href], a[href*=/redirect/], a[href*=/stream/]")

        var found = false
        for (el in linksToUse) {
            val rawUrl = el.attr("data-play-url").ifBlank { el.attr("href") }
            val href = cleanUrl(rawUrl) ?: continue
            if (href.contains("aniworld.to") && !href.contains("/redirect/") && !href.contains("/stream/")) continue

            runCatching {
                loadExtractor(href, fixedData, subtitleCallback) { link ->
                    found = true
                    callback(link)
                }
            }
        }
        return found
    }
}

@CloudstreamPlugin
class AniworldDubPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AniworldDub())
    }
}
