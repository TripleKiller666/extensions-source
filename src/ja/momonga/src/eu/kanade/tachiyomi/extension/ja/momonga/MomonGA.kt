package eu.kanade.tachiyomi.extension.ja.momonga

import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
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
import keiyoushi.network.post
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Element
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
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
    private val tagRoutes by lazy { StoredMap(PREF_TAG_ROUTES, 5000) }
    private val tagTranslations by lazy { StoredMap(PREF_TRANSLATIONS, 5000) }
    private val titleTranslations by lazy { StoredMap(PREF_TITLE_TRANSLATIONS, 5000) }

    // Romaji for circle/author names; a failed lookup is stored as FAILED_PREFIX + time so it's retried monthly
    private val nameRomaji by lazy { StoredMap(PREF_NAME_ROMAJI, 5000) }

    // An extension can't see the library, so these approximate "already seen"
    private val openedTitles by lazy { StoredMap(PREF_OPENED, 10000) }
    private val readTitles by lazy { StoredMap(PREF_READ, 10000) }

    // =============================== Browse ===============================

    override suspend fun getPopularManga(page: Int): MangasPage {
        val feed = preferences.getString(PREF_POPULAR_FEED, POPULAR_FEEDS[0].second)!!
        return parseMangaList(client.get(Routes.categoryUrl(baseUrl, feed, page), Fetch.DOCUMENT))
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = parseMangaList(client.get(Routes.latestUrl(baseUrl, page), Fetch.DOCUMENT))

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.toParams().orEmpty()
        val hide = HideOptions(
            opened = filters.firstInstanceOrNull<HideOpenedFilter>()?.state == true,
            read = filters.firstInstanceOrNull<HideReadFilter>()?.state == true,
        )

        val parsed = Routes.parseSearch(query, ::routeFor)
        val terms = parsed.terms.toMutableList()
        var keyword = parsed.keyword
        if (terms.isEmpty() && keyword.isNotEmpty()) {
            // A tapped translated chip whose route isn't remembered: search the original name
            val original = Routes.stripTranslation(keyword)
            if (original != keyword && TagDictionary.needsTranslation(original)) keyword = original
        }
        terms += drawerTerms(filters)

        if (keyword.isEmpty() && terms.isEmpty()) {
            val category = filters.firstInstance<CategoryFilter>().toUriPart()
            val url = when {
                category.isEmpty() -> Routes.latestUrl(baseUrl, page, sort)
                category in RANKINGS -> Routes.categoryUrl(baseUrl, category, page)
                else -> Routes.categoryUrl(baseUrl, category, page, sort)
            }
            return getListing(url, hide)
        }
        return getListing(Routes.searchUrl(baseUrl, ParsedSearch(keyword, terms.distinct()), sort, page), hide)
    }

    private fun drawerTerms(filters: FilterList): List<Term> {
        val terms = ArrayList<Term>()
        val types = filters.filterIsInstance<TaxonomyTypeFilter>()
        filters.filterIsInstance<TaxonomyQueryFilter>().forEachIndexed { index, field ->
            val name = field.state.trim()
            val segment = types.getOrNull(index)?.toUriPart() ?: return@forEachIndexed
            if (name.isNotEmpty()) termFor(segment, name)?.let(terms::add)
        }
        filters.firstInstanceOrNull<QuickTagFilter>()?.selectedQuery()?.let { quick ->
            val segment = Routes.parsePrefixedQuery(quick)?.first ?: return@let
            termFor(segment, quick.substringAfter(':').replace('_', ' '))?.let(terms::add)
        }
        return terms
    }

    private fun termFor(segment: String, name: String): Term? {
        routeFor(name.lowercase(Locale.ROOT))?.let(Routes::termForPath)?.takeIf { it.queryVar == segment }?.let { return it }
        return Routes.slugify(name).takeIf { it.isNotEmpty() }?.let { Routes.termForSlug(segment, it) }
    }

    private fun routeFor(label: String): String? = tagRoutes[label.lowercase(Locale.ROOT)]
        ?: tagRoutes[Routes.stripTranslation(label).lowercase(Locale.ROOT)]

    private suspend fun getListing(url: HttpUrl, hide: HideOptions): MangasPage {
        val response = client.get(url, Fetch.DOCUMENT, ensureSuccess = false)
        if (response.code == 404) {
            response.close()
            return MangasPage(emptyList(), false)
        }
        if (!response.isSuccessful) {
            response.close()
            throw Exception("HTTP error ${response.code}")
        }
        return parseMangaList(response, hide)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || !POST_PATH.matches(url.encodedPath)) return null

        val manga = SManga.create().apply { this.url = url.encodedPath }
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga
            .apply { initialized = true }
    }

    private class HideOptions(val opened: Boolean = false, val read: Boolean = false)

    private suspend fun parseMangaList(response: Response, hide: HideOptions = HideOptions()): MangasPage {
        val document = response.asJsoup()
        val postList = document.selectFirst("div.post-list")
            ?: return MangasPage(emptyList(), false)
        val hasNextPage = document.selectFirst("div.wp-pagenavi > a.nextpostslink") != null
        val blacklist = titleBlacklist()

        // The ranking pages repeat their list
        val seenUrls = HashSet<String>()
        val mangas = postList.select("> a").mapNotNull { element ->
            val href = element.absUrl("href")
            if (href.isEmpty() || !seenUrls.add(href)) return@mapNotNull null

            val titleText = element.selectFirst("span")?.text()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            if (blacklist.any { titleText.contains(it, ignoreCase = true) }) return@mapNotNull null

            SManga.create().apply {
                setUrlWithoutDomain(href)
                title = titleText
                thumbnail_url = element.selectFirst("div.post-list-image > img")?.imageUrl()
            }
        }.filterNot { (hide.opened && openedTitles[it.url] != null) || (hide.read && readTitles[it.url] != null) }

        if (titleMode() == TITLES_REPLACE) {
            val english = translateTitles(mangas.map { it.title })
            mangas.forEach { manga -> english[manga.title]?.let { manga.title = it } }
        }
        return MangasPage(mangas, hasNextPage)
    }

    private fun titleBlacklist(): List<String> = preferences.getString(PREF_TITLE_BLACKLIST, "").orEmpty()
        .split('\n', ',', '、').map { it.trim() }.filter { it.isNotEmpty() }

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
        if (fetchDetails) openedTitles.putAll(mapOf(chapterUrl to ""))

        val typeLinks = document.select("#post-category a").mapNotNull(::toTagLink)
        val groups = document.select("#post-tag > div.post-tag-table").map { div ->
            div.selectFirst("div.post-tag-title")?.text().orEmpty() to div.select("div.post-tags > a").mapNotNull(::toTagLink)
        }
        val nameLinks = groups.filter { it.first in NAME_GROUPS }.flatMap { it.second }
        val tagLinks = typeLinks + groups.filterNot { it.first in NAME_GROUPS }.flatMap { it.second }
        val tagNames = translateTags(tagLinks.map { it.name })
        val romaji = romanizeNames(nameLinks.map { it.name })

        val routes = HashMap<String, String>()
        fun label(link: TagLink, translations: Map<String, String>): String {
            val display = Routes.withTranslation(link.name, translations[link.name])
            routes[link.name.lowercase(Locale.ROOT)] = link.path
            routes[display.lowercase(Locale.ROOT)] = link.path
            return display
        }

        val originalTitle = document.selectFirst("#post-data > h1")?.text() ?: Routes.stripTranslation(manga.title)
        val details = SManga.create().apply {
            url = chapterUrl
            val descriptionBuilder = MarkdownDescription.Builder()
                .info(document.selectFirst("#post-number")?.text())
            val genres = LinkedHashSet<String>()
            typeLinks.mapTo(genres) { label(it, tagNames) }

            for ((group, links) in groups) {
                when (group) {
                    "サークル" -> artist = links.joinToString { label(it, romaji) }
                    "作者" -> author = links.joinToString { label(it, romaji) }
                    "内容" -> links.mapTo(genres) { label(it, tagNames) }
                    else -> {
                        val labels = links.map { label(it, tagNames) }
                        if (group.isNotEmpty()) descriptionBuilder.field(group, labels)
                        genres.addAll(labels)
                    }
                }
            }

            genre = genres.joinToString()
            description = descriptionBuilder.build()
            title = when (titleMode()) {
                TITLES_DETAILS -> Routes.withTranslation(originalTitle, translateTitles(listOf(originalTitle))[originalTitle])
                TITLES_REPLACE -> translateTitles(listOf(originalTitle))[originalTitle] ?: originalTitle
                else -> originalTitle
            }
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

    private fun titleMode() = preferences.getString(PREF_TITLE_TRANSLATION, TITLES_DETAILS)

    private fun nameFixes(): Map<String, String> = preferences.getString(PREF_NAME_FIXES, "").orEmpty()
        .split('\n').mapNotNull { line ->
            val original = line.substringBefore('=', "").trim()
            val fixed = line.substringAfter('=', "").trim()
            if (original.isEmpty() || fixed.isEmpty()) null else original to fixed
        }.toMap()

    /** English names for Japanese tags, per the tag translation setting. */
    private suspend fun translateTags(names: List<String>): Map<String, String> {
        val mode = preferences.getString(PREF_TRANSLATION, TRANSLATION_DICTIONARY)
        if (mode == TRANSLATION_OFF) return emptyMap()

        val fixes = nameFixes()
        val result = HashMap<String, String>()
        val missing = ArrayList<String>()
        for (name in names.distinct().filter(TagDictionary::needsTranslation)) {
            val known = fixes[name] ?: TagDictionary.translate(name) ?: tagTranslations[name]
            if (known != null) result[name] = known else missing.add(name)
        }

        if (mode == TRANSLATION_ONLINE && missing.isNotEmpty()) {
            val online = translateOnline(missing)
            tagTranslations.putAll(online)
            result.putAll(online)
        }
        return result
    }

    /** Romaji for circle and author names: user fixes win, lookups are remembered, failures retried monthly. */
    private suspend fun romanizeNames(names: List<String>): Map<String, String> {
        if (!preferences.getBoolean(PREF_ROMANIZE_NAMES, true)) return emptyMap()

        val fixes = nameFixes()
        val now = System.currentTimeMillis()
        val result = HashMap<String, String>()
        val missing = ArrayList<String>()
        for (name in names.distinct().filter(TagDictionary::needsTranslation)) {
            val fixed = fixes[name] ?: TagDictionary.translate(name)
            val stored = nameRomaji[name]
            when {
                fixed != null -> result[name] = fixed
                stored == null -> missing.add(name)
                !stored.startsWith(FAILED_PREFIX) -> result[name] = stored
                now - stored.removePrefix(FAILED_PREFIX).toLong() > RETRY_FAILED_MS -> missing.add(name)
            }
        }

        if (missing.isNotEmpty()) {
            val online = translateOnline(missing).filterValues { !TagDictionary.needsTranslation(it) }
            result.putAll(online)
            nameRomaji.putAll(missing.associateWith { online[it] ?: "$FAILED_PREFIX$now" })
        }
        return result
    }

    private suspend fun translateTitles(titles: List<String>): Map<String, String> {
        val result = HashMap<String, String>()
        val missing = ArrayList<String>()
        for (title in titles.distinct().filter(TagDictionary::needsTranslation)) {
            val known = titleTranslations[title]
            if (known != null) result[title] = known else missing.add(title)
        }
        if (missing.isNotEmpty()) {
            val online = translateOnline(missing)
            titleTranslations.putAll(online)
            result.putAll(online)
        }
        return result
    }

    /** Batch translation through Google's free endpoint; empty on any failure, the caller keeps the originals. */
    private suspend fun translateOnline(texts: List<String>): Map<String, String> = runCatching {
        val url = HttpUrl.Builder().scheme("https").host(TRANSLATE_HOST).addPathSegments("translate_a/single")
            .addQueryParameter("client", "gtx")
            .addQueryParameter("sl", "ja")
            .addQueryParameter("tl", "en")
            .addQueryParameter("dt", "t")
            .build()
        val body = FormBody.Builder().add("q", texts.joinToString("\n") { it.replace('\n', ' ') }).build()
        val json = translateClient.post(url, Headers.headersOf(), Fetch.XHR, body).use { it.body.string() }

        // Long lines can come back split into several segments, so rebuild the lines before matching them up
        val segments = jsonInstance.parseToJsonElement(json).jsonArray[0].jsonArray.map { it.jsonArray }
        val translated = segments.joinToString("") { it[0].text() }.split('\n')
        val originals = segments.joinToString("") { it[1].text() }.split('\n')
        if (translated.size != originals.size) return@runCatching emptyMap()

        originals.indices.mapNotNull { i ->
            val original = originals[i].trim()
            val english = translated[i].trim()
            if (original in texts && english.isNotEmpty()) original to english else null
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun JsonElement.text(): String = if (this is JsonNull) "" else jsonPrimitive.content

    private val translateClient by lazy { client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build() }

    // ================================ Pages ===============================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        readTitles.putAll(mapOf(chapter.url to ""))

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
        SortFilter(),
        Filter.Separator(),
        Filter.Header("タグ検索 (Tags combine with the search bar and each other)"),
        TaxonomyTypeFilter(1),
        TaxonomyQueryFilter(1),
        TaxonomyTypeFilter(2),
        TaxonomyQueryFilter(2),
        QuickTagFilter(quickTags()),
        Filter.Separator(),
        HideOpenedFilter(),
        HideReadFilter(),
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
            summary = "%s\nShows Japanese tags as \"東方Project (Touhou Project)\"; tapping still searches the original. " +
                "Online sends untranslated tag names to Google Translate. Applies when a title's details are refreshed."
        }.also(screen::addPreference)

        ListPreference(screen.context).apply {
            key = PREF_TITLE_TRANSLATION
            title = "タイトル翻訳 (Title translation)"
            entries = arrayOf("Off", "Details screen: 原題 (English title)", "Replace everywhere with English")
            entryValues = arrayOf(TITLES_OFF, TITLES_DETAILS, TITLES_REPLACE)
            setDefaultValue(TITLES_DETAILS)
            summary = "%s\nUses Google Translate (one request per page or title, then cached). Separate from tag " +
                "translation. Library entries keep their title until refreshed."
        }.also(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = PREF_ROMANIZE_NAMES
            title = "サークル・作者のローマ字 (Romaji for circles and authors)"
            summary = "Shows \"ちーまろん (Chimaron)\". Each name is looked up online once and remembered; names that " +
                "couldn't be romanized are retried after 30 days."
            setDefaultValue(true)
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_NAME_FIXES
            title = "名前の修正 (Fix names)"
            summary = "One per line: original=replacement, e.g. フグタ家=Fuguta-ke. Wins over the dictionary and online " +
                "results for tags and names."
            dialogTitle = title
            setDefaultValue("")
            setOnBindEditTextListener { it.isSingleLine = false }
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_QUICK_TAGS
            title = "クイックタグ (Quick tags)"
            summary = "One per line: tag:, parody:, character:, circle:, artist: followed by the name, e.g. " +
                "parody:東方Project. Leave empty for none."
            dialogTitle = title
            setDefaultValue(DEFAULT_QUICK_TAGS.joinToString("\n"))
            setOnBindEditTextListener { it.isSingleLine = false }
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PREF_TITLE_BLACKLIST
            title = "非表示キーワード (Hide titles containing)"
            summary = "One keyword per line; titles containing any of them are hidden everywhere, e.g. AI生成."
            dialogTitle = title
            setDefaultValue("")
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
        private val NAME_GROUPS = setOf("サークル", "作者")

        private const val TRANSLATE_HOST = "translate.googleapis.com"
        private const val FAILED_PREFIX = "\u0000failed:"
        private const val RETRY_FAILED_MS = 30L * 24 * 60 * 60 * 1000

        private const val PREF_POPULAR_FEED = "popular_feed"
        private const val PREF_TRANSLATION = "tag_translation"
        private const val PREF_TITLE_TRANSLATION = "title_translation"
        private const val PREF_ROMANIZE_NAMES = "romanize_names"
        private const val PREF_NAME_FIXES = "name_fixes"
        private const val PREF_QUICK_TAGS = "quick_tags"
        private const val PREF_TITLE_BLACKLIST = "title_blacklist"
        private const val PREF_TAG_ROUTES = "tag_routes"
        private const val PREF_TRANSLATIONS = "tag_translations"
        private const val PREF_TITLE_TRANSLATIONS = "title_translations"
        private const val PREF_NAME_ROMAJI = "name_romaji"
        private const val PREF_OPENED = "opened_titles"
        private const val PREF_READ = "read_titles"

        private const val TRANSLATION_OFF = "off"
        private const val TRANSLATION_DICTIONARY = "dictionary"
        private const val TRANSLATION_ONLINE = "online"

        private const val TITLES_OFF = "off"
        private const val TITLES_DETAILS = "details"
        private const val TITLES_REPLACE = "replace"
    }
}
