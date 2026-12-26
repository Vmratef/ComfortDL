package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryCollectionsTest {

    @Test
    fun normalizeName_trimsCollapsesWhitespaceAndRejectsBlank() {
        assertEquals("Anime Edits", LibraryCollections.normalizeName("  Anime   Edits \n"))
        assertNull(LibraryCollections.normalizeName("   "))
    }

    @Test
    fun encodeDecode_roundTripsAndDeduplicatesItems() {
        val input = listOf(
            LibraryCollection(id = "c1", name = "Comics", itemIds = listOf("a", "b", "a"), createdAt = 100L),
            LibraryCollection(id = "c2", name = "  Wallpapers ", itemIds = listOf("c"), createdAt = 200L),
        )
        val encoded = LibraryCollections.encode(input)
        val decoded = LibraryCollections.decode(encoded)
        assertEquals(2, decoded.size)
        assertEquals(listOf("a", "b"), decoded[0].itemIds)
        assertEquals("Wallpapers", decoded[1].name)
    }

    @Test
    fun addRemoveAndApplyItemCollections_updatesMembershipCleanly() {
        val base = listOf(
            LibraryCollection(id = "c1", name = "Comics", itemIds = listOf("d1")),
            LibraryCollection(id = "c2", name = "Clips", itemIds = emptyList()),
        )
        val added = LibraryCollections.addItemsToList(base, "c1", listOf("d1", "d2", "d3"))
        assertEquals(listOf("d1", "d2", "d3"), added[0].itemIds)

        val removed = LibraryCollections.removeItemsFromList(added, "c1", listOf("d2"))
        assertEquals(listOf("d1", "d3"), removed[0].itemIds)

        val assigned = LibraryCollections.applyItemCollections(removed, "d3", setOf("c2"))
        assertEquals(listOf("d1"), assigned[0].itemIds)
        assertEquals(listOf("d3"), assigned[1].itemIds)
    }
}
