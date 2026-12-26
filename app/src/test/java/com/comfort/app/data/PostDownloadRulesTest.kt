package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostDownloadRulesTest {

    @Test
    fun encodeDecode_roundTripsAndSanitizesHosts() {
        val config = PostDownloadConfig(
            autoCompressEnabled = true,
            autoCompressMinMb = 50,
            autoCompressTargetHeight = 720,
            autoCompressReplaceOriginal = false,
            defaultImageFormat = ImageSaveFormat.JPG.storedValue.orEmpty(),
            siteRules = listOf(
                PostDownloadSiteRule(host = "https://www.twitter.com/user", imageFormat = ImageSaveFormat.PNG.storedValue),
                PostDownloadSiteRule(host = "pixiv.net", imageFormat = "", autoCompressEnabled = false),
            ),
        )
        val decoded = PostDownloadRules.decode(PostDownloadRules.encode(config))
        assertTrue(decoded.autoCompressEnabled)
        assertEquals(50, decoded.autoCompressMinMb)
        assertEquals(720, decoded.autoCompressTargetHeight)
        assertFalse(decoded.autoCompressReplaceOriginal)
        assertEquals(ImageSaveFormat.JPG.storedValue.orEmpty(), decoded.defaultImageFormat)
        assertEquals(listOf("pixiv.net", "x.com"), decoded.siteRules.map { it.host })
    }

    @Test
    fun resolveImageFormat_respectsPrecedenceAndExplicitKeepOriginal() {
        val config = PostDownloadConfig(
            defaultImageFormat = ImageSaveFormat.JPG.storedValue.orEmpty(),
            siteRules = listOf(
                PostDownloadSiteRule(host = "pixiv.net", imageFormat = ""),
                PostDownloadSiteRule(host = "instagram.com", imageFormat = ImageSaveFormat.WEBP.storedValue),
            ),
        )
        // Explicit per-download choice wins over everything
        assertEquals(
            ImageSaveFormat.PNG,
            PostDownloadRules.resolveImageFormat("https://instagram.com/p/123", ImageSaveFormat.PNG, config),
        )
        // Site rule overrides global default
        assertEquals(
            ImageSaveFormat.WEBP,
            PostDownloadRules.resolveImageFormat("https://www.instagram.com/p/123", ImageSaveFormat.ORIGINAL, config),
        )
        // Site rule "" explicitly keeps original even when global converts to JPG
        assertEquals(
            ImageSaveFormat.ORIGINAL,
            PostDownloadRules.resolveImageFormat("https://www.pixiv.net/artworks/1", ImageSaveFormat.ORIGINAL, config),
        )
        assertTrue(PostDownloadRules.siteExplicitlyKeepsOriginalImage("https://www.pixiv.net/artworks/1", config))
        // Unmatched site falls back to global default
        assertEquals(
            ImageSaveFormat.JPG,
            PostDownloadRules.resolveImageFormat("https://reddit.com/r/pics/1", ImageSaveFormat.ORIGINAL, config),
        )
    }

    @Test
    fun resolveVideoCompress_appliesGlobalThresholdAndSiteOverrides() {
        val config = PostDownloadConfig(
            autoCompressEnabled = true,
            autoCompressMinMb = 100,
            autoCompressTargetHeight = 720,
            siteRules = listOf(
                PostDownloadSiteRule(host = "youtube.com", autoCompressEnabled = false),
                PostDownloadSiteRule(host = "reddit.com", autoCompressMinMb = 25, autoCompressTargetHeight = 480),
            ),
        )
        val ytRule = PostDownloadRules.resolveVideoCompress("https://youtu.be/abc", config)
        assertFalse(ytRule.enabled)
        assertFalse(ytRule.matchesSize(500L * 1024 * 1024))

        val redditRule = PostDownloadRules.resolveVideoCompress("https://v.redd.it/xyz", config)
        assertTrue(redditRule.enabled)
        assertEquals(480, redditRule.targetHeight)
        assertTrue(redditRule.matchesSize(30L * 1024 * 1024))
        assertFalse(redditRule.matchesSize(20L * 1024 * 1024))

        val otherRule = PostDownloadRules.resolveVideoCompress("https://tiktok.com/@a/video/1", config)
        assertTrue(otherRule.enabled)
        assertEquals(720, otherRule.targetHeight)
        assertTrue(otherRule.matchesSize(100L * 1024 * 1024))
        assertFalse(otherRule.matchesSize(99L * 1024 * 1024))
    }
}
