package com.comfort.app.ui.main

import com.comfort.app.data.DownloadEntity
import com.comfort.app.data.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySiteFilterTest {

    private fun download(id: String, url: String) = DownloadEntity(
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
        dateAdded = 1_000L,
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
    fun filterByLibrarySites_supportsEmptySingleAndMultipleSelections() {
        val items = listOf(
            download("1", "https://youtu.be/abc"),
            download("2", "https://www.instagram.com/p/123"),
            download("3", "https://fxtwitter.com/u/status/9"),
        )

        assertEquals(listOf("1", "2", "3"), filterByLibrarySites(items, emptySet()).map { it.id })
        assertEquals(listOf("2"), filterByLibrarySites(items, setOf("Instagram")).map { it.id })
        assertEquals(listOf("1", "3"), filterByLibrarySites(items, setOf("YouTube", "X")).map { it.id })
    }
}
