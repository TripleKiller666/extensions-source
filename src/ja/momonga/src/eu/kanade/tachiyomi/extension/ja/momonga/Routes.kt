package eu.kanade.tachiyomi.extension.ja.momonga

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.Locale

/** URL building that doesn't need the source, so it can be unit-tested. */
object Routes {
    private val PREFIX_REGEX = Regex(
        """^(tag|内容|parody|原作|パロディ|character|キャラ|キャラクター|circle|group|サークル|artist|author|cartoonist|作者):(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val TRANSLATION_SUFFIX = Regex("""^(.+?) \([^()]+\)$""")
    private val SLUG_SEPARATORS = Regex("""[\s/.]+""")
    private val SLUG_STRIPPED = Regex("""[^\p{L}\p{N}_-]""")
    private val SLUG_DASHES = Regex("""-{2,}""")

    /** Maps a search prefix such as `tag:` or `パロディ:` to the site's taxonomy path segment and a slug. */
    fun parsePrefixedQuery(query: String): Pair<String, String>? {
        val match = PREFIX_REGEX.matchEntire(query.trim()) ?: return null
        val slug = slugify(match.groupValues[2])
        if (slug.isEmpty()) return null

        val segment = when (match.groupValues[1].lowercase(Locale.ROOT)) {
            "tag", "内容" -> "tag"
            "parody", "原作", "パロディ" -> "parody"
            "character", "キャラ", "キャラクター" -> "character"
            "circle", "group", "サークル" -> "group"
            else -> "cartoonist"
        }
        return segment to slug
    }

    /** Approximates WordPress' sanitize_title, which the site uses for taxonomy slugs. */
    fun slugify(name: String): String = name.trim()
        .lowercase(Locale.ROOT)
        .replace(SLUG_SEPARATORS, "-")
        .replace(SLUG_STRIPPED, "")
        .replace(SLUG_DASHES, "-")
        .trim('-')

    /** Turns a translated chip label like `東方Project (Touhou Project)` back into the original tag name. */
    fun stripTranslation(label: String): String = TRANSLATION_SUFFIX.matchEntire(label.trim())?.groupValues?.get(1) ?: label.trim()

    fun withTranslation(original: String, translation: String?): String = if (translation.isNullOrBlank() || translation.equals(original, ignoreCase = true)) {
        original
    } else {
        "$original ($translation)"
    }

    fun archiveUrl(baseUrl: String, encodedPath: String, page: Int): HttpUrl = baseUrl.toHttpUrl().newBuilder()
        .addEncodedPathSegments(encodedPath.trim('/'))
        .addPage(page)
        .build()

    fun taxonomyUrl(baseUrl: String, segment: String, slug: String, page: Int): HttpUrl = baseUrl.toHttpUrl().newBuilder()
        .addPathSegment(segment)
        .addPathSegment(slug)
        .addPage(page)
        .build()

    fun categoryUrl(baseUrl: String, segment: String, page: Int): HttpUrl = baseUrl.toHttpUrl().newBuilder()
        .addPathSegment(segment)
        .addPage(page)
        .build()

    /** The homepage has no pagination; a blank search is the site's only paginated newest-first feed. */
    fun latestUrl(baseUrl: String, page: Int): HttpUrl = keywordUrl(baseUrl, " ", page)

    fun keywordUrl(baseUrl: String, query: String, page: Int): HttpUrl = baseUrl.toHttpUrl().newBuilder().apply {
        if (page > 1) addPathSegments("page/$page/")
        addQueryParameter("s", query)
    }.build()

    private fun HttpUrl.Builder.addPage(page: Int): HttpUrl.Builder = if (page > 1) addPathSegments("page/$page/") else addPathSegment("")
}
