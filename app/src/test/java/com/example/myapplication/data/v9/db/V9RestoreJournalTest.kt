package com.example.myapplication.data.v9.db

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class V9RestoreJournalTest {
    private lateinit var dir: File
    private lateinit var db: File
    private lateinit var backup: File

    @Before fun setUp() {
        dir = Files.createTempDirectory("v9-restore-test").toFile()
        db = File(dir, "pharmacy_v9.db")
        backup = File(db.path + ".bak")
        db.writeText("valid:old-database")
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private val verifier: (File) -> Boolean = { it.isFile && it.readText().startsWith("valid:") }

    @Test fun preparedJournalWithoutSwap_keepsOriginalDatabase() {
        V9RestoreJournal.begin(db)

        V9RestoreJournal.recover(db, verifier)

        assertEquals("valid:old-database", db.readText())
        assertFalse(backup.exists())
        assertFalse(File(db.path + ".restore_journal").exists())
    }

    @Test fun interruptedAfterOldDatabaseMoved_restoresBackup() {
        V9RestoreJournal.begin(db)
        assertTrue(db.renameTo(backup))
        db.writeText("invalid:partially-installed-database")

        V9RestoreJournal.recover(db, verifier)

        assertEquals("valid:old-database", db.readText())
        assertFalse(backup.exists())
        assertFalse(File(db.path + ".restore_journal").exists())
    }

    @Test fun validButUncommittedNewDatabase_stillRollsBackToOriginal() {
        V9RestoreJournal.begin(db)
        assertTrue(db.renameTo(backup))
        db.writeText("valid:new-database")

        V9RestoreJournal.recover(db, verifier)

        assertEquals("valid:old-database", db.readText())
        assertFalse(backup.exists())
    }

    @Test fun interruptedDuringRecoveryCopy_retriesFromPreservedBackup() {
        V9RestoreJournal.begin(db)
        assertTrue(db.renameTo(backup))
        db.writeText("invalid:new-database")
        File(db.path + ".restore_recovery.tmp").writeText("partial")

        V9RestoreJournal.recover(db, verifier)

        assertEquals("valid:old-database", db.readText())
        assertFalse(backup.exists())
    }

    @Test fun committedRestore_keepsNewDatabaseAndCleansBackup() {
        V9RestoreJournal.begin(db)
        assertTrue(db.renameTo(backup))
        db.writeText("valid:new-database")
        V9RestoreJournal.markCommitted(db)

        V9RestoreJournal.recover(db, verifier)

        assertEquals("valid:new-database", db.readText())
        assertFalse(backup.exists())
        assertFalse(File(db.path + ".restore_journal").exists())
    }

    @Test fun restoreStartedWithoutPreviousDatabase_canRetryIfInterruptedBeforeInstall() {
        assertTrue(db.delete())

        V9RestoreJournal.begin(db)
        V9RestoreJournal.recover(db, verifier)

        assertFalse(db.exists())
        assertFalse(backup.exists())
        assertFalse(File(db.path + ".restore_journal").exists())
    }

    @Test fun restoreStartedWithoutPreviousDatabase_acceptsVerifiedInstalledDatabase() {
        assertTrue(db.delete())

        V9RestoreJournal.begin(db)
        db.writeText("valid:restored-database")
        V9RestoreJournal.recover(db, verifier)

        assertEquals("valid:restored-database", db.readText())
        assertFalse(File(db.path + ".restore_journal").exists())
    }

    @Test fun restoreStartedWithoutPreviousDatabase_preservesUnverifiedInstallInSafeMode() {
        assertTrue(db.delete())

        V9RestoreJournal.begin(db)
        db.writeText("invalid:partial-database")

        try {
            V9RestoreJournal.recover(db, verifier)
            fail("Expected safe mode")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().startsWith("E_SAFE_MODE:"))
        }

        assertTrue(db.exists())
        assertTrue(File(db.path + ".restore_journal").exists())
    }

    @Test fun backupWithoutJournal_entersSafeModeAndPreservesFiles() {
        assertTrue(db.renameTo(backup))
        db.writeText("valid:new-database")

        try {
            V9RestoreJournal.recover(db, verifier)
            fail("Expected safe mode")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().startsWith("E_SAFE_MODE:"))
        }

        assertTrue(backup.exists())
        assertTrue(db.exists())
    }
}
