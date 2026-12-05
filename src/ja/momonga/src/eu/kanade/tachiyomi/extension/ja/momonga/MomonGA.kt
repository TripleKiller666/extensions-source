package eu.kanade.tachiyomi.extension.ja.momonga

import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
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
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.jsonInstance
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonString
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Element
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Source
abstract class MomonGA :
    KeiSource(),
    ConfigurableSource {
    override val supportsLatest = true

    private val preferences: SharedPreferences by getPreferencesLazy()

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = addInterceptor(RetryInterceptor())
        .rateLimit(permits = 2, period = 1.seconds) { it.host != TRANSLATE_HOST }

    private val dateFormat = DateTimeFormatter.ofPattern("yyyy年M月d日H時", Locale.ROOT)

    // Tag chips search by their label, so remember which archive each label linked to. Persisted so taps keep
    // working after a restart for library entries whose details aren't fetched again.
    private val tagRoutes by lazy { StoredMap(PREF_TAG_ROUTES, MAX_ROUTES) }
    private val translations by lazy { StoredMap(PREF_TRANSLATIONS, MAX_TRANSLATIONS) }

    // ============================== Listing ===============================

    override suspend fun getPopularManga(page: Int): MangasPage {
        val feed = preferences.getString(PREF_POPULAR_FEED, POPULAR_FEEDS[0].second)!!
        return parseMangaList(client.get(Routes.categoryUrl(baseUrl, feed, page), Fetch.DOCUMENT))
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = parseMangaList(client.get(Routes.latestUrl(baseUrl, page), Fetch.DOCUMENT))

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isNotEmpty()) {
            routeFor(trimmedQuery)?.let { return getArchive(Routes.archiveUrl(baseUrl, it, page)) }
            Routes.parsePrefixedQuery(trimmedQuery)?.let { return getTaxonomy(it, page) }

            val original = Routes.stripTranslation(trimmedQuery)
            val keyword = if (original != trimmedQuery && TagDictionary.needsTranslation(original)) original else trimmedQuery
            return parseMangaList(client.get(Routes.keywordUrl(baseUrl, keyword, page), Fetch.DOCUMENT))
        }

        val taxonomyQuery = filters.firstInstanceOrNull<TaxonomyQueryFilter>()?.state?.trim().orEmpty()
        if (taxonomyQuery.isNotEmpty()) {
            routeFor(taxonomyQuery)?.let { return getArchive(Routes.archiveUrl(baseUrl, it, page)) }
            val segment = filters.firstInstance<TaxonomyTypeFilter>().toUriPart()
            return getArchive(Routes.taxonomyUrl(baseUrl, segment, Routes.slugify(taxonomyQuery), page))
        }

        filters.firstInstanceOrNull<QuickTagFilter>()?.selectedQuery()?.let { quick ->
            Routes.parsePrefixedQuery(quick)?.let { return getTaxonomy(it, page, quick.substringAfter(':')) }
        }

        val category = filters.firstInstance<CategoryFilter>().toUriPart()
        if (category.isEmpty()) return getLatestUpdates(page)
        return parseMangaList(client.get(Routes.categoryUrl(baseUrl, category, page), Fetch.DOCUMENT))
    }

    private suspend fun getTaxonomy(route: Pair<String, String>, page: Int, name: String? = null): MangasPage {
        val (segment, slug) = route
        val cached = name?.let(::routeFor)?.takeIf { it.startsWith("/$segment/") }
        val url = cached?.let { Routes.archiveUrl(baseUrl, it, page) } ?: Routes.taxonomyUrl(baseUrl, segment, slug, page)
        return getArchive(url)
    }

    private fun routeFor(label: String): String? = tagRoutes[label.lowercase(Locale.ROOT)]
        ?: tagRoutes[Routes.stripTranslation(label).lowercase(Locale.ROOT)]

    private suspend fun getArchive(url: HttpUrl): MangasPage {
        val response = client.get(url, Fetch.DOCUMENT, ensureSuccess = false)
        if (response.code == 404) {
            response.close()
            return MangasPage(emptyList(), false)
        }
        if (!response.isSuccessful) {
            response.close()
            throw Exception("HTTP error ${response.code}")
        }
        return parseMangaList(response)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || !POST_PATH.matches(url.encodedPath)) return null

        val manga = SManga.create().apply { this.url = url.encodedPath }
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga
            .apply { initialized = true }
    }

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

    // =============================== Details ==============================

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val response = client.get(getMangaUrl(manga), Fetch.DOCUMENT)
        val chapterUrl = response.request.url.encodedPath
        val document = response.asJsoup()

        val typeLinks = document.select("#post-category a").mapNotNull(::toTagLink)
        val groups = document.select("#post-tag > div.post-tag-table").map { div ->
            div.selectFirst("div.post-tag-title")?.text().orEmpty() to div.select("div.post-tags > a").mapNotNull(::toTagLink)
        }
        val allLinks = typeLinks + groups.flatMap { it.second }
        val translated = translate(allLinks.map { it.name })

        val routes = HashMap<String, String>()
        fun label(link: TagLink): String {
            val display = Routes.withTranslation(link.name, translated[link.name])
            routes[link.name.lowercase(Locale.ROOT)] = link.path
            routes[display.lowercase(Locale.ROOT)] = link.path
            return display
        }

        val details = SManga.create().apply {
            url = chapterUrl
            val descriptionBuilder = MarkdownDescription.Builder()
                .info(document.selectFirst("#post-number")?.text())
            val genres = LinkedHashSet<String>()
            typeLinks.mapTo(genres, ::label)

            for ((title, links) in groups) {
                when (title) {
                    // Names stay untranslated, but their routes are still remembered for search
                    "サークル" -> artist = links.onEach(::label).joinToString { it.name }
                    "作者" -> author = links.onEach(::label).joinToString { it.name }
                    "内容" -> links.mapTo(genres, ::label)
                    else -> {
                        val labels = links.map(::label)
                        if (title.isNotEmpty()) descriptionBuilder.field(title, labels)
                        genres.addAll(labels)
                    }
                }
            }

            genre = genres.joinToString()
            description = descriptionBuilder.build()
            title = document.selectFirst("#post-data > h1")?.text() ?: manga.title
            thumbnail_url = document.selectFirst("#post-hentai img")?.imageUrl()
            status = SManga.COMPLETED
            update_strategy = UpdateStrategy.ONLY_FETCH_ONCE
        }
        tagRoutes.putAll(routes)

        val chapter = SChapter.create().apply {
            name = "単一章"
            chapter_number = 1f
            url = chapterUrl
            date_upload = dateFormat.tryParseDateTime(document.selectFirst("#post-time")?.text(), ZONE)
        }

        return SMangaUpdate(details, listOf(chapter))
    }

    private class TagLink(val name: String, val path: String)

    private fun toTagLink(link: Element): TagLink? {
        val name = link.text().trim().takeIf { it.isNotEmpty() } ?: return null
        val path = link.absUrl("href").toHttpUrlOrNull()?.encodedPath?.takeIf { it != "/" } ?: return null
        return TagLink(name, path)
    }

    // ============================= Translation ============================

    /** Returns English names for the Japanese ones it can translate, per the user's translation setting. */
    private suspend fun translate(names: List<String>): Map<String, String> {
        val mode = preferences.getString(PREF_TRANSLATION, TRANSLATION_DICTIONARY)
        if (mode == TRANSLATION_OFF) return emptyMap()

        val result = HashMap<String, String>()
        val missing = ArrayList<String>()
        for (name in names.distinct().filter(TagDictionary::needsTranslation)) {
            val known = TagDictionary.translate(name) ?: translations[name]
            if (known != null) result[name] = known else missing.add(name)
        }

        if (mode == TRANSLATION_ONLINE && missing.isNotEmpty()) {
            // Optional extra; a failed lookup just leaves those names untranslated
            val online = runCatching { translateOnline(missing) }.getOrDefault(emptyMap())
            translations.putAll(online)
            result.putAll(online)
        }
        return result
    }

    private suspend fun translateOnline(names: List<String>): Map<String, String> {
        val url = HttpUrl.Builder().scheme("https").host(TRANSLATE_HOST)
            .addPathSegments("translate_a/single")
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", "ja")
            .addQueryParameter("tl", "en")
            .addQueryParameter("dt", "t")
            .addQueryParameter("q", names.joinToString("\n"))
            .build()
        val body = client.get(url, Fetch.XHR).use { it.body.string() }

        val wanted = names.toSet()
        return jsonInstance.parseToJsonElement(body).jsonArray[0].jsonArray.mapNotNull { segment ->
            val parts = segment.jsonArray
            val original = parts[1].jsonPrimitive.content.trim()
            val english = parts[0].jsonPrimitive.content.trim()
            if (original in wanted && english.isNotEmpty()) original to english else null
        }.toMap()
    }

    // ================================ Pages ===============================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()

        return document.select("#post-hentai img").mapNotNull { it.imageUrl() }
            .mapIndexed { index, imageUrl -> Page(index, imageUrl = imageUrl) }
    }

    // Lazy-loaded images keep the real URL in a data-* attribute and an inline placeholder in src
    private fun Element.imageUrl(): String? = sequenceOf("data-src", "data-lazy-src", "data-original", "src")
        .map { absUrl(it) }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("data:") }

    // =============================== Filters ==============================

    override fun getFilterList(data: JsonElement?) = FilterList(
        CategoryFilter(),
        Filter.Separator(),
        Filter.Header("タグ・属性検索 (検索バーが空の時に有効)"),
        TaxonomyTypeFilter(),
        TaxonomyQueryFilter(),
        QuickTagFilter(quickTags()),
    )

    private fun quickTags(): List<String> {
        val stored = preferences.getString(PREF_QUICK_TAGS, null) ?: return DEFAULT_QUICK_TAGS
        return stored.split('\n', ',', '、').map { it.trim() }.filter { Routes.parsePrefixedQuery(it) != null }
    }

    // ============================= Preferences ============================

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = PREF_POPULAR_FEED
            title = "人気タブの内容 (Popular tab feed)"
            entries = POPULAR_FEEDS.map { it.first }.toTypedArray()
            entryValues = POPULAR_FEEDS.map { it.second }.toTypedArray()
            setDefaultValue(POPULAR_FEEDS[0].second)
            summary = "%s"
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_TRANSLATION
            title = "タグ翻訳 (Tag translation)"
            entries = arrayOf("Off", "Built-in dictionary", "Dictionary + online translation")
            entryValues = arrayOf(TRANSLATION_OFF, TRANSLATION_DICTIONARY, TRANSLATION_ONLINE)
            setDefaultValue(TRANSLATION_DICTIONARY)
            summary = "%s\nShows Japanese tags as \"東方Project (Touhou Project)\". Online translation sends untranslated " +
                "tag names to Google Translate. Applies to titles when their details are refreshed."
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_QUICK_TAGS
            title = "クイックタグ (Quick tags)"
            summary = "One per line (or comma separated): tag:, parody:, character:, circle:, artist: followed by the " +
                "name, e.g. parody:東方Project. Leave empty for none."
            dialogTitle = title
            setDefaultValue(DEFAULT_QUICK_TAGS.joinToString("\n"))
            setOnBindEditTextListener { it.isSingleLine = false }
        }.also(screen::addPreference)
    }

    /** A size-capped map persisted as JSON in the source preferences; oldest entries are dropped first. */
    private inner class StoredMap(private val key: String, private val maxSize: Int) {
        private val map: LinkedHashMap<String, String> = runCatching {
            preferences.getString(key, null)?.parseAs<Map<String, String>>()
        }.getOrNull().orEmpty().let(::LinkedHashMap)

        @Synchronized
        operator fun get(name: String): String? = map[name]

        @Synchronized
        fun putAll(entries: Map<String, String>) {
            if (entries.all { (k, v) -> map[k] == v }) return
            entries.forEach { (k, v) ->
                map.remove(k)
                map[k] = v
            }
            while (map.size > maxSize) map.remove(map.keys.first())
            preferences.edit().putString(key, map.toMap().toJsonString()).apply()
        }
    }

    companion object {
        private val POST_PATH = Regex("""/[a-z]+/mo\d+/?""")
        private val ZONE = ZoneId.of("Asia/Tokyo")

        private const val TRANSLATE_HOST = "translate.googleapis.com"

        private const val PREF_POPULAR_FEED = "popular_feed"
        private const val PREF_TRANSLATION = "tag_translation"
        private const val PREF_QUICK_TAGS = "quick_tags"
        private const val PREF_TAG_ROUTES = "tag_routes"
        private const val PREF_TRANSLATIONS = "tag_translations"
        private const val MAX_ROUTES = 5000
        private const val MAX_TRANSLATIONS = 5000

        private const val TRANSLATION_OFF = "off"
        private const val TRANSLATION_DICTIONARY = "dictionary"
        private const val TRANSLATION_ONLINE = "online"
    }
}
