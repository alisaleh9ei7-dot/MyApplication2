package com.example.myapplication.utils

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabasePreflightV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.V9RestoreJournal
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class BackupManagerV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "backup_manager_v9_test.db"
    private var database: PharmacyDatabaseV9? = null
    private var publishedCopy: File? = null

    @After
    fun tearDown() {
        BackupManager.rawRecoveryPublishForTest = null
        database?.close()
        database = null
        publishedCopy?.delete()
        publishedCopy = null
        context.deleteDatabase(dbName)
    }

    @Test
    fun restoreBackupV9_rollsBackToOldDatabaseWhenInstalledDatabaseVerificationFails() {
        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_verification_rollback")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())

        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val dbFile = isolatedContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val stagedDb = File(isolatedRoot, "staged_new_database.db")
        val stagedPrescriptions = File(isolatedRoot, "staged_prescriptions").apply { mkdirs() }
        val prescriptionsDir = File(isolatedRoot, "prescriptions")
        val imageUndoDir = File(isolatedRoot, "image_undo")
        val backupFile = File(dbFile.path + ".bak")
        val oldKey = "rollback-old-database"
        val newKey = "rollback-new-database"

        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok").delete()

        try {
            val original = PharmacyDatabaseV9.getDatabase(isolatedContext)
            original.openHelper.writableDatabase.execSQL(
                "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('$oldKey', 'original-value', NULL)"
            )
            PharmacyDatabaseV9.closeAndReset()

            // The staged database is valid V9/16, but contains different data.
            dbFile.copyTo(stagedDb, overwrite = true)
            SQLiteDatabase.openDatabase(
                stagedDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE
            ).use { staged ->
                staged.execSQL(
                    "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('$newKey', 'staged-value', NULL)"
                )
                assertTrue(staged.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst() && it.getString(0) == "ok" })
                assertTrue(DatabaseVerifierV9.verify(staged).isValid)
            }

            var installedVerifierWasInvoked = false
            val restored = BackupManager.swapDatabaseAndImages(
                stagedDb = stagedDb,
                stagedPrescriptions = stagedPrescriptions,
                dbFile = dbFile,
                walFile = File(dbFile.path + "-wal"),
                shmFile = File(dbFile.path + "-shm"),
                bakFile = backupFile,
                prescriptionsDir = prescriptionsDir,
                imageUndoDir = imageUndoDir,
                prepareSwap = { PharmacyDatabaseV9.closeAndReset() },
                closeDb = { PharmacyDatabaseV9.closeAndReset() },
                beforeSwap = { V9RestoreJournal.begin(dbFile) },
                verifyDb = {
                    installedVerifierWasInvoked = true
                    SQLiteDatabase.openDatabase(
                        dbFile.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READONLY
                    ).use { installed ->
                        installed.rawQuery(
                            "SELECT value FROM settings WHERE `key` = '$newKey'",
                            null
                        ).use { cursor ->
                            assertTrue("The staged database was not installed before verification", cursor.moveToFirst())
                            assertEquals("staged-value", cursor.getString(0))
                        }
                    }
                    false // Simulate a post-install verification rejection.
                },
                rollbackRestore = {
                    V9RestoreJournal.recover(dbFile) { candidate ->
                        if (!DatabasePreflightV9.hasValidSqliteHeader(candidate)) {
                            false
                        } else {
                            val preflight = DatabasePreflightV9.verify(isolatedContext, candidate)
                                as? DatabasePreflightV9.Result.VerifiedExisting
                            preflight?.schemaVersion == 16 &&
                                SQLiteDatabase.openDatabase(
                                    candidate.absolutePath,
                                    null,
                                    SQLiteDatabase.OPEN_READONLY
                                ).use { DatabaseVerifierV9.verify(it).isValid }
                        }
                    }
                    PharmacyDatabaseV9.markRestoredDatabaseVerified(isolatedContext)
                }
            )

            assertTrue("Post-install verifier was not invoked", installedVerifierWasInvoked)
            assertFalse("Restore should be rejected when installed DB verification fails", restored)
            assertFalse(backupFile.exists())
            assertFalse(File(dbFile.path + ".restore_journal").exists())
            assertFalse(File(dbFile.path + ".restore_committed").exists())
            assertFalse(File(dbFile.path + ".restore_rolled_back").exists())
            assertFalse(File(dbFile.path + ".restore_recovery.tmp").exists())
            assertFalse(File(dbFile.path + ".restore_failed").exists())

            val reopened = PharmacyDatabaseV9.getDatabase(isolatedContext)
            database = reopened
            val reopenedSqlite = reopened.openHelper.writableDatabase
            assertEquals(16, reopenedSqlite.version)
            reopenedSqlite.query(
                "SELECT value FROM settings WHERE `key` = '$oldKey'"
            ).use { cursor ->
                assertTrue("Original database data was not restored", cursor.moveToFirst())
                assertEquals("original-value", cursor.getString(0))
            }
            reopenedSqlite.query(
                "SELECT COUNT(*) FROM settings WHERE `key` = '$newKey'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            database = null
            isolatedRoot.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupV9_recoversWhenLiveDatabaseIsMissing() = runBlocking {
        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_restore_isolated")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())

        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val marker = File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok")
        val dbFile = isolatedContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val archive = File(isolatedContext.cacheDir, "v9_restore_missing_db_test.zip")

        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()
        archive.delete()

        try {
            val sourceDatabase = PharmacyDatabaseV9.getDatabase(isolatedContext)
            sourceDatabase.openHelper.writableDatabase.execSQL(
                "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('restore-round-trip', 'before', NULL)"
            )

            val backupUri = BackupManager.createBackupFromV9(
                appContext = isolatedContext,
                db = sourceDatabase,
                dbFile = dbFile,
                publish = { zip, _ ->
                    zip.copyTo(archive, overwrite = true)
                    Uri.fromFile(archive)
                }
            )
            assertNotNull("V9 backup creation failed", backupUri)

            sourceDatabase.openHelper.writableDatabase.execSQL(
                "UPDATE settings SET value = 'after' WHERE `key` = 'restore-round-trip'"
            )
            PharmacyDatabaseV9.closeAndReset()
            assertTrue(isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME))
            assertTrue(marker.isFile) // Simulate safe mode: marker remains but database is missing.

            assertTrue(
                "V9 restore from a missing live database failed",
                BackupManager.restoreBackupV9(isolatedContext, requireNotNull(backupUri))
            )

            val restored = PharmacyDatabaseV9.getDatabase(isolatedContext)
            database = restored
            restored.openHelper.writableDatabase.query(
                "SELECT value FROM settings WHERE `key` = 'restore-round-trip'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("before", cursor.getString(0))
            }
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            database = null
            isolatedRoot.deleteRecursively()
        }
    }


    @Test
    fun restoreBackupV9_recoversFromInvalidLiveDatabaseHeader() = runBlocking {
        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_invalid_header_restore")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())

        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val marker = File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok")
        val dbFile = isolatedContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val archive = File(isolatedContext.cacheDir, "v9_invalid_header_restore.zip")

        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()
        archive.delete()

        try {
            val sourceDatabase = PharmacyDatabaseV9.getDatabase(isolatedContext)
            sourceDatabase.openHelper.writableDatabase.execSQL(
                "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('invalid-header-restore', 'recovered', NULL)"
            )

            val backupUri = BackupManager.createBackupFromV9(
                appContext = isolatedContext,
                db = sourceDatabase,
                dbFile = dbFile,
                publish = { zip, _ ->
                    zip.copyTo(archive, overwrite = true)
                    Uri.fromFile(archive)
                }
            )
            assertNotNull("V9 backup creation failed", backupUri)
            PharmacyDatabaseV9.closeAndReset()

            // Keep the initialization marker, as it remains present in Safe Mode,
            // but make the live SQLite file impossible to open.
            dbFile.writeBytes("not a SQLite database".toByteArray(Charsets.US_ASCII))
            assertTrue(marker.isFile)
            assertTrue(archive.isFile)

            assertTrue(
                "V9 restore should recover from a live database with an invalid SQLite header",
                BackupManager.restoreBackupV9(isolatedContext, requireNotNull(backupUri))
            )

            val restored = PharmacyDatabaseV9.getDatabase(isolatedContext)
            database = restored
            assertEquals(16, restored.openHelper.writableDatabase.version)
            restored.openHelper.writableDatabase.query(
                "SELECT value FROM settings WHERE `key` = 'invalid-header-restore'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("recovered", cursor.getString(0))
            }
            assertTrue(marker.readText().contains("version=16"))
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            database = null
            isolatedRoot.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupV9_replacesExistingHealthyDatabaseAndCleansRestoreJournal() = runBlocking {
        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_existing_healthy_restore")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())

        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val marker = File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok")
        val dbFile = isolatedContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val archive = File(isolatedContext.cacheDir, "v9_existing_healthy_restore.zip")
        val backupValueKey = "healthy-live-restore"
        val backupValue = "value-from-backup"

        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()
        archive.delete()

        try {
            val liveDatabase = PharmacyDatabaseV9.getDatabase(isolatedContext)
            val liveSqlite = liveDatabase.openHelper.writableDatabase
            liveSqlite.execSQL(
                "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('$backupValueKey', '$backupValue', NULL)"
            )

            val backupUri = BackupManager.createBackupFromV9(
                appContext = isolatedContext,
                db = liveDatabase,
                dbFile = dbFile,
                publish = { zip, _ ->
                    zip.copyTo(archive, overwrite = true)
                    Uri.fromFile(archive)
                }
            )
            assertNotNull("V9 backup creation failed", backupUri)

            // Keep the live database valid but make its contents differ from the backup.
            liveSqlite.execSQL(
                "UPDATE settings SET value = 'value-in-live-database' WHERE `key` = '$backupValueKey'"
            )
            liveSqlite.execSQL(
                "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('live-only-after-backup', 'must-disappear', NULL)"
            )
            assertTrue(dbFile.isFile)
            assertTrue(archive.isFile)

            assertTrue(
                "V9 restore should replace an existing healthy database",
                BackupManager.restoreBackupV9(isolatedContext, requireNotNull(backupUri))
            )

            val restored = PharmacyDatabaseV9.getDatabase(isolatedContext)
            val restoredSqlite = restored.openHelper.writableDatabase
            assertEquals(16, restoredSqlite.version)
            restoredSqlite.query(
                "SELECT value FROM settings WHERE `key` = '$backupValueKey'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(backupValue, cursor.getString(0))
            }
            restoredSqlite.query(
                "SELECT COUNT(*) FROM settings WHERE `key` = 'live-only-after-backup'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }

            assertTrue(marker.isFile)
            assertTrue(marker.readText().contains("version=16"))
            assertFalse(File(dbFile.path + ".bak").exists())
            assertFalse(File(dbFile.path + ".restore_journal").exists())
            assertFalse(File(dbFile.path + ".restore_committed").exists())
            assertFalse(File(dbFile.path + ".restore_rolled_back").exists())
            assertFalse(File(dbFile.path + ".restore_recovery.tmp").exists())
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            archive.delete()
            isolatedRoot.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupV9_rejectsArchiveOverCopyLimitWithoutChangingLiveDatabase() {
        assertRejectedArchivePreservesLiveDatabase(
            scenario = "archive_over_copy_limit",
            archiveEntries = { liveDbFile, _ ->
                listOf(PharmacyDatabaseV9.DATABASE_NAME to liveDbFile.readBytes())
            },
            maxArchiveBytes = 64L
        )
    }

    @Test
    fun restoreBackupV9_rejectsMissingDatabaseAndUnexpectedEntriesWithoutChangingLiveDatabase() {
        assertRejectedArchivePreservesLiveDatabase("missing_database") { _, _ ->
            listOf("README.txt" to "not a database".toByteArray(Charsets.UTF_8))
        }

        assertRejectedArchivePreservesLiveDatabase("unexpected_entry") { liveDbFile, _ ->
            listOf(
                PharmacyDatabaseV9.DATABASE_NAME to liveDbFile.readBytes(),
                "README.txt" to "unexpected".toByteArray(Charsets.UTF_8)
            )
        }
    }

    @Test
    fun restoreBackupV9_rejectsDuplicateDatabaseAndUnsafePathWithoutChangingLiveDatabase() {
        assertRejectedArchivePreservesLiveDatabase("duplicate_database") { liveDbFile, _ ->
            val bytes = liveDbFile.readBytes()
            listOf(
                PharmacyDatabaseV9.DATABASE_NAME to bytes,
                PharmacyDatabaseV9.DATABASE_NAME to bytes
            )
        }

        assertRejectedArchivePreservesLiveDatabase("unsafe_path") { liveDbFile, _ ->
            listOf("../outside.db" to liveDbFile.readBytes())
        }
    }

    @Test
    fun restoreBackupV9_rejectsInvalidSqliteHeaderWithoutChangingLiveDatabase() {
        assertRejectedArchivePreservesLiveDatabase("invalid_archive_header") { _, _ ->
            listOf(
                PharmacyDatabaseV9.DATABASE_NAME to
                    "not a SQLite database".toByteArray(Charsets.US_ASCII)
            )
        }
    }

    @Test
    fun restoreBackupV9_rejectsUnsupportedSchemaVersionWithoutChangingLiveDatabase() {
        assertRejectedArchivePreservesLiveDatabase("unsupported_schema") { liveDbFile, workDir ->
            val unsupportedDb = File(workDir, "unsupported_schema.db")
            liveDbFile.copyTo(unsupportedDb, overwrite = true)
            SQLiteDatabase.openDatabase(
                unsupportedDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE
            ).use { sqlite ->
                sqlite.version = 10
            }
            val bytes = unsupportedDb.readBytes()
            assertTrue(unsupportedDb.delete())
            listOf(PharmacyDatabaseV9.DATABASE_NAME to bytes)
        }
    }

    /**
     * Builds a valid ZIP containing two STORED entries with the same name.
     * ZipOutputStream rejects duplicate names, so the test assembles the local
     * records and central directory from two one-entry archives.
     */
    private fun createZipWithDuplicateEntries(
        entries: List<Pair<String, ByteArray>>
    ): ByteArray {
        require(entries.size == 2 && entries[0].first == entries[1].first)

        fun singleEntryParts(name: String, bytes: ByteArray): Pair<ByteArray, ByteArray> {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                val crc = CRC32().apply { update(bytes) }
                val entry = ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = bytes.size.toLong()
                    compressedSize = bytes.size.toLong()
                    this.crc = crc.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }

            val archiveBytes = output.toByteArray()
            fun readU16(offset: Int): Int =
                (archiveBytes[offset].toInt() and 0xff) or
                    ((archiveBytes[offset + 1].toInt() and 0xff) shl 8)
            fun readU32(offset: Int): Long =
                (readU16(offset).toLong() or (readU16(offset + 2).toLong() shl 16))

            val nameLength = readU16(26)
            val extraLength = readU16(28)
            val compressedSize = readU32(18).toInt()
            val localEnd = 30 + nameLength + extraLength + compressedSize
            val centralEnd = archiveBytes.size - 22 // Empty ZIP comment.
            check(localEnd <= centralEnd)
            return archiveBytes.copyOfRange(0, localEnd) to
                archiveBytes.copyOfRange(localEnd, centralEnd)
        }

        val (firstLocal, firstCentral) = singleEntryParts(entries[0].first, entries[0].second)
        val (secondLocal, secondCentralOriginal) = singleEntryParts(entries[1].first, entries[1].second)
        val secondCentral = secondCentralOriginal.copyOf()
        // Central-directory header field at offset 42 is the local-header offset.
        val secondLocalOffset = firstLocal.size
        for (i in 0 until 4) {
            secondCentral[42 + i] = ((secondLocalOffset ushr (8 * i)) and 0xff).toByte()
        }

        val centralSize = firstCentral.size + secondCentral.size
        val localSize = firstLocal.size + secondLocal.size
        val end = ByteArray(22)
        fun writeU16(offset: Int, value: Int) {
            end[offset] = (value and 0xff).toByte()
            end[offset + 1] = ((value ushr 8) and 0xff).toByte()
        }
        fun writeU32(offset: Int, value: Int) {
            for (i in 0 until 4) {
                end[offset + i] = ((value ushr (8 * i)) and 0xff).toByte()
            }
        }
        writeU32(0, 0x06054b50)
        writeU16(4, 0)
        writeU16(6, 0)
        writeU16(8, 2)
        writeU16(10, 2)
        writeU32(12, centralSize)
        writeU32(16, localSize)
        writeU16(20, 0)

        return firstLocal + secondLocal + firstCentral + secondCentral + end
    }

    private fun assertRejectedArchivePreservesLiveDatabase(
        scenario: String,
        archiveEntries: (liveDbFile: File, workDir: File) -> List<Pair<String, ByteArray>>,
        maxArchiveBytes: Long? = null
    ) = runBlocking {
        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_reject_$scenario")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())

        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val dbFile = isolatedContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val archive = File(isolatedContext.cacheDir, "rejected_$scenario.zip")
        val sentinelKey = "rejected-archive-sentinel"
        val sentinelValue = "preserve-$scenario"

        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok").delete()

        try {
            val live = PharmacyDatabaseV9.getDatabase(isolatedContext)
            live.openHelper.writableDatabase.execSQL(
                "INSERT OR REPLACE INTO settings (`key`, value, description) VALUES ('$sentinelKey', '$sentinelValue', NULL)"
            )
            PharmacyDatabaseV9.closeAndReset()

            val entries = archiveEntries(dbFile, isolatedContext.cacheDir)
            if (entries.map { it.first }.distinct().size != entries.size) {
                archive.writeBytes(createZipWithDuplicateEntries(entries))
            } else {
                ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                    entries.forEach { (name, bytes) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
            }

            assertTrue(dbFile.isFile)
            if (maxArchiveBytes != null) {
                assertTrue("Fixture archive must exceed the injected limit", archive.length() > maxArchiveBytes)
            }
            val restoreAccepted = if (maxArchiveBytes == null) {
                BackupManager.restoreBackupV9(isolatedContext, Uri.fromFile(archive))
            } else {
                BackupManager.restoreBackupV9WithArchiveLimitForTest(
                    isolatedContext,
                    Uri.fromFile(archive),
                    maxArchiveBytes
                )
            }
            assertFalse("Invalid V9 archive should be rejected: $scenario", restoreAccepted)
            assertFalse(
                "Partial ZIP copy should be removed after rejection: $scenario",
                File(isolatedContext.cacheDir, "temp_restore_v9.zip").exists()
            )

            val reopened = PharmacyDatabaseV9.getDatabase(isolatedContext)
            reopened.openHelper.writableDatabase.query(
                "SELECT value FROM settings WHERE `key` = '$sentinelKey'"
            ).use { cursor ->
                assertTrue("Live database row disappeared for $scenario", cursor.moveToFirst())
                assertEquals(sentinelValue, cursor.getString(0))
            }
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            archive.delete()
            isolatedRoot.deleteRecursively()
        }
    }

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test
    fun restoreSchema11Backup_migratesTo15AndPreservesLegacyExpenseAndCashRows() = runBlocking {
        val legacyName = "backup_manager_v9_schema11_fixture.db"
        context.deleteDatabase(legacyName)
        val legacy = migrationHelper.createDatabase(legacyName, 11)
        legacy.execSQL(
            "INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(100,'Rent','Legacy',900,'ACTIVE')"
        )
        legacy.execSQL(
            "INSERT INTO cash_entries(entryDate,type,amount,note,status) VALUES(100,'CASH_OUT',900,'Legacy cash','ACTIVE')"
        )
        legacy.close()
        val legacyFile = context.getDatabasePath(legacyName)

        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_schema11_restore")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())
        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val archive = File(isolatedContext.cacheDir, "schema11_backup.zip")
        val marker = File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok")
        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()

        try {
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(PharmacyDatabaseV9.DATABASE_NAME))
                legacyFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            assertTrue(
                "Schema 11 backup should restore through migrations to the current schema",
                BackupManager.restoreBackupV9(isolatedContext, Uri.fromFile(archive))
            )
            val restored = PharmacyDatabaseV9.getDatabase(isolatedContext)
            database = restored
            assertEquals(16, restored.openHelper.writableDatabase.version)
            restored.openHelper.writableDatabase.query(
                "SELECT amount,status FROM expenses WHERE expenseId=1"
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals(900L, it.getLong(0))
                assertEquals("ACTIVE", it.getString(1))
            }
            restored.openHelper.writableDatabase.query(
                "SELECT amount,status,expenseId FROM cash_entries WHERE entryId=1"
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals(900L, it.getLong(0))
                assertEquals("ACTIVE", it.getString(1))
                assertTrue(it.isNull(2))
            }
            assertTrue(marker.readText().contains("version=16"))
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            database = null
            context.deleteDatabase(legacyName)
            isolatedRoot.deleteRecursively()
        }
    }

    @Test
    fun restoreSchema14Backup_migratesConfirmedPurchaseAndKeepsPostedLineImmutable() = runBlocking {
        val legacyName = "backup_manager_v9_schema14_purchase_fixture.db"
        context.deleteDatabase(legacyName)
        val expiryDay = LocalDate.of(2030, 1, 15).toEpochDay()
        val expectedMonthEnd = LocalDate.of(2030, 1, 31).toEpochDay()

        migrationHelper.createDatabase(legacyName, 14).apply {
            execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Restore Supplier',1,1)")
            execSQL("""INSERT INTO items(
                itemId,tradeName,activeIngredient,strength,dosageForm,company,category,
                requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES(1,'Restore Item','','','','','',0,0,1,1,1)""")
            execSQL("""INSERT INTO purchase_invoices(
                purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(1,1,'CONFIRMED',1,0,100,'restore-schema14-purchase',1,2)""")
            execSQL("""INSERT INTO purchase_lines(
                lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                expiryDate,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(1,1,1,1,1,0,100,0,$expiryDay,0,1,0,100,100,0)""")
            execSQL("""INSERT INTO batches(
                batchId,itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,qtyReceived,qtyRemaining,
                qtySupplierReturned,costRemaining,unitCost,costIsEstimated,salePrice,expiryDate,receivedAt,isSellable
            ) VALUES(1,1,1,'PURCHASE',1,NULL,1,1,0,100,100,0,200,$expiryDay,1,1)""")
            execSQL("""INSERT INTO stock_movements(
                movementId,movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef
            ) VALUES(1,2,'PURCHASE',1,1,1,100,'PUR-1')""")
            execSQL("""CREATE TRIGGER trg_v9_purchase_line_posted_immutable
                BEFORE UPDATE ON purchase_lines
                WHEN COALESCE((SELECT status FROM purchase_invoices WHERE purchaseId = OLD.purchaseId), '') <> 'DRAFT'
                BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_IMMUTABLE'); END""")
            close()
        }

        val legacyFile = context.getDatabasePath(legacyName)
        val isolatedRoot = File(context.cacheDir, "backup_manager_v9_schema14_restore")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())
        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val archive = File(isolatedContext.cacheDir, "schema14_purchase_backup.zip")
        val marker = File(isolatedContext.noBackupFilesDir, "pharmacy_v9.ok")

        PharmacyDatabaseV9.closeAndReset()
        isolatedContext.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()

        try {
            ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(PharmacyDatabaseV9.DATABASE_NAME))
                legacyFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }

            assertTrue(
                "Schema 14 backup with a confirmed purchase should restore through Room migrations",
                BackupManager.restoreBackupV9(isolatedContext, Uri.fromFile(archive))
            )

            val restored = PharmacyDatabaseV9.getDatabase(isolatedContext)
            database = restored
            val sqlite = restored.openHelper.writableDatabase
            assertEquals(16, sqlite.version)

            sqlite.query("SELECT expiryDate,lineTotal,paidQty FROM purchase_lines WHERE lineId=1").use {
                assertTrue(it.moveToFirst())
                assertEquals(expectedMonthEnd, it.getLong(0))
                assertEquals(100L, it.getLong(1))
                assertEquals(1L, it.getLong(2))
            }
            sqlite.query("SELECT qtyReceived,qtyRemaining,costRemaining,expiryDate FROM batches WHERE batchId=1").use {
                assertTrue(it.moveToFirst())
                assertEquals(1L, it.getLong(0))
                assertEquals(1L, it.getLong(1))
                assertEquals(100L, it.getLong(2))
                assertEquals(expectedMonthEnd, it.getLong(3))
            }
            sqlite.query("SELECT COUNT(*) FROM stock_movements WHERE type='PURCHASE' AND invoiceRef='PUR-1'").use {
                assertTrue(it.moveToFirst())
                assertEquals(1L, it.getLong(0))
            }

            var postedLineUpdateRejected = false
            try {
                sqlite.execSQL("UPDATE purchase_lines SET expiryDate = " + (expectedMonthEnd + 1) + " WHERE lineId=1")
            } catch (_: Exception) {
                postedLineUpdateRejected = true
            }
            assertTrue("Posted purchase-line protection must be active after restore", postedLineUpdateRejected)
        } finally {
            PharmacyDatabaseV9.closeAndReset()
            database = null
            context.deleteDatabase(legacyName)
            isolatedRoot.deleteRecursively()
        }
    }

    @Test
    fun createBackupV9_publishesVerifiedArchiveContainingOnlyV9Database() = runBlocking {
        context.deleteDatabase(dbName)
        val db = Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also { database = it }
        DatabaseTriggersV9.ensureTriggers(db.openHelper.writableDatabase)
        val dbFile = context.getDatabasePath(dbName)

        val result = BackupManager.createBackupFromV9(
            appContext = context,
            db = db,
            dbFile = dbFile,
            publish = { zip, name ->
                val copy = File(context.cacheDir, "published_$name")
                zip.copyTo(copy, overwrite = true)
                publishedCopy = copy
                Uri.parse("content://backup-test/$name")
            }
        )

        assertNotNull(result)
        val archive = requireNotNull(publishedCopy)
        assertTrue(archive.isFile && archive.length() > 0L)
        ZipFile(archive).use { zip ->
            val entries = mutableListOf<java.util.zip.ZipEntry>()
            val iterator = zip.entries()
            while (iterator.hasMoreElements()) entries += iterator.nextElement()
            assertEquals(1, entries.size)
            assertEquals(PharmacyDatabaseV9.DATABASE_NAME, entries.single().name)
            assertTrue(entries.single().size > 0L)
        }
    }

    @Test
    fun exportRawV9RecoveryCopy_copiesOnlyIsolatedFilesAndMarksArchiveUnverified() = runBlocking {
        val isolatedRoot = File(context.cacheDir, "raw_v9_recovery_export_isolated")
        isolatedRoot.deleteRecursively()
        assertTrue(isolatedRoot.mkdirs())
        val isolatedContext = isolatedDatabaseContext(isolatedRoot)
        val dbFile = isolatedContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        val dbBytes = byteArrayOf(1, 3, 5, 7, 9)
        val walBytes = byteArrayOf(2, 4, 6, 8)
        val shmBytes = byteArrayOf(11, 12, 13)
        dbFile.writeBytes(dbBytes)
        walFile.writeBytes(walBytes)
        shmFile.writeBytes(shmBytes)
        val originalModified = listOf(dbFile, walFile, shmFile).map { it.lastModified() }

        val archive = File(isolatedContext.cacheDir, "raw_recovery_export_test.zip")
        BackupManager.rawRecoveryPublishForTest = { zip, _ ->
            zip.copyTo(archive, overwrite = true)
            Uri.fromFile(archive)
        }

        try {
            val result = BackupManager.exportRawV9RecoveryCopy(isolatedContext)
            assertNotNull("Raw recovery export should return the isolated archive URI", result)
            assertTrue(archive.isFile && archive.length() > 0L)

            ZipFile(archive).use { zip ->
                val entries = mutableListOf<String>()
                val iterator = zip.entries()
                while (iterator.hasMoreElements()) entries += iterator.nextElement().name
                assertEquals(
                    setOf(
                        PharmacyDatabaseV9.DATABASE_NAME,
                        "${PharmacyDatabaseV9.DATABASE_NAME}-wal",
                        "${PharmacyDatabaseV9.DATABASE_NAME}-shm",
                        "RECOVERY_COPY_README.txt"
                    ),
                    entries.toSet()
                )
                assertTrue(zip.getInputStream(zip.getEntry(PharmacyDatabaseV9.DATABASE_NAME)).use { it.readBytes() }.contentEquals(dbBytes))
                assertTrue(zip.getInputStream(zip.getEntry("${PharmacyDatabaseV9.DATABASE_NAME}-wal")).use { it.readBytes() }.contentEquals(walBytes))
                assertTrue(zip.getInputStream(zip.getEntry("${PharmacyDatabaseV9.DATABASE_NAME}-shm")).use { it.readBytes() }.contentEquals(shmBytes))
                val warning = zip.getInputStream(zip.getEntry("RECOVERY_COPY_README.txt")).bufferedReader().use { it.readText() }
                assertTrue(warning.contains("unvalidated"))
                assertTrue(warning.contains("Do not import this archive using the normal V9 restore function"))
            }

            val sourceFiles = listOf(dbFile, walFile, shmFile)
            assertTrue(sourceFiles.map { it.lastModified() } == originalModified)
            assertTrue(dbFile.readBytes().contentEquals(dbBytes))
            assertTrue(walFile.readBytes().contentEquals(walBytes))
            assertTrue(shmFile.readBytes().contentEquals(shmBytes))
        } finally {
            BackupManager.rawRecoveryPublishForTest = null
            archive.delete()
            isolatedRoot.deleteRecursively()
        }
    }

    private fun isolatedDatabaseContext(root: File): Context {
        val databaseDir = File(root, "databases")
        val noBackupDir = File(root, "no_backup")
        val cacheDir = File(root, "cache")
        listOf(databaseDir, noBackupDir, cacheDir).forEach {
            check(it.mkdirs() || it.isDirectory)
        }

        return object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getApplicationContext(): Context = this

            override fun getDatabasePath(name: String): File =
                File(databaseDir, name).also { file ->
                    file.parentFile?.let { parent -> check(parent.mkdirs() || parent.isDirectory) }
                }

            override fun getNoBackupFilesDir(): File = noBackupDir

            override fun getCacheDir(): File = cacheDir

            override fun deleteDatabase(name: String): Boolean {
                val file = getDatabasePath(name)
                var deleted = true
                listOf(
                    file,
                    File(file.path + "-journal"),
                    File(file.path + "-wal"),
                    File(file.path + "-shm")
                ).forEach { candidate ->
                    if (candidate.exists() && !candidate.delete()) deleted = false
                }
                return deleted
            }
        }
    }
}
