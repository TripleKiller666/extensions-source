package eu.kanade.tachiyomi.extension.ja.momonga

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** One taxonomy filter: [queryVar] is also the archive's first path segment, except for categories. */
class Term(val queryVar: String, val slug: String, val archivePath: String) {
    override fun equals(other: Any?) = other is Term && other.queryVar == queryVar && other.slug == slug
    override fun hashCode() = 31 * queryVar.hashCode() + slug.hashCode()
    override fun toString() = "$queryVar=$slug"
}

class ParsedSearch(val keyword: String, val terms: List<Term>)

/** Query parsing and URL building that don't need the source, so they can be unit-tested. */
object Routes {
    val TAXONOMIES = setOf("tag", "parody", "group", "cartoonist", "character")
    private val CATEGORIES = setOf("fanzine", "magazine")

    private val PREFIX_REGEX = Regex(
        """^(tag|内容|parody|原作|パロディ|character|キャラ|キャラクター|circle|group|サークル|artist|author|cartoonist|作者):(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val QUOTED = Regex("""["“”„「『]([^"“”„「」『』]+)["“”」』]""")
    private val TRANSLATION_SUFFIX = Regex("""^(.+?) \([^()]+\)$""")
    private val WHITESPACE = Regex("""\s+""")
    private val SLUG_SEPARATORS = Regex("""[\s/.]+""")
    private val SLUG_STRIPPED = Regex("""[^\p{L}\p{N}_-]""")
    private val SLUG_DASHES = Regex("""-{2,}""")

    fun prefixSegment(prefix: String): String? = when (prefix.lowercase(Locale.ROOT)) {
        "tag", "内容" -> "tag"
        "parody", "原作", "パロディ" -> "parody"
        "character", "キャラ", "キャラクター" -> "character"
        "circle", "group", "サークル" -> "group"
        "artist", "author", "cartoonist", "作者" -> "cartoonist"
        else -> null
    }

    /** Maps `tag:name` style input to its taxonomy segment and slug; `_` stands for a space. */
    fun parsePrefixedQuery(query: String): Pair<String, String>? {
        val match = PREFIX_REGEX.matchEntire(query.trim()) ?: return null
        val segment = prefixSegment(match.groupValues[1]) ?: return null
        val slug = slugify(match.groupValues[2].replace('_', ' '))
        return if (slug.isEmpty()) null else segment to slug
    }

    /** Approximates WordPress' sanitize_title, which the site uses for taxonomy slugs. */
    fun slugify(name: String): String = name.trim()
        .lowercase(Locale.ROOT)
        .replace(SLUG_SEPARATORS, "-")
        .replace(SLUG_STRIPPED, "")
        .replace(SLUG_DASHES, "-")
        .trim('-')

    fun termForSlug(segment: String, slug: String) = Term(segment, slug, "/$segment/${encode(slug)}/")

    /** Turns a remembered archive path such as `/parody/%e6%9d%b1/` into a [Term]. */
    fun termForPath(encodedPath: String): Term? {
        val parts = encodedPath.trim('/').split('/')
        return when {
            parts.size == 2 && parts[0] in TAXONOMIES -> Term(parts[0], decode(parts[1]), "/${parts[0]}/${parts[1]}/")
            parts.size == 1 && parts[0] in CATEGORIES -> Term("category_name", parts[0], "/${parts[0]}/")
            else -> null
        }
    }

    /**
     * Search bar syntax: `"quoted text"` searches titles, everything else is a tag. `_` stands for a space inside
     * a tag, `parody:` style prefixes pick another taxonomy, and remembered chip labels (looked up through
     * [knownPath], lower-cased) are recognised whole even with spaces. Input with no quotes and nothing
     * recognisable stays a plain keyword search, so global search keeps working.
     */
    fun parseSearch(query: String, knownPath: (String) -> String?): ParsedSearch {
        val quoted = QUOTED.findAll(query).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
        val words = QUOTED.replace(query, " ").trim().split(WHITESPACE).filter { it.isNotEmpty() }

        val terms = ArrayList<Term>()
        val unknown = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val match = (words.size downTo i + 1).firstNotNullOfOrNull { end ->
                knownPath(words.subList(i, end).joinToString(" ").lowercase(Locale.ROOT))
                    ?.let(::termForPath)?.let { it to end }
            }
            if (match != null) {
                terms.add(match.first)
                i = match.second
                continue
            }

            val word = words[i++]
            val prefixed = PREFIX_REGEX.matchEntire(word)
            if (prefixed != null) {
                val segment = prefixSegment(prefixed.groupValues[1])!!
                val name = prefixed.groupValues[2].replace('_', ' ')
                val known = knownPath(name.lowercase(Locale.ROOT))?.let(::termForPath)?.takeIf { it.queryVar == segment }
                val slug = slugify(name)
                when {
                    known != null -> terms.add(known)
                    slug.isNotEmpty() -> terms.add(termForSlug(segment, slug))
                }
                continue
            }

            val name = word.replace('_', ' ')
            val known = knownPath(name.lowercase(Locale.ROOT))?.let(::termForPath)
            if (known != null) terms.add(known) else unknown.add(name)
        }

        if (quoted.isEmpty() && terms.isEmpty()) return ParsedSearch(query.trim(), emptyList())
        unknown.mapNotNullTo(terms) { name -> slugify(name).takeIf { it.isNotEmpty() }?.let { termForSlug("tag", it) } }
        return ParsedSearch(quoted.joinToString(" "), terms.distinct())
    }

    /** Builds the narrowest URL for a keyword plus any number of taxonomy terms, combined as AND. */
    fun searchUrl(baseUrl: String, search: ParsedSearch, sort: Map<String, String>, page: Int): HttpUrl {
        val builder = baseUrl.toHttpUrl().newBuilder()
        if (search.keyword.isEmpty() && search.terms.size == 1) {
            builder.addEncodedPathSegments(search.terms[0].archivePath.trim('/')).addPage(page)
        } else {
            if (page > 1) builder.addPathSegments("page/$page/")
            if (search.keyword.isNotEmpty() || search.terms.isEmpty()) builder.addQueryParameter("s", search.keyword.ifEmpty { " " })
            // WordPress reads `a+b` as "has both"; a comma (either) is blocked by the site's firewall
            search.terms.groupBy { it.queryVar }.forEach { (queryVar, terms) ->
                builder.addEncodedQueryParameter(queryVar, terms.joinToString("+") { encode(it.slug) })
            }
        }
        sort.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    /** Turns a translated label like `東方Project (Touhou Project)` back into the original name. */
    fun stripTranslation(label: String): String = TRANSLATION_SUFFIX.matchEntire(label.trim())?.groupValues?.get(1) ?: label.trim()

    fun withTranslation(original: String, translation: String?): String = if (translation.isNullOrBlank() || translation.equals(original, ignoreCase = true)) {
        original
    } else {
        "$original ($translation)"
    }

    fun categoryUrl(baseUrl: String, segment: String, page: Int, sort: Map<String, String> = emptyMap()): HttpUrl = baseUrl.toHttpUrl().newBuilder()
        .addPathSegment(segment)
        .addPage(page)
        .apply { sort.forEach { (key, value) -> addQueryParameter(key, value) } }
        .build()

    /** The homepage has no pagination; a blank search is the site's only paginated newest-first feed. */
    fun latestUrl(baseUrl: String, page: Int, sort: Map<String, String> = emptyMap()): HttpUrl = searchUrl(baseUrl, ParsedSearch("", emptyList()), sort, page)

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun decode(value: String): String = URLDecoder.decode(value, "UTF-8")

    private fun HttpUrl.Builder.addPage(page: Int): HttpUrl.Builder = if (page > 1) addPathSegments("page/$page/") else addPathSegment("")
}
