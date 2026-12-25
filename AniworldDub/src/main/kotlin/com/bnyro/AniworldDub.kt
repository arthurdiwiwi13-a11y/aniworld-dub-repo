package com.bnyro

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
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

        return parseApiResponse(response)
    }

    private fun parseApiResponse(json: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        val regex = Regex("""\"(?:url|link)\":\"([^\"]+)\".*?\"(?:name|title)\":\"([^\"]+)\"""")
        regex.findAll(json).forEach { match ->
            val url = fixUrlNull(match.groupValues[1]) ?: return@forEach
            val title = match.groupValues[2].trim()
            if (title.isBlank()) return@forEach

            val type = if (url.contains("/filme/")) TvType.AnimeMovie else TvType.Anime
            results.add(newAnimeSearchResponse(title, url, type) {
                this.posterUrl = null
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

        return parseApiResponse(response)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = runCatching { app.get(url).document }.getOrNull() ?: return null
        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null
        val poster = fixUrlNull(doc.selectFirst("img.seriesCover, div.seriesCoverBox img")?.attr("src"))
        val description = doc.selectFirst("p.series-desc [data-desc-body], p.series-desc")?.text()?.trim()
        val genres = doc.select("a.series-genre-tag").map { it.text().trim() }.filter { it.isNotBlank() }
        val isMovie = url.contains("/filme/")
        val type = if (isMovie) TvType.AnimeMovie else TvType.Anime

        val episodes = mutableListOf<Episode>()
        if (isMovie) {
            episodes.add(newEpisode(url) { this.name = title; this.season = 1; this.episode = 1; this.posterUrl = poster })
        } else {
            val seasonLinks = doc.select("ul#stream > li > a, a[href*=/staffel-]")
                .mapNotNull { fixUrlNull(it.attr("href")) }.distinct()
            for (seasonUrl in seasonLinks) {
                val seasonDoc = runCatching { app.get(seasonUrl).document }.getOrNull() ?: continue
                val seasonNumber = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val rows = seasonDoc.select("tr.episode-row")
                for (row in rows) {
                    val epNum = row.selectFirst(".episode-number-cell")?.text()?.filter { it.isDigit() }?.toIntOrNull() ?: continue
                    val epHref = fixUrlNull(row.selectFirst("a[href*=/episode-]")?.attr("href")) ?: continue
                    val epTitle = row.selectFirst(".episode-title-ger, .episode-title-eng")?.text()?.trim() ?: "Episode $epNum"
                    episodes.add(newEpisode(epHref) {
                        this.name = epTitle; this.season = seasonNumber; this.episode = epNum; this.posterUrl = poster
                    })
                }
            }
        }

        return newAnimeLoadResponse(title, url, type) {
            this.posterUrl = poster
            this.plot = description
            this.tags = genres
            addEpisodes(DubStatus.Dubbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = runCatching { app.get(data).document }.getOrNull() ?: return false
        val preferred = doc.select("li[data-lang-key='1'] a[href]")
            .ifEmpty { doc.select("li[data-lang-key='2'] a[href]") }
        val linksToUse = if (preferred.isNotEmpty()) preferred else doc.select("a[href*=/redirect/], a[href*=/stream/]")
        var found = false

        for (a in linksToUse) {
            val href = fixUrlNull(a.attr("href")) ?: continue
            if (href.contains("aniworld.to") && !href.contains("/redirect/") && !href.contains("/stream/")) continue

            runCatching {
                loadExtractor(href, data, subtitleCallback) { link ->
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
