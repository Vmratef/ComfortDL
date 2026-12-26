package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicPlaylistsTest {

    @Test
    fun encodeDecode_preservesTrackOrderAndDeduplicates() {
        val list = listOf(
            MusicPlaylist(id = "p1", name = "Gym Mix", songIds = listOf("s3", "s1", "s2", "s1"), createdAt = 10L),
        )
        val decoded = MusicPlaylists.decode(MusicPlaylists.encode(list))
        assertEquals(1, decoded.size)
        assertEquals("Gym Mix", decoded[0].name)
        assertEquals(listOf("s3", "s1", "s2"), decoded[0].songIds)
    }

    @Test
    fun addRemoveMoveAndApplySongPlaylists_worksAsExpected() {
        val base = listOf(
            MusicPlaylist(id = "p1", name = "Chill", songIds = listOf("s1", "s2")),
            MusicPlaylist(id = "p2", name = "Drive", songIds = emptyList()),
        )
        val added = MusicPlaylists.addSongsToList(base, "p1", listOf("s3", "s2"))
        assertEquals(listOf("s1", "s2", "s3"), added[0].songIds)

        val moved = MusicPlaylists.moveSongInList(added, "p1", 2, 0)
        assertEquals(listOf("s3", "s1", "s2"), moved[0].songIds)

        val removed = MusicPlaylists.removeSongFromList(moved, "p1", "s1")
        assertEquals(listOf("s3", "s2"), removed[0].songIds)

        val reassigned = MusicPlaylists.applySongPlaylists(removed, "s2", setOf("p2"))
        assertEquals(listOf("s3"), reassigned[0].songIds)
        assertEquals(listOf("s2"), reassigned[1].songIds)
    }
}
