package eu.kanade.tachiyomi.extension.ja.momonga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Expected slugs and URLs were checked against momon-ga.com's own archive links and query handling.
class RoutesTest {
    private val base = "https://momon-ga.com"
    private val known = mapOf(
        "東方project" to "/parody/%e6%9d%b1%e6%96%b9project/",
        "東方project (touhou project)" to "/parody/%e6%9d%b1%e6%96%b9project/",
        "big breasts" to "/tag/big-breasts/",
        "ちーまろん (chimaron)" to "/group/%e3%81%a1%e3%83%bc%e3%81%be%e3%82%8d%e3%82%93/",
        "同人誌 (doujinshi)" to "/fanzine/",
    )
    private fun parse(query: String) = Routes.parseSearch(query) { known[it] }
    private fun url(query: String, sort: Map<String, String> = emptyMap(), page: Int = 1) = Routes.searchUrl(base, parse(query), sort, page).toString()

    @Test
    fun slugifyMatchesSiteSlugs() {
        assertEquals("getsuyoubi-no-tawawa", Routes.slugify("Getsuyoubi no Tawawa"))
        assertEquals("艦隊これくしょん-艦これ", Routes.slugify("艦隊これくしょん -艦これ-"))
        assertEquals("ガールズパンツァー", Routes.slugify("ガールズ&パンツァー"))
        assertEquals("ラブライブ", Routes.slugify("ラブライブ!"))
        assertEquals("fate-grand-order", Routes.slugify("Fate/Grand Order"))
        assertEquals("big-breasts", Routes.slugify("  Big   Breasts "))
    }

    @Test
    fun prefixes() {
        assertEquals("tag" to "big-breasts", Routes.parsePrefixedQuery("tag:big_breasts"))
        assertEquals("parody" to "東方project", Routes.parsePrefixedQuery("パロディ:東方Project"))
        assertEquals("group" to "ちーまろん", Routes.parsePrefixedQuery("Circle:ちーまろん"))
        assertEquals("cartoonist" to "chee-maron", Routes.parsePrefixedQuery("artist:chee maron"))
        assertNull(Routes.parsePrefixedQuery("glasses"))
        assertNull(Routes.parsePrefixedQuery("tag:!!"))
    }

    @Test
    fun plainSearchesStayKeywordSearches() {
        assertEquals("https://momon-ga.com/?s=%E5%A7%89%20%E5%A6%B9", url("姉 妹"))
        assertEquals("https://momon-ga.com/page/2/?s=glasses", url("glasses", page = 2))
    }

    @Test
    fun singleTagUsesItsArchive() {
        assertEquals("https://momon-ga.com/parody/%e6%9d%b1%e6%96%b9project/", url("東方Project (Touhou Project)"))
        assertEquals("https://momon-ga.com/tag/glasses/page/3/", url("tag:glasses", page = 3))
        assertEquals("https://momon-ga.com/tag/big-breasts/?order=asc", url("big breasts", mapOf("order" to "asc")))
        assertEquals("https://momon-ga.com/fanzine/", url("同人誌 (Doujinshi)"))
    }

    @Test
    fun combinedSearch() {
        // Chip label kept whole, an underscore tag, an unknown bare word and a quoted keyword
        val parsed = parse("東方Project (Touhou Project) big_breasts glasses \"姉\"")
        assertEquals("姉", parsed.keyword)
        assertEquals(listOf("parody=東方project", "tag=big-breasts", "tag=glasses"), parsed.terms.map { it.toString() })
        assertEquals(
            "https://momon-ga.com/?s=%E5%A7%89&parody=%E6%9D%B1%E6%96%B9project&tag=big-breasts+glasses",
            url("東方Project (Touhou Project) big_breasts glasses \"姉\""),
        )
        assertEquals(
            "https://momon-ga.com/page/2/?group=%E3%81%A1%E3%83%BC%E3%81%BE%E3%82%8D%E3%82%93&tag=big-breasts&orderby=comment_count",
            url("ちーまろん (Chimaron) big_breasts", mapOf("orderby" to "comment_count"), page = 2),
        )
        assertEquals("https://momon-ga.com/?s=%E5%A7%89", url("「姉」"))
        assertEquals("https://momon-ga.com/?s=%E5%A7%89&category_name=fanzine", url("同人誌 (Doujinshi) \"姉\""))
    }

    @Test
    fun translatedLabels() {
        assertEquals("東方Project (Touhou Project)", Routes.withTranslation("東方Project", "Touhou Project"))
        assertEquals("東方Project", Routes.stripTranslation("東方Project (Touhou Project)"))
        assertEquals("Original", Routes.withTranslation("Original", "original"))
    }

    @Test
    fun otherUrls() {
        assertEquals("https://momon-ga.com/?s=%20", Routes.latestUrl(base, 1).toString())
        assertEquals("https://momon-ga.com/page/3/?s=%20&order=asc", Routes.latestUrl(base, 3, mapOf("order" to "asc")).toString())
        assertEquals("https://momon-ga.com/trend/page/2/", Routes.categoryUrl(base, "trend", 2).toString())
    }

    @Test
    fun dictionary() {
        assertEquals("Touhou Project", TagDictionary.translate("東方Project"))
        assertEquals("Reitaisai 15", TagDictionary.translate("例大祭15"))
        assertEquals("Sunshine Creation 2016 Winter", TagDictionary.translate("サンクリ2016 Winter"))
        assertNull(TagDictionary.translate("ちーまろん"))
        assertEquals(true, TagDictionary.needsTranslation("巨乳"))
        assertEquals(false, TagDictionary.needsTranslation("big breasts"))
    }
}
