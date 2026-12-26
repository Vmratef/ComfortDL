package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SiteProfilesTest {

    @Test
    fun normalizeHost_handlesUrlsSubdomainsAndAliases() {
        assertEquals("youtube.com", SiteProfiles.normalizeHost("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("youtube.com", SiteProfiles.normalizeHost("https://www.youtube.com/watch?v=123"))
        assertEquals("youtube.com", SiteProfiles.normalizeHost("m.youtube.com"))
        assertEquals("music.youtube.com", SiteProfiles.normalizeHost("https://music.youtube.com/watch?v=abc"))
        assertEquals("x.com", SiteProfiles.normalizeHost("https://twitter.com/user/status/1"))
        assertEquals("x.com", SiteProfiles.normalizeHost("https://vxtwitter.com/user/status/1"))
        assertEquals("instagram.com", SiteProfiles.normalizeHost("https://www.instagram.com/p/abc/"))
        assertNull(SiteProfiles.normalizeHost("not a host"))
        assertNull(SiteProfiles.normalizeHost(""))
    }

    @Test
    fun matchUrl_prefersExactSubdomainBeforeParentDomain() {
        val yt = SiteProfile(host = "youtube.com", videoQuality = VideoQuality.P1080.name)
        val ytm = SiteProfile(host = "music.youtube.com", videoQuality = VideoQuality.AUDIO_ONLY.name, audioFormat = AudioFormat.FLAC.name)
        val profiles = listOf(yt, ytm)

        assertEquals(ytm, SiteProfiles.matchUrl("https://music.youtube.com/watch?v=abc", profiles))
        assertEquals(yt, SiteProfiles.matchUrl("https://www.youtube.com/watch?v=abc", profiles))
        assertEquals(yt, SiteProfiles.matchUrl("https://youtu.be/abc", profiles))
        assertNull(SiteProfiles.matchUrl("https://vimeo.com/123", profiles))
    }

    @Test
    fun encodeDecode_roundTripsAndDropsEmptyProfiles() {
        val full = SiteProfile(
            host = "instagram.com",
            isPrivate = true,
            imageSaveFormat = ImageSaveFormat.WEBP.storedValue,
            filenameTemplate = "{poster_name} - {short_id}.{extension}",
        )
        val empty = SiteProfile(host = "reddit.com")
        val encoded = SiteProfiles.encode(listOf(full, empty))
        val decoded = SiteProfiles.decode(encoded)

        assertEquals(listOf(full), decoded)
    }
}
