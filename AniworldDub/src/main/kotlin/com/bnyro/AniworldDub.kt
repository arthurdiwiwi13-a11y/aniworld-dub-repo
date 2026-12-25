package com.bnyro

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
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
        TvType.Anime, TvType.AnimeMovie, TvType.TvSeries, TvType.OVA
    )

    override val mainPage = mainPageOf(
        "ger_az" to "Alle Dub-Animes (A–Z)",
        "action" to "Action (Dub)",
        "adventure" to "Abenteuer (Dub)",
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
        val url = if (request.data == "ger_az") {
            "$mainUrl/animes?lang=ger&page=$page"
        } else {
            "$mainUrl/genre/${request.data}?lang=ger&page=$page"
        }

        val document = runCatching { app.get(url).document }.getOrNull()
            ?: return newHomePageResponse(request.name, emptyList())

        val items = parseCatalogCards(document)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    private fun parseCatalogCards(document: Document): List<SearchResponse> {
        val selectors = listOf(
            "a.show-card",
            "div.coverListItem a",
            "ul#seriesContainer li a",
            "div.col-lg-2 a",
            "a[href*=/anime/], a[href*=/filme/]"
        )
        val results = mutableListOf<SearchResponse>()
        val seenUrls = mutableSetOf<String>()

        for (selector in selectors) {
            val elements = document.select(selector)
            for (el in elements) {
                val result = el.toSearchResult() ?: continue
                if (seenUrls.add(result.url)) {
                    results.add(result)
                }
            }
            if (results.isNotEmpty()) break
        }
        return results
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = cleanUrl(this.attr("href")) ?: return null
        if (!href.contains("/anime/") && !href.contains("/filme/")) return null

        val img = this.selectFirst("img")
        val title = img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: this.selectFirst("h3, .title, .coverListItem")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: this.text().trim().takeIf { it.isNotBlank() }
            ?: return null

        val rawPoster = img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("data-original")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")?.takeIf { it.isNotBlank() }
        val posterUrl = rawPoster?.let { fixUrlNull(it) }

        val type = if (href.contains("/filme/")) TvType.AnimeMovie else TvType.Anime

        return newAnimeSearchResponse(title, href, type) {
            this.posterUrl = posterUrl
        }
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
        val objectRegex = Regex("""\{[^{}]*\}""")

        objectRegex.findAll(json).forEach { objMatch ->
            val obj = objMatch.value
            val nameMatch = Regex("""\"name\"\s*:\s*\"([^\"]+)\"""").find(obj)
            val urlMatch = Regex("""\"url\"\s*:\s*\"([^\"]+)\"""").find(obj)
            val posterMatch = Regex("""\"(?:poster|image|cover)\"\s*:\s*\"([^\"]+)\"""").find(obj)

            val rawName = nameMatch?.groupValues?.get(1)?.trim() ?: return@forEach
            val rawUrl = urlMatch?.groupValues?.get(1) ?: return@forEach
            val url = cleanUrl(rawUrl) ?: return@forEach
            if (rawName.isBlank() || !seenUrls.add(url)) return@forEach

            val poster = posterMatch?.groupValues?.get(1)?.let { cleanUrl(it) }
            val type = if (url.contains("/filme/")) TvType.AnimeMovie else TvType.Anime
            results.add(newAnimeSearchResponse(rawName, url, type) {
                this.posterUrl = poster
            })
        }
        return results
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun search(query: String): List<SearchResponse> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()

        val doc = runCatching {
            app.get("$mainUrl/suche", params = mapOf("term" to cleaned, "tab" to "shows")).document
        }.getOrNull()

        if (doc != null) {
            val fromHtml = parseCatalogCards(doc)
            if (fromHtml.isNotEmpty()) return fromHtml
        }

        val response = runCatching {
            app.get("$mainUrl/api/search/suggest", params = mapOf("term" to cleaned)).text
        }.getOrNull() ?: return emptyList()
        return parseSuggestApi(response)
    }

    override suspend fun load(url: String): LoadResponse? {
        val fixedUrl = cleanUrl(url) ?: return null
        val document = runCatching { app.get(fixedUrl).document }.getOrNull() ?: return null

        val metaContainer = document.selectFirst(".show-header-wrapper .container-fluid > div")
            ?: document.selectFirst("h1")?.parent()
            ?: document

        val title = document.selectFirst("h1")?.text()?.trim()
            ?: metaContainer.selectFirst("h1")?.text()?.trim()
            ?: return null

        val poster = fixUrlNull(
            metaContainer.selectFirst("img")?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: metaContainer.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }
                ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        )
        val year = metaContainer.selectFirst("h1 + p > a")?.text()?.toIntOrNull()
        val description = metaContainer.select(".description-text").text().trim()
            .ifBlank { document.selectFirst("meta[name=description]")?.attr("content")?.trim() }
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
            val seasonLinks = document.select("#season-nav ul > li a, a[href*=/staffel-]")
                .mapNotNull { cleanUrl(it.attr("href")) }
                .distinct()

            for (seasonUrl in seasonLinks) {
                val seasonNumber = Regex("staffel-(\\d+)").find(seasonUrl)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val seasonDoc = runCatching { app.get(seasonUrl).document }.getOrNull() ?: continue

                val rows = seasonDoc.select(".episode-section .episode-row, tr.episode-row")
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
                        .takeIf { it.isNotBlank() }
                        ?: row.selectFirst(".episode-title-ger, .episode-title-eng, h3, strong")?.text()?.trim()
                        ?: "Episode $epNum"

                    episodes.add(newEpisode(epHref) {
                        this.name = epTitle
                        this.season = seasonNumber
                        this.episode = epNum
                        this.posterUrl = poster
                    })
                }
            }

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

    private fun isGermanDubElement(el: Element): Boolean {
        val langKey = el.attr("data-lang-key").trim()
        if (langKey.isNotEmpty()) {
            return langKey == "1"
        }

        val label = (
            el.attr("data-language-label") + " " +
            el.attr("data-language") + " " +
            el.attr("data-lang") + " " +
            el.text()
            ).lowercase()

        if (label.isBlank()) return false

        // Untertitel, Englisch, Japanisch strikt ausschließen
        val isSubOrOther = label.contains("sub") ||
            label.contains("untertitel") ||
            label.contains("english") ||
            label.contains("eng ") ||
            label.contains("jap")
        if (isSubOrOther) return false

        // Nur deutsche Synchronisation zulassen
        return label.contains("ger dub") ||
            label.contains("german dub") ||
            label.contains("deutsch") ||
            label.contains("synchron") ||
            label == "ger" ||
            label.startsWith("ger ")
    }

    private suspend fun resolveStreamUrl(streamUrl: String): String {
        val response = runCatching { app.get(streamUrl) }.getOrNull() ?: return streamUrl
        val finalUrl = response.url
        if (finalUrl != streamUrl && !finalUrl.contains("/r?")) {
            return finalUrl
        }

        val html = response.text
        val patterns = listOf(
            Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""(?:window\.)?location(?:\.href|\.replace)?\s*[=(]\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""window\.open\(["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+http-equiv=["']refresh["'][^>]+content=["'][^"']*url=([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""data-(?:play-)?url=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        )

        for (pattern in patterns) {
            val match = pattern.find(html)?.groupValues?.getOrNull(1)?.trim()
            if (!match.isNullOrBlank() && !match.startsWith("javascript:", ignoreCase = true)) {
                val fixed = cleanUrl(match)
                if (fixed != null && !fixed.contains("aniworld.to/r?")) {
                    return fixed
                }
            }
        }

        return finalUrl
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val fixedData = cleanUrl(data) ?: return false
        val document = runCatching { app.get(fixedData).document }.getOrNull() ?: return false

        var found = false
        val candidateUrls = mutableListOf<String>()

        // 1. Neue Stream-Buttons: strikt nur deutsche Synchronisation
        val playButtons = document.select("button[data-play-url]")
        val dubButtons = playButtons.filter { isGermanDubElement(it) }
        for (button in dubButtons) {
            val rawStreamUrl = button.attr("data-play-url")
            val streamUrl = cleanUrl(rawStreamUrl) ?: continue
            candidateUrls.add(streamUrl)
        }

        // 2. Fallback auf klassische Struktur: data-lang-key="1" (Ger Dub)
        if (candidateUrls.isEmpty()) {
            val oldDubLinks = document.select(
                "li[data-lang-key='1'] a[href], a[data-lang-key='1'][href], " +
                "li[data-lang-key='1'] button[data-play-url], button[data-lang-key='1'][data-play-url]"
            )
            for (el in oldDubLinks) {
                val rawUrl = el.attr("data-play-url").ifBlank { el.attr("href") }
                val href = cleanUrl(rawUrl) ?: continue
                candidateUrls.add(href)
            }
        }

        // 3. Kein Fallback auf ungefilterte Links, damit niemals Untertitel abgespielt werden
        for (streamUrl in candidateUrls.distinct()) {
            val resolvedUrl = resolveStreamUrl(streamUrl)
            runCatching {
                loadExtractor(resolvedUrl, fixedData, subtitleCallback) { link ->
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
