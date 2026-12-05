package eu.kanade.tachiyomi.extension.ja.momonga

import eu.kanade.tachiyomi.source.model.Filter

class CategoryFilter :
    Filter.Select<String>(
        "カテゴリーグループ",
        CATEGORIES.map { it.first }.toTypedArray(),
    ) {
    fun toUriPart() = CATEGORIES[state].second
}

class TaxonomyTypeFilter :
    Filter.Select<String>(
        "タグ種別 (Taxonomy)",
        TAXONOMIES.map { it.first }.toTypedArray(),
    ) {
    fun toUriPart() = TAXONOMIES[state].second
}

class TaxonomyQueryFilter : Filter.Text("タグ名 / スラッグ (Tag / Slug)")

/** Entries use the search prefix syntax, e.g. `parody:東方Project`, so users can edit them in settings. */
class QuickTagFilter(private val entries: List<String>) :
    Filter.Select<String>(
        "人気タグ・パロディ (Quick Select)",
        arrayOf("指定なし (None)") + entries,
    ) {
    fun selectedQuery(): String? = entries.getOrNull(state - 1)
}

private val CATEGORIES = arrayOf(
    "人気 (Popular)" to "popularity",
    "新着 (Latest)" to "",
    "同人誌 (Fanzine)" to "fanzine",
    "商業誌 (Magazine)" to "magazine",
    "急上昇 (Trending)" to "trend",
    "コメント指数 (Comments)" to "comments",
    "高評価 (Top Rated)" to "rated",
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
