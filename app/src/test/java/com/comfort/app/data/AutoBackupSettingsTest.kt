package com.comfort.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBackupSettingsTest {

    @Test
    fun autoBackupFilename_usesPrefixAndJsonSuffix() {
        val name = AutoBackupSettings.autoBackupFilename(1_700_000_000_000L)
        assertTrue(name.startsWith(AutoBackupSettings.AUTO_BACKUP_PREFIX))
        assertTrue(name.endsWith(AutoBackupSettings.AUTO_BACKUP_SUFFIX))
        assertTrue(AutoBackupSettings.isAutoBackupFilename(name))
        assertFalse(AutoBackupSettings.isAutoBackupFilename("comfort-backup-2026-12-26.json"))
        assertFalse(AutoBackupSettings.isAutoBackupFilename("notes.txt"))
    }

    @Test
    fun selectFilesToPrune_keepsNewestAndIgnoresManualFiles() {
        val files = listOf(
            "comfort-auto-backup-2026-12-01-0100.json" to 100L,
            "comfort-auto-backup-2026-12-08-0100.json" to 200L,
            "comfort-auto-backup-2026-12-15-0100.json" to 300L,
            "comfort-auto-backup-2026-12-22-0100.json" to 400L,
            "comfort-backup-2026-11-01.json" to 50L,
            "unrelated.txt" to 10L,
        )

        val pruned = AutoBackupSettings.selectFilesToPrune(files, keepCount = 2)
        assertEquals(
            listOf(
                "comfort-auto-backup-2026-12-08-0100.json",
                "comfort-auto-backup-2026-12-01-0100.json",
            ),
            pruned,
        )
    }

    @Test
    fun selectFilesToPrune_unlimitedKeepsEverything() {
        val files = listOf(
            "comfort-auto-backup-2026-12-01-0100.json" to 100L,
            "comfort-auto-backup-2026-12-08-0100.json" to 200L,
        )
        assertEquals(emptyList<String>(), AutoBackupSettings.selectFilesToPrune(files, keepCount = 0))
    }

    @Test
    fun friendlyFolderName_parsesPrimaryTreeUri() {
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FComfort%20Backups"
        assertEquals("Documents/Comfort Backups", AutoBackupSettings.friendlyFolderName(uri))
    }
}
