import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "MomonGA"
    versionCode = 12
    contentWarning = ContentWarning.NSFW
    libVersion = "1.6"

    source {
        name = "momon:GA"
        lang = "ja"
        baseUrl = "https://momon-ga.com"
    }
}

// The @Source processor only sees the test sources in unit-test variants and fails; tests don't need its output
tasks.matching { it.name.startsWith("ksp") && it.name.endsWith("UnitTestKotlin") }.configureEach {
    enabled = false
}
