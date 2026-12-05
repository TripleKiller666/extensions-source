package eu.kanade.tachiyomi.extension.ja.momonga

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstance
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Element
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MomonGA : KeiSource() {
    override val supportsLatest = true

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(permits = 2, period = 1.seconds)

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy年M月d日H時", Locale.ROOT)

    override suspend fun getPopularManga(page: Int): MangasPage = parseMangaList(client.get(pagedUrl("popularity", page), Fetch.DOCUMENT))

    override suspend fun getLatestUpdates(page: Int): MangasPage = parseMangaList(client.get(latestUrl(page), Fetch.DOCUMENT))

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val trimmedQuery = query.trim()
        val taxonomyType = filters.firstInstanceOrNull<TaxonomyTypeFilter>()?.toUriPart().orEmpty()
        val taxonomyQuery = filters.firstInstanceOrNull<TaxonomyQueryFilter>()?.state?.trim().orEmpty()
        val quickTag = filters.firstInstanceOrNull<QuickTagFilter>()

        val url = baseUrl.toHttpUrl().newBuilder().apply {
            when {
                trimmedQuery.isNotEmpty() -> {
                    // Tag chips on the details screen search by their text; route them to the archive the chip linked to
                    val cachedPath = tagRouteCache[trimmedQuery.lowercase(Locale.ROOT)]
                    val prefixedRoute = parsePrefixedQuery(trimmedQuery)

                    when {
                        cachedPath != null -> {
                            addEncodedPathSegments(cachedPath.trim('/'))
                            addPageSuffix(page)
                        }
                        prefixedRoute != null -> {
                            addPathSegment(prefixedRoute.first)
                            addPathSegment(prefixedRoute.second)
                            addPageSuffix(page)
                        }
                        else -> {
                            if (page > 1) addPathSegments("page/$page/")
                            addQueryParameter("s", trimmedQuery)
                        }
                    }
                }
                taxonomyQuery.isNotEmpty() -> {
                    val cachedPath = tagRouteCache[taxonomyQuery.lowercase(Locale.ROOT)]
                    if (cachedPath != null) {
                        addEncodedPathSegments(cachedPath.trim('/'))
                    } else {
                        addPathSegment(taxonomyType)
                        addPathSegment(taxonomyQuery.toSlug())
                    }
                    addPageSuffix(page)
                }
                quickTag != null && quickTag.isSelected() -> {
                    val (type, slug) = quickTag.toPathPair()
                    addPathSegment(type)
                    addPathSegment(slug)
                    addPageSuffix(page)
                }
                else -> return getCategoryList(filters.firstInstance<CategoryFilter>().toUriPart(), page)
            }
        }.build()

        return parseMangaList(client.get(url, Fetch.DOCUMENT))
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || !POST_PATH.matches(url.encodedPath)) return null

        val manga = SManga.create().apply { this.url = url.encodedPath }
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga
            .apply { initialized = true }
    }

    private fun HttpUrl.Builder.addPageSuffix(page: Int) {
        if (page > 1) addPathSegments("page/$page/") else addPathSegment("")
    }

    private suspend fun getCategoryList(segment: String, page: Int): MangasPage = if (segment.isEmpty()) {
        getLatestUpdates(page)
    } else {
        parseMangaList(client.get(pagedUrl(segment, page), Fetch.DOCUMENT))
    }

    private fun pagedUrl(segment: String, page: Int): HttpUrl = baseUrl.toHttpUrl().newBuilder().apply {
        addPathSegment(segment)
        addPageSuffix(page)
    }.build()

    // The homepage is a multi-section layout without pagination; a blank search is the site's only paginated newest-first feed
    private fun latestUrl(page: Int): HttpUrl = baseUrl.toHttpUrl().newBuilder().apply {
        if (page > 1) addPathSegments("page/$page/")
        addQueryParameter("s", " ")
    }.build()

    private fun parseMangaList(response: Response): MangasPage {
        val document = response.asJsoup()
        val postList = document.selectFirst("div.post-list")
            ?: return MangasPage(emptyList(), false)

        // The ranking pages repeat their list
        val seenUrls = HashSet<String>()
        val mangas = postList.select("> a").mapNotNull { element ->
            val href = element.absUrl("href")
            if (href.isEmpty() || !seenUrls.add(href)) return@mapNotNull null

            val titleText = element.selectFirst("span")?.text()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null

            SManga.create().apply {
                setUrlWithoutDomain(href)
                title = titleText
                thumbnail_url = element.selectFirst("div.post-list-image > img")?.imageUrl()
            }
        }

        val hasNextPage = document.selectFirst("div.wp-pagenavi > a.nextpostslink") != null
        return MangasPage(mangas, hasNextPage)
    }

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val response = client.get(getMangaUrl(manga), Fetch.DOCUMENT)
        val chapterUrl = response.request.url.encodedPath
        val document = response.asJsoup()

        val details = SManga.create().apply {
            url = chapterUrl
            val descriptionBuilder = MarkdownDescription.Builder()
                .info(document.selectFirst("#post-number")?.text())

            val allGenres = LinkedHashSet<String>()

            document.select("#post-tag > div.post-tag-table").forEach { div ->
                val tags = mutableListOf<String>()

                for (link in div.select("div.post-tags > a")) {
                    val tagText = link.text().trim()
                    if (tagText.isEmpty()) continue
                    tags.add(tagText)

                    val encodedPath = link.absUrl("href").toHttpUrlOrNull()?.encodedPath
                    if (!encodedPath.isNullOrEmpty() && encodedPath != "/") {
                        tagRouteCache[tagText.lowercase(Locale.ROOT)] = encodedPath
                    }
                }

                when (val label = div.selectFirst("div.post-tag-title")?.text().orEmpty()) {
                    "サークル" -> artist = tags.joinToString()
                    "作者" -> author = tags.joinToString()
                    "内容" -> allGenres.addAll(tags)
                    else -> {
                        if (label.isNotEmpty()) descriptionBuilder.field(label, tags)
                        allGenres.addAll(tags)
                    }
                }
            }

            genre = allGenres.joinToString()
            description = descriptionBuilder.build()
            title = document.selectFirst("#post-data > h1")?.text() ?: manga.title
            thumbnail_url = document.selectFirst("#post-hentai img")?.imageUrl()
            status = SManga.COMPLETED
            update_strategy = UpdateStrategy.ONLY_FETCH_ONCE
        }

        val chapter = SChapter.create().apply {
            name = "単一章"
            chapter_number = 1f
            url = chapterUrl
            date_upload = dateFormat.tryParseDateTime(document.selectFirst("#post-time")?.text(), ZONE)
        }

        return SMangaUpdate(details, listOf(chapter))
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()

        return document.select("#post-hentai img").mapNotNull { it.imageUrl() }
            .mapIndexed { index, imageUrl -> Page(index, imageUrl = imageUrl) }
    }

    override fun getFilterList(data: JsonElement?) = FilterList(
        CategoryFilter(),
        Filter.Separator(),
        Filter.Header("タグ・属性検索 (検索バーが空の時に有効)"),
        TaxonomyTypeFilter(),
        TaxonomyQueryFilter(),
        QuickTagFilter(),
    )

    private fun parsePrefixedQuery(query: String): Pair<String, String>? {
        val match = PREFIX_REGEX.matchEntire(query) ?: return null
        val value = match.groupValues[2].toSlug()
        if (value.isEmpty()) return null

        val segment = when (match.groupValues[1].lowercase(Locale.ROOT)) {
            "tag", "内容" -> "tag"
            "parody", "原作", "パロディ" -> "parody"
            "character", "キャラ", "キャラクター" -> "character"
            "circle", "group", "サークル" -> "group"
            "artist", "author", "作者" -> "cartoonist"
            else -> return null
        }
        return segment to value
    }

    private fun String.toSlug(): String = trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, "-")

    // Lazy-loaded images keep the real URL in a data-* attribute and an inline placeholder in src
    private fun Element.imageUrl(): String? = sequenceOf("data-src", "data-lazy-src", "data-original", "src")
        .map { absUrl(it) }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("data:") }

    companion object {
        private val POST_PATH = Regex("""/[a-z]+/mo\d+/?""")
        private val PREFIX_REGEX = Regex(
            """^(tag|内容|parody|原作|パロディ|character|キャラ|キャラクター|circle|group|サークル|artist|author|作者):(.+)$""",
            RegexOption.IGNORE_CASE,
        )
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val ZONE = ZoneId.of("Asia/Tokyo")
        private val tagRouteCache = ConcurrentHashMap<String, String>()
    }
}
