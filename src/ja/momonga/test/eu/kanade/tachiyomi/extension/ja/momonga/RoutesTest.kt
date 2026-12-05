package eu.kanade.tachiyomi.extension.ja.momonga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Expected slugs and URLs were checked against momon-ga.com's own archive links.
class RoutesTest {
    private val base = "https://momon-ga.com"

    @Test
    fun slugifyMatchesSiteSlugs() {
        assertEquals("getsuyoubi-no-tawawa", Routes.slugify("Getsuyoubi no Tawawa"))
        assertEquals("艦隊これくしょん-艦これ", Routes.slugify("艦隊これくしょん -艦これ-"))
        assertEquals("ガールズパンツァー", Routes.slugify("ガールズ&パンツァー"))
        assertEquals("ラブライブ", Routes.slugify("ラブライブ!"))
        assertEquals("fate-grand-order", Routes.slugify("Fate/Grand Order"))
        assertEquals("アイドルマスター-シンデレラガールズ", Routes.slugify("アイドルマスター シンデレラガールズ"))
        assertEquals("big-breasts", Routes.slugify("  Big   Breasts "))
    }

    @Test
    fun prefixesMapToTaxonomies() {
        assertEquals("tag" to "glasses", Routes.parsePrefixedQuery("tag:glasses"))
        assertEquals("parody" to "東方project", Routes.parsePrefixedQuery("パロディ:東方Project"))
        assertEquals("character" to "ai-chan", Routes.parsePrefixedQuery("キャラ:ai-chan"))
        assertEquals("group" to "ちーまろん", Routes.parsePrefixedQuery("Circle:ちーまろん"))
        assertEquals("cartoonist" to "chee-maron", Routes.parsePrefixedQuery("artist:chee maron"))
        assertNull(Routes.parsePrefixedQuery("glasses"))
        assertNull(Routes.parsePrefixedQuery("tag:!!"))
        assertNull(Routes.parsePrefixedQuery("unknown:glasses"))
    }

    @Test
    fun translatedLabelsRoundTrip() {
        val label = Routes.withTranslation("東方Project", "Touhou Project")
        assertEquals("東方Project (Touhou Project)", label)
        assertEquals("東方Project", Routes.stripTranslation(label))
        assertEquals("big breasts", Routes.withTranslation("big breasts", null))
        assertEquals("Original", Routes.withTranslation("Original", "original"))
        assertEquals("plain query", Routes.stripTranslation(" plain query "))
    }

    @Test
    fun urls() {
        assertEquals("https://momon-ga.com/?s=%20", Routes.latestUrl(base, 1).toString())
        assertEquals("https://momon-ga.com/page/3/?s=%20", Routes.latestUrl(base, 3).toString())
        assertEquals("https://momon-ga.com/popularity/", Routes.categoryUrl(base, "popularity", 1).toString())
        assertEquals("https://momon-ga.com/trend/page/2/", Routes.categoryUrl(base, "trend", 2).toString())
        assertEquals("https://momon-ga.com/tag/glasses/page/2/", Routes.taxonomyUrl(base, "tag", "glasses", 2).toString())
        assertEquals(
            "https://momon-ga.com/group/%E3%81%A1%E3%83%BC%E3%81%BE%E3%82%8D%E3%82%93/",
            Routes.taxonomyUrl(base, "group", "ちーまろん", 1).toString(),
        )
        assertEquals(
            "https://momon-ga.com/group/%e3%81%a1/page/4/",
            Routes.archiveUrl(base, "/group/%e3%81%a1/", 4).toString(),
        )
        assertEquals("https://momon-ga.com/page/2/?s=glasses", Routes.keywordUrl(base, "glasses", 2).toString())
    }

    @Test
    fun dictionary() {
        assertEquals("Touhou Project", TagDictionary.translate("東方Project"))
        assertEquals("Reitaisai 15", TagDictionary.translate("例大祭15"))
        assertEquals("Autumn Reitaisai 4", TagDictionary.translate("秋季例大祭4"))
        assertEquals("Sunshine Creation 2016 Winter", TagDictionary.translate("サンクリ2016 Winter"))
        assertEquals("Comic Revolution 35", TagDictionary.translate("Cレヴォ35"))
        assertNull(TagDictionary.translate("ちーまろん"))
        assertEquals(false, TagDictionary.needsTranslation("big breasts"))
        assertEquals(true, TagDictionary.needsTranslation("巨乳"))
    }
}
