package com.comfort.app.ui.main

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySiteFilterTest {

    private fun download(id: String, url: String, dateAdded: Long = 1_000L) = DownloadEntity(
        id = id,
        url = url,
        title = "Title $id",
        thumbnailPath = null,
        status = DownloadStatus.FINISHED,
        progress = 1f,
        downloadedItems = 1,
        totalItems = 1,
        speedMbs = 0f,
        etaSeconds = 0L,
        errorMessage = null,
        dateAdded = dateAdded,
    )

    @Test
    fun summarizeLibrarySites_groupsAliasesAndSortsByCountThenName() {
        val items = listOf(
            download("1", "https://youtu.be/abc"),
            download("2", "https://www.youtube.com/watch?v=def"),
            download("3", "https://music.youtube.com/watch?v=ghi"),
            download("4", "https://twitter.com/user/status/1"),
            download("5", "https://x.com/user/status/2"),
            download("6", "https://instagr.am/p/123"),
            download("7", "https://www.instagram.com/reel/456"),
            download("8", "https://www.tiktok.com/@a/video/1"),
            download("9", ""),
        )

        val summary = summarizeLibrarySites(items)
        assertEquals(
            listOf(
                LibrarySiteSummary("YouTube", 3),
                LibrarySiteSummary("Instagram", 2),
                LibrarySiteSummary("X", 2),
                LibrarySiteSummary("TikTok", 1),
            ),
            summary,
        )
    }

    @Test
    fun toggleLibrarySiteSelection_keepsFirstSelectedFirstAndShiftsOnUnselect() {
        var picked = emptyList<String>()
        picked = toggleLibrarySiteSelection(picked, "YouTube")
        assertEquals(listOf("YouTube"), picked)

        picked = toggleLibrarySiteSelection(picked, "Instagram")
        assertEquals(listOf("YouTube", "Instagram"), picked)

        picked = toggleLibrarySiteSelection(picked, "TikTok")
        assertEquals(listOf("YouTube", "Instagram", "TikTok"), picked)

        picked = toggleLibrarySiteSelection(picked, "Instagram")
        assertEquals(listOf("YouTube", "TikTok"), picked)
    }

    @Test
    fun orderSitesForSheet_putsSelectedSitesFirstInPriorityOrder() {
        val summary = listOf(
            LibrarySiteSummary("YouTube", 10),
            LibrarySiteSummary("Instagram", 8),
            LibrarySiteSummary("TikTok", 5),
            LibrarySiteSummary("X", 2),
        )
        val ordered = orderSitesForSheet(summary, listOf("TikTok", "YouTube"))
        assertEquals(listOf("TikTok", "YouTube", "Instagram", "X"), ordered.map { it.name })
    }

    @Test
    fun filterAndOrderByLibrarySites_ordersBySelectedPriorityPreservingInnerOrder() {
        val items = listOf(
            download("yt_new", "https://youtu.be/new", dateAdded = 400L),
            download("ig_new", "https://www.instagram.com/p/new", dateAdded = 300L),
            download("x_item", "https://fxtwitter.com/u/status/9", dateAdded = 250L),
            download("yt_old", "https://www.youtube.com/watch?v=old", dateAdded = 200L),
            download("ig_old", "https://www.instagram.com/p/old", dateAdded = 100L),
        )

        assertEquals(
            listOf("yt_new", "ig_new", "x_item", "yt_old", "ig_old"),
            filterAndOrderByLibrarySites(items, emptyList()).map { it.id },
        )
        // Instagram selected last -> #1, YouTube -> #2; inner newest-first order preserved within each site
        assertEquals(
            listOf("ig_new", "ig_old", "yt_new", "yt_old"),
            filterAndOrderByLibrarySites(items, listOf("Instagram", "YouTube")).map { it.id },
        )
    }
}
