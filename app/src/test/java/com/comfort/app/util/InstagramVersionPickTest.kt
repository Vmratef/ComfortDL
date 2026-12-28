package com.comfort.app.util

import com.comfort.app.data.VideoQuality
import com.comfort.app.util.BackgroundBrowserExtractor.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A carousel video's version, as the quality setting asks (BackgroundBrowserExtractor.pickVersion),
 * plus URL classification and high-tier ABR settle rules. */
class InstagramVersionPickTest {
    // Portrait, as Instagram's are: the short side is the width.
    private val versions = listOf(
        Version("u480", 480, 852),
        Version("u1080", 1080, 1920),
        Version("u720", 720, 1280),
    )

    private fun pick(q: VideoQuality) = BackgroundBrowserExtractor.pickVersion(versions, q)?.url

    @Test fun bestTakesTheLargest() = assertEquals("u1080", pick(VideoQuality.BEST))

    @Test fun capTakesTheLargestUnderIt() {
        assertEquals("u720", pick(VideoQuality.P720))
        assertEquals("u1080", pick(VideoQuality.P2160))
        assertEquals("u480", pick(VideoQuality.P480))
    }

    @Test fun nothingUnderTheCapTakesTheSmallest() = assertEquals("u480", pick(VideoQuality.P360))

    @Test fun lowestTakesTheSmallest() = assertEquals("u480", pick(VideoQuality.LOWEST))

    @Test fun audioOnlyTakesTheSmallest() = assertEquals("u480", pick(VideoQuality.AUDIO_ONLY))

    @Test fun unknownSizesStillPick() {
        val noSizes = listOf(Version("a", 0, 0), Version("b", 640, 0))
        assertEquals("b", BackgroundBrowserExtractor.pickVersion(noSizes, VideoQuality.P720)?.url)
    }

    @Test fun noneIsNull() = assertNull(BackgroundBrowserExtractor.pickVersion(emptyList(), VideoQuality.BEST))

    @Test fun highTierDistinguishesLowBitrateFromHighTags() {
        assertFalse(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 250_000, rank = 250_000))
        assertFalse(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 900_000, rank = 900_000))
        assertTrue(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 1_500_000, rank = 1_500_000))
        assertFalse(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 0, rank = 36_000))
        assertTrue(BackgroundBrowserExtractor.isHighTierVideo(efgBitrate = 0, rank = 108_000))
    }
}
