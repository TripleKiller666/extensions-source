package eu.kanade.tachiyomi.extension.ja.momonga

import eu.kanade.tachiyomi.source.model.Filter

class CategoryFilter :
    Filter.Select<String>(
        "カテゴリーグループ",
        CATEGORIES.map { it.first }.toTypedArray(),
    ) {
    fun toUriPart() = CATEGORIES[state].second
}

class SortFilter :
    Filter.Select<String>(
        "並び順 (Sort)",
        SORTS.map { it.first }.toTypedArray(),
    ) {
    fun toParams() = SORTS[state].second
}

class TaxonomyTypeFilter(number: Int) :
    Filter.Select<String>(
        "タグ$number 種別 (Tag $number type)",
        TAXONOMIES.map { it.first }.toTypedArray(),
    ) {
    fun toUriPart() = TAXONOMIES[state].second
}

class TaxonomyQueryFilter(number: Int) : Filter.Text("タグ$number 名前 (Tag $number name)")

/** Entries use the search prefix syntax, e.g. `parody:東方Project`, so users can edit them in settings. */
class QuickTagFilter(private val entries: List<String>) :
    Filter.Select<String>(
        "人気タグ・パロディ (Quick Select)",
        arrayOf("指定なし (None)") + entries,
    ) {
    fun selectedQuery(): String? = entries.getOrNull(state - 1)
}

class HideOpenedFilter : Filter.CheckBox("開いた作品を隠す (Hide titles I've opened)")

class HideReadFilter : Filter.CheckBox("読んだ作品を隠す (Hide titles I've read)")

private val CATEGORIES = arrayOf(
    "人気 (Popular)" to "popularity",
    "新着 (Latest)" to "",
    "同人誌 (Fanzine)" to "fanzine",
    "商業誌 (Magazine)" to "magazine",
    "急上昇 (Trending)" to "trend",
    "コメント指数 (Comments)" to "comments",
    "高評価 (Top Rated)" to "rated",
)

/** Ranking pages have their own fixed order and ignore these. */
val RANKINGS = setOf("popularity", "trend", "comments", "rated")

private val SORTS = arrayOf(
    "新着順 (Newest)" to emptyMap(),
    "古い順 (Oldest)" to mapOf("order" to "asc"),
    "タイトル順 (Title)" to mapOf("orderby" to "title", "order" to "asc"),
    "コメント数順 (Most comments)" to mapOf("orderby" to "comment_count"),
)

private val TAXONOMIES = arrayOf(
    "内容 (Tag)" to "tag",
    "パロディ (Parody)" to "parody",
    "サークル (Circle)" to "group",
    "作者 (Author)" to "cartoonist",
    "キャラクター (Character)" to "character",
)

val DEFAULT_QUICK_TAGS = listOf(
    "parody:オリジナル",
    "parody:東方Project",
    "parody:艦隊これくしょん -艦これ-",
    "parody:ブルーアーカイブ",
    "parody:Fate/Grand Order",
    "tag:full color",
    "tag:tankoubon",
    "tag:処女",
    "tag:big breasts",
    "tag:nakadashi",
    "tag:paizuri",
    "tag:glasses",
    "tag:schoolgirl uniform",
)

val POPULAR_FEEDS = arrayOf(
    "人気 (Popular)" to "popularity",
    "急上昇 (Trending)" to "trend",
    "高評価 (Top Rated)" to "rated",
    "コメント指数 (Comments)" to "comments",
)
