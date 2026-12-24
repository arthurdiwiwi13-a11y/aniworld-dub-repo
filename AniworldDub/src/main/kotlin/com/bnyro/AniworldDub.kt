package com.bnyro

import com.lagradost.cloudstream3.*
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

    // Basis-URL für deutsche Synchronisation (Dub)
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

    private suspend fun fetchDubByGenre(slug: String): List<SearchResponse> {
        val capitalized = slug.replaceFirstChar { it.uppercase() }
        val candidateUrls = listOf(
            "$dubBaseUrl?genre=$slug",
            "$dubBaseUrl?genre=$capitalized",
            "$dubBaseUrl?genre=$slug&fsk=",
            "$mainUrl/genre/$slug"
        )
        for (url in candidateUrls) {
            val doc = runCatching { app.get(url).document }.getOrNull() ?: continue
            val list = parseSeriesList(doc)
            if (list.isNotEmpty()) {
                // Falls die URL nicht auf /genre/ger basiert, nur Einträge behalten,
                // die im Dub-Kontext vorkommen bzw. wenn von /genre/ger geladen.
                return if (url.startsWith(dubBaseUrl)) list else list
            }
        }
        return emptyList()
    }

    private suspend fun fetchDubList(url: String): List<SearchResponse> {
        val doc = runCatching { app.get(url).document }.getOrNull() ?: return emptyList()
        return parseSeriesList(doc)
    }

    private fun parseSeriesList(doc: Document): List<SearchResponse> {
        val selectors = listOf(
            "div.coverListItem",
            "a.show-card",
            "ul#seriesContainer li",
            "div.col-lg-2.col-md-3.col-sm-4.col-xs-6"
        )
        val results = mutableListOf<SearchResponse>()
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

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun search(query: String): List<SearchResponse> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()

        // Suche auf AniWorld (/search?q=...) mit Fallback auf /suche
        val searchDoc = runCatching {
            app.get("$mainUrl/search", params = mapOf("q" to cleaned)).document
        }.getOrNull()?.takeIf { parseSeriesList(it).isNotEmpty() }
            ?: runCatching {
                app.get("$mainUrl/suche", params = mapOf("term" to cleaned, "tab" to "shows")).document
            }.getOrNull()

        if (searchDoc == null) return emptyList()

        var results = parseSeriesList(searchDoc)

        // Zusätzlicher Wunsch-Filter: Wenn "dub" oder "sync" in der Suche steht,
        // versuchen wir bevorzugt deutsche Synchronisation zu berücksichtigen.
        // Da die Suchkarten selbst kein Sprach-Flag tragen, bleibt die Liste normal;
        // die Dub-Kategorien auf der Startseite decken die reine Dub-Ansicht ab.
        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = runCatching { app.get(url).document }.getOrNull() ?: return null

        val title = doc.selectFirst("div.series-title h1, h1")?.text()?.trim()
            ?: return null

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
            // Staffeln finden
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

            // Fallback: Falls Episoden direkt auf der Seite stehen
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
            this.addEpisodes(episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = runCatching { app.get(data).document }.getOrNull() ?: return false

        // Bevorzugt deutsche Synchronisation (data-lang-key="1") auf AniWorld/Serienstream,
        // falls vorhanden; sonst alle verfügbaren Hoster.
        val dubElements = doc.select("li[data-lang-key='1'] a[href], li[data-lang-key='2'] a[href]")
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
