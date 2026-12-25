package com.bnyro

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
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
        TvType.Anime, TvType.AnimeMovie, TvType.TvSeries, TvType.OVA
    )

    override val mainPage = mainPageOf(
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
        val url = "$mainUrl/genre/${request.data}"
        val document = runCatching { app.get(url).document }.getOrNull()
            ?: return newHomePageResponse(request.name, emptyList())

        // Neue V2-Struktur: Anime-Karten sind a.show-card
        val items = document.select("a.show-card").mapNotNull { it.toSearchResult() }

        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private fun cleanUrl(raw: String): String? {
        val cleaned = raw.replace("\\/", "/").replace("\\", "").trim()
        if (cleaned.isBlank()) return null
        return if (cleaned.startsWith("http")) cleaned
        else "$mainUrl/${cleaned.trimStart('/')}"
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = cleanUrl(this.attr("href")) ?: return null
        val title = this.selectFirst("img")?.attr("alt")?.trim()
            ?: this.text().trim().takeIf { it.isNotBlank() }
            ?: return null
        val posterUrl = this.selectFirst("img")?.attr("data-src")?.ifEmpty {
            this.selectFirst("img")?.attr("src")
        }
        val type = if (href.contains("/filme/")) TvType.AnimeMovie else TvType.Anime

        return newAnimeSearchResponse(title, href, type) {
            this.posterUrl = fixUrlNull(posterUrl)
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun search(query: String): List<SearchResponse> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()

        val response = runCatching {
            app.get("$mainUrl/suche", params = mapOf("term" to cleaned, "tab" to "shows")).document
        }.getOrNull() ?: return emptyList()

        return response.select(".results-group .card, .search-block .card").mapNotNull { it.toSearchResult() }
    }

    override suspend fun load(url: String): LoadResponse? {
        val fixedUrl = cleanUrl(url) ?: return null
        val document = runCatching { app.get(fixedUrl).document }.getOrNull() ?: return null

        val metaContainer = document.selectFirst(".show-header-wrapper .container-fluid > div")
            ?: document.selectFirst("h1")?.parent()
            ?: return null

        val title = metaContainer.selectFirst("h1")?.text()?.trim() ?: return null
        val poster = fixUrlNull(metaContainer.selectFirst("img")?.attr("data-src")
            ?: metaContainer.selectFirst("img")?.attr("src"))
        val year = metaContainer.selectFirst("h1 + p > a")?.text()?.toIntOrNull()
        val description = metaContainer.select(".description-text").text().trim()
        val genres = metaContainer.select("li.series-group:contains(Genre:) a").map { it.text() }
        val isMovie = fixedUrl.contains("/filme/")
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
            val seasonLinks = document.select("#season-nav ul > li a")
                .mapNotNull { cleanUrl(it.attr("href")) }
                .distinct()

            for (seasonUrl in seasonLinks) {
                val seasonNumber = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val seasonDoc = runCatching { app.get(seasonUrl).document }.getOrNull() ?: continue

                val rows = seasonDoc.select(".episode-section .episode-row")
                for (row in rows) {
                    val episodeLink = row.attr("onclick")
                        .substringAfter("=")
                        .trim('\'')
                        .takeIf { it.isNotBlank() }
                        ?: row.selectFirst("a[href*=/episode-]")?.attr("href")
                        ?: continue

                    val epHref = cleanUrl(episodeLink) ?: continue
                    val epNum = row.selectFirst(".episode-number-cell")?.text()
                        ?.filter { it.isDigit() }?.toIntOrNull()
                        ?: Regex("episode-(\\d+)").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                        ?: continue

                    val epTitle = row.select(".episode-title-cell > *")
                        .joinToString(" - ") { it.text().trim() }
                        .ifBlank { "Episode $epNum" }

                    episodes.add(newEpisode(epHref) {
                        this.name = epTitle
                        this.season = seasonNumber
                        this.episode = epNum
                        this.posterUrl = poster
                    })
                }
            }

            // Fallback für direkte Episoden-Links
            if (episodes.isEmpty()) {
                val anchors = document.select("a[href*=/episode-]")
                val seen = mutableSetOf<String>()
                for (a in anchors) {
                    val epHref = cleanUrl(a.attr("href")) ?: continue
                    if (!seen.add(epHref)) continue
                    val epNum = Regex("episode-(\\d+)").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                        ?: (episodes.size + 1)
                    episodes.add(newEpisode(epHref) {
                        this.name = a.text().trim().ifBlank { "Episode $epNum" }
                        this.season = 1
                        this.episode = epNum
                        this.posterUrl = poster
                    })
                }
            }
        }

        return newAnimeLoadResponse(title, fixedUrl, type) {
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
        val fixedData = cleanUrl(data) ?: return false
        val document = runCatching { app.get(fixedData).document }.getOrNull() ?: return false

        val playButtons = document.select("button[data-play-url]")
        if (playButtons.isEmpty()) return false

        playButtons.amap { button ->
            val rawStreamUrl = button.attr("data-play-url")
            val streamUrl = cleanUrl(rawStreamUrl) ?: return@amap

            // Nur deutsche Synchro berücksichtigen (oder alle, falls keine Sprache gesetzt)
            val language = button.attr("data-language-label")
            if (language.isNotBlank() && !language.contains("Deutsch", ignoreCase = true) &&
                !language.contains("Ger", ignoreCase = true)
            ) {
                return@amap
            }

            val providerName = button.attr("data-provider-name").ifBlank { "Hoster" }

            // WICHTIG: Redirect auflösen, bevor der Extractor aufgerufen wird
            val redirectedUrl = runCatching {
                app.get(streamUrl).url
            }.getOrNull() ?: streamUrl

            loadExtractor(redirectedUrl, fixedData, subtitleCallback) { link ->
                val fixedLink = runBlocking {
                    newExtractorLink(
                        source = providerName,
                        name = "$providerName [$language]",
                        url = link.url
                    ) {
                        referer = link.referer
                        quality = link.quality
                        type = link.type
                        headers = link.headers
                        extractorData = link.extractorData
                    }
                }
                callback.invoke(fixedLink)
            }
        }

        return true
    }
}

@CloudstreamPlugin
class AniworldDubPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AniworldDub())
    }
}
