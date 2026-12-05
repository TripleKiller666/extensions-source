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

class QuickTagFilter :
    Filter.Select<String>(
        "人気タグ・パロディ (Quick Select)",
        QUICK_TAGS.map { it.first }.toTypedArray(),
    ) {
    fun isSelected() = state > 0
    fun toPathPair() = QUICK_TAGS[state].second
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

private val QUICK_TAGS = arrayOf(
    "指定なし (None)" to ("" to ""),
    "パロディ: オリジナル (Original)" to ("parody" to "オリジナル"),
    "パロディ: 東方Project" to ("parody" to "東方project"),
    "パロディ: 艦隊これくしょん" to ("parody" to "艦隊これくしょん-艦これ-"),
    "パロディ: ブルーアーカイブ" to ("parody" to "ブルーアーカイブ"),
    "パロディ: Fate/Grand Order" to ("parody" to "fate-grand-order"),
    "内容: フルカラー (Full Color)" to ("tag" to "full-color"),
    "内容: 単行本 (Tankoubon)" to ("tag" to "tankoubon"),
    "内容: 処女 (Virgin)" to ("tag" to "処女"),
    "内容: 巨乳 (Big Breasts)" to ("tag" to "big-breasts"),
    "内容: 中出し (Nakadashi)" to ("tag" to "nakadashi"),
    "内容: パイズリ (Paizuri)" to ("tag" to "paizuri"),
    "内容: 眼鏡 (Glasses)" to ("tag" to "glasses"),
    "内容: 制服 (Schoolgirl Uniform)" to ("tag" to "schoolgirl-uniform"),
)
