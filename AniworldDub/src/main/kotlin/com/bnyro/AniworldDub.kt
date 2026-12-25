package com.bnyro

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class AniworldDub : MainAPI() {
    override var mainUrl = "https://aniworld.to"
    override var name = "AniWorld (Deutsch Dub)"
    override val hasMainPage = true
    override var lang = "de"
    override val hasQuickSearch = true
    override val hasDownloadSupport = false
    override val hasChromecastSupport = true
    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.TvSeries,
        TvType.OVA
    )

    private val dubBaseUrl = "$mainUrl/genre/ger"

    override val mainPage = mainPageOf(
        "dub_az" to "Alle Dub-Animes (A–Z)",
        "dub_action" to "Action (Dub)",
        "dub_abenteuer" to "Abenteuer (Dub)",
        "dub_comedy" to "Comedy (Dub)",
        "dub_drama" to "Drama (Dub)",
        "dub_fantasy" to "Fantasy (Dub)",
        "dub_horror" to "Horror (Dub)",
        "dub_mystery" to "Mystery (Dub)",
        "dub_romance" to "Romance (Dub)",
        "dub_scifi" to "Sci-Fi (Dub)",
        "dub_slice" to "Slice of Life (Dub)",
        "dub_sport" to "Sport (Dub)",
        "dub_thriller" to "Thriller (Dub)"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = when (request.data) {
            "dub_az" -> fetchDubList(dubBaseUrl)
            else -> {
                val genreSlug = request.data.removePrefix("dub_")
                fetchDubByGenre(genreSlug)
            }
        }
        return newHomePageResponse(request.name, items)
    }

    private suspend fun fetchDubByGenre(slug: String): List<HomePageResponse> {
        // Nutzt die neue Such-API mit dem Genre-Slug als Suchbegriff
        val apiUrl = "$mainUrl/api/search/suggest"
        val response = runCatching {
            app.get(apiUrl, params = mapOf("term" to slug)).text
        }.getOrNull() ?: return emptyList()

        // Einfache JSON-Extraktion der "shows"-Liste
        val shows = extractShowsFromJson(response)
        return shows.mapNotNull { show ->
            val href = fixUrlNull(show.url) ?: return@mapNotNull null
            val type = if (href.contains("/filme/")) TvType.AnimeMovie else TvType.Anime
            newAnimeSearchResponse(show.name, href, type) {
                this.posterUrl = fixUrlNull(show.poster)
            }
        }
    }

    private suspend fun fetchDubList(url: String): List<HomePageResponse> {
        // Versucht, die Genre-Seite direkt zu parsen (Fallback)
        val doc = runCatching { app.get(url).document }.getOrNull() ?: return emptyList()
        return parseSeriesList(doc)
    }

    private fun parseSeriesList(doc: Document): List<HomePageResponse> {
        // Neue Selektoren für die aktuelle HTML-Struktur (falls statisch vorhanden)
        val selectors = listOf(
            "div.coverListItem",
            "a.show-card",
            "ul#seriesContainer li",
            "div.col-lg-2.col-md-3.col-sm-4.col-xs-6"
        )
        val results = mutableListOf<HomePageResponse>()
        val seen = mutableSetOf<String>()
        for (selector in selectors) {
            val elements = doc.select(selector)
            if (elements.isEmpty()) continue
            for (el in elements) {
                val anchor = el.selectFirst("a[href]") ?: el.takeIf { it.tagName() == "a" }
                val href = fixUrlNull(anchor?.attr("href")) ?: continue
                if (!href.contains("/serie/") && !href.contains("/filme/")) continue
                if (!seen.add(href)) continue
                val img = el.selectFirst("img")
                val title = img?.attr("alt")?.takeIf { it.isNotBlank() }
                    ?: anchor?.text()?.takeIf { it.isNotBlank() }
                    ?: el.selectFirst("h3, .title")?.text()
                    ?: continue
                val poster = fixUrlNull(
                    img?.attr("data-src")?.ifBlank { null }
                        ?: img?.attr("src")
                        ?: el.selectFirst("img")?.attr("data-original")
                )
                val isMovie = href.contains("/filme/")
                val type = if (isMovie) TvType.AnimeMovie else TvType.Anime
                results.add(
                    newAnimeSearchResponse(title.trim(), href, type) {
                        this.posterUrl = poster
                    }
                )
            }
            if (results.isNotEmpty()) break
        }
        return results
    }

    override suspend fun quickSearch(query: String): List<AnimeSearchResponse> = search(query)

    override suspend fun search(query: String): List<AnimeSearchResponse> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()
        val apiUrl = "$mainUrl/api/search/suggest"
        val response = runCatching {
            app.get(apiUrl, params = mapOf("term" to cleaned)).text
        }.getOrNull() ?: return emptyList()
        val shows = extractShowsFromJson(response)
        return shows.mapNotNull { show ->
            val href = fixUrlNull(show.url) ?: return@mapNotNull null
            val type = if (href.contains("/filme/")) TvType.AnimeMovie else TvType.Anime
            newAnimeSearchResponse(show.name, href, type) {
                this.posterUrl = fixUrlNull(show.poster)
            }
        }
    }

    private data class ShowDto(val name: String, val url: String?, val poster: String?)

    private fun extractShowsFromJson(json: String): List<ShowDto> {
        // Einfache Regex-basierte Extraktion (für Produktion besser Jackson/Gson verwenden)
        val shows = mutableListOf<ShowDto>()
        val showRegex = Regex("""\{"name":"([^"]+)","url":"([^"]+)","year":([^,}]+)""")
        showRegex.findAll(json).forEach { match ->
            val (name, url, year) = match.destructured
            shows.add(ShowDto(name, url, null))
        }
        return shows
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = runCatching { app.get(url).document }.getOrNull() ?: return null
        val title = doc.selectFirst("div.series-title h1, h1")?.text()?.trim() ?: return null
        val poster = fixUrlNull(
            doc.selectFirst("div.seriesCoverBox img, img.seriesCover")?.attr("src")
                ?: doc.selectFirst("div.seriesCoverBox img, img.seriesCover")?.attr("data-src")
        )
        val description = doc.selectFirst("div.series-description, p.series-description")?.text()?.trim()
        val genres = doc.select("li.series-group a, p.series-genres a")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
        val year = doc.selectFirst("li.series-group:contains(Jahr) a")?.text()?.toIntOrNull()
            ?: Regex("(19|20)\\d{2}").find(description ?: "")?.value?.toIntOrNull()
        val isMovie = url.contains("/filme/")
        val type = if (isMovie) TvType.AnimeMovie else TvType.Anime

        val episodes = mutableListOf<Episode>()
        if (isMovie) {
            episodes.add(
                newEpisode(url) {
                    this.name = title
                    this.season = 1
                    this.episode = 1
                    this.posterUrl = poster
                }
            )
        } else {
            val seasonLinks = doc.select("ul#stream > li > a, a[href*=/staffel-]")
                .mapNotNull { fixUrlNull(it.attr("href")) }
                .distinct()
            if (seasonLinks.isNotEmpty()) {
                for (seasonUrl in seasonLinks) {
                    val seasonDoc = runCatching { app.get(seasonUrl).document }.getOrNull() ?: continue
                    val seasonNumber = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                    val epAnchors = seasonDoc.select(
                        "table.seasonEpisodesList a[href*=/episode-], " +
                                "div.episodeList a[href*=/episode-], " +
                                "ul.episodeList a[href*=/episode-]"
                    )
                    for (epAnchor in epAnchors) {
                        val epHref = fixUrlNull(epAnchor.attr("href")) ?: continue
                        val epNum = Regex("episode-(\\d+)").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                            ?: epAnchor.text().filter { it.isDigit() }.toIntOrNull()
                            ?: (episodes.size + 1)
                        val epTitle = epAnchor.selectFirst("h3, strong, .episodeTitle")?.text()?.trim()
                            ?: epAnchor.text().trim().ifBlank { "Episode $epNum" }
                        episodes.add(
                            newEpisode(epHref) {
                                this.name = epTitle
                                this.season = seasonNumber
                                this.episode = epNum
                                this.posterUrl = poster
                            }
                        )
                    }
                }
            }
            if (episodes.isEmpty()) {
                val directEps = doc.select("a[href*=/episode-]")
                    .mapNotNull { fixUrlNull(it.attr("href")) }
                    .distinct()
                directEps.forEachIndexed { index, epHref ->
                    episodes.add(
                        newEpisode(epHref) {
                            this.name = "Episode ${index + 1}"
                            this.season = 1
                            this.episode = index + 1
                            this.posterUrl = poster
                        }
                    )
                }
            }
        }
        return newAnimeLoadResponse(title, url, type) {
            this.posterUrl = poster
            this.year = year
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
        val linksToUse = if (preferred.isNotEmpty()) {
            preferred
        } else {
            doc.select("a[href*=/redirect/], a[href*=/stream/], a[href*=.m3u8]")
        }
        var found = false
        for (a in linksToUse) {
            val href = fixUrlNull(a.attr("href")) ?: continue
            if (href.contains("aniworld.to") && !href.contains("/redirect/") && !href.contains("/stream/")) continue
            val hostName = a.text().trim().ifBlank { "Hoster" }
            val success = runCatching {
                loadExtractor(href, data, subtitleCallback) { link ->
                    found = true
                    callback(link)
                }
            }.isSuccess
            if (success) found = true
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
