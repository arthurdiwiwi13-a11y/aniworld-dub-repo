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
        val items = fetchBySearch(request.data, page)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    // Kategorien werden über die Such-API abgebildet (zuverlässig, da sie nachweislich funktioniert)
    private suspend fun fetchBySearch(term: String, page: Int): List<SearchResponse> {
        if (page > 1) return emptyList() // Suche liefert nur eine Seite
        val apiUrl = "$mainUrl/api/search/suggest"
        val response = runCatching {
            app.get(apiUrl, params = mapOf("term" to term)).text
        }.getOrNull() ?: return emptyList()
        return parseSuggestApi(response)
    }

    private fun cleanUrl(raw: String): String? {
        val cleaned = raw.replace("\\/", "/").replace("\\", "").trim()
        if (cleaned.isBlank()) return null
        return if (cleaned.startsWith("http")) cleaned
        else "$mainUrl/${cleaned.trimStart('/')}"
    }

    private fun parseSuggestApi(json: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        val seenUrls = mutableSetOf<String>()

        // Jedes JSON-Objekt einzeln parsen, damit Name und URL nicht verrutschen
        val objectRegex = Regex("""\{[^{}]*\}""")
        objectRegex.findAll(json).forEach { objMatch ->
            val obj = objMatch.value
            val nameMatch = Regex("""\"name\"\s*:\s*\"([^\"]+)\"""").find(obj)
            val urlMatch = Regex("""\"url\"\s*:\s*\"([^\"]+)\"""").find(obj)
            val rawName = nameMatch?.groupValues?.get(1)?.trim() ?: return@forEach
            val rawUrl = urlMatch?.groupValues?.get(1) ?: return@forEach
            val url = cleanUrl(rawUrl) ?: return@forEach
            if (rawName.isBlank() || !seenUrls.add(url)) return@forEach

            val type = if (url.contains("/filme/")) TvType.AnimeMovie else TvType.Anime
            results.add(newAnimeSearchResponse(rawName, url, type) {
                this.posterUrl = null // Poster wird in load() nachgeladen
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

    override suspend fun load(url: String): LoadResponse? {
        val fixedUrl = cleanUrl(url) ?: return null
        val doc = runCatching { app.get(fixedUrl).document }.getOrNull() ?: return null

        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null
        val poster = fixUrlNull(
            doc.selectFirst("img[data-src]")?.attr("data-src")
                ?: doc.selectFirst("img[src*=/media/images/]")?.attr("src")
        )
        val description = doc.selectFirst("[data-desc-body]")?.text()?.trim()
            ?: doc.selectFirst("p.series-desc")?.text()?.trim()
        val genres = doc.select("a.series-genre-tag").map { it.text().trim() }.filter { it.isNotBlank() }
        val isMovie = fixedUrl.contains("/filme/")
        val type = if (isMovie) TvType.AnimeMovie else TvType.Anime

        val episodes = mutableListOf<Episode>()
        if (isMovie) {
            episodes.add(newEpisode(fixedUrl) { this.name = title; this.season = 0; this.episode = 1; this.posterUrl = poster })
        } else {
            val seasonLinks = doc.select("nav#season-nav a[href*=/staffel-], a[href*=/staffel-]")
                .mapNotNull { cleanUrl(it.attr("href")) }.distinct()
            for (seasonUrl in seasonLinks) {
                val seasonDoc = runCatching { app.get(seasonUrl).document }.getOrNull() ?: continue
                val seasonNumber = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val rows = seasonDoc.select("tr.episode-row")
                for (row in rows) {
                    val epNum = row.selectFirst(".episode-number-cell")?.text()?.filter { it.isDigit() }?.toIntOrNull() ?: continue
                    val epHref = cleanUrl(row.selectFirst("a[href*=/episode-]")?.attr("href") ?: "") ?: continue
                    val epTitle = row.selectFirst(".episode-title-ger, .episode-title-eng")?.text()?.trim() ?: "Episode $epNum"
                    episodes.add(newEpisode(epHref) { this.name = epTitle; this.season = seasonNumber; this.episode = epNum; this.posterUrl = poster })
                }
            }
            // Fallback: direkte Episoden-Links
            if (episodes.isEmpty()) {
                val anchors = doc.select("a[href*=/episode-]")
                val seen = mutableSetOf<String>()
                for (a in anchors) {
                    val epHref = cleanUrl(a.attr("href")) ?: continue
                    if (!seen.add(epHref)) continue
                    val epNum = Regex("episode-(\\d+)").find(epHref)?.groupValues?.get(1)?.toIntOrNull() ?: a.text().filter { it.isDigit() }.toIntOrNull() ?: (episodes.size + 1)
                    episodes.add(newEpisode(epHref) { this.name = a.text().trim().ifBlank { "Episode $epNum" }; this.season = 1; this.episode = epNum; this.posterUrl = poster })
                }
            }
        }

        return newAnimeLoadResponse(title, fixedUrl, type) {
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
        val fixedData = cleanUrl(data) ?: return false
        val doc = runCatching { app.get(fixedData).document }.getOrNull() ?: return false
        val playButtons = doc.select("button[data-play-url]")
        val preferred = playButtons.filter { it.attr("data-provider-name").contains("Ger", ignoreCase = true) }.ifEmpty { playButtons }
        val linksToUse = if (preferred.isNotEmpty()) preferred else doc.select("li[data-lang-key='1'] a[href], a[href*=/redirect/], a[href*=/stream/]")
        var found = false
        for (el in linksToUse) {
            val rawUrl = el.attr("data-play-url").ifBlank { el.attr("href") }
            val href = cleanUrl(rawUrl) ?: continue
            if (href.contains("aniworld.to") && !href.contains("/redirect/") && !href.contains("/stream/")) continue
            runCatching {
                loadExtractor(href, fixedData, subtitleCallback) { link -> found = true; callback(link) }
            }
        }
        return found
    }
}

@CloudstreamPlugin
class AniworldDubPlugin : BasePlugin() {
    override fun load() { registerMainAPI(AniworldDub()) }
}
