package com.example.myapplication.data.v9.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabasePreflightV9Test {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testDb = "v9_database_preflight_test.db"
    private val testFile get() = context.getDatabasePath(testDb)

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test
    fun missingDatabaseIsAllowedForFreshRoomCreation() {
        context.deleteDatabase(testDb)
        assertEquals(DatabasePreflightV9.Result.FreshDatabase, DatabasePreflightV9.verify(context, testFile))
    }

    @Test
    fun validSchema11DatabasePassesReadOnlyChecks() {
        createProductionDatabase()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(11),
                DatabasePreflightV9.verify(context, testFile)
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }


    @Test
    fun validSchema12DatabasePassesReadOnlyChecksAndEmptyRecoveryCheck() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 12).close()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(12),
                DatabasePreflightV9.verify(context, testFile)
            )
            assertEquals(true, DatabasePreflightV9.isEmptySchema12(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun validSchema13DatabasePassesReadOnlyChecksAndEmptyRecoveryCheck() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 13).close()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(13),
                DatabasePreflightV9.verify(context, testFile)
            )
            assertEquals(true, DatabasePreflightV9.isEmptySchema13(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun validSchema14DatabasePassesReadOnlyChecksAndEmptyRecoveryCheck() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 14).close()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(14),
                DatabasePreflightV9.verify(context, testFile)
            )
            assertEquals(true, DatabasePreflightV9.isEmptySchema14(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun validSchema15DatabasePassesReadOnlyChecksAndEmptyRecoveryCheck() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 15).close()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(15),
                DatabasePreflightV9.verify(context, testFile)
            )
            assertEquals(true, DatabasePreflightV9.isEmptySchema15(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun validSchema16DatabasePassesReadOnlyChecksAndEmptyRecoveryCheck() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 16).close()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(16),
                DatabasePreflightV9.verify(context, testFile)
            )
            assertEquals(true, DatabasePreflightV9.isEmptySchema16(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun schemaIdentityMismatchIsRejectedBeforeRoomOpens() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            testFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL("UPDATE room_master_table SET identity_hash = 'unexpected' WHERE id = 42")
        database.close()

        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.ROOM_IDENTITY_HASH_MISMATCH),
                DatabasePreflightV9.verify(context, testFile)
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun foreignKeyViolationIsRejectedBeforeRoomOpens() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            testFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL(
            "INSERT INTO item_changes(itemId, changedAt, fieldName) VALUES(999999, 1, 'test')"
        )
        database.close()

        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.FOREIGN_KEY_VIOLATION),
                DatabasePreflightV9.verify(context, testFile)
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun unsupportedSchemaVersionIsRejected() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            testFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL("PRAGMA user_version = 17")
        database.close()

        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.UNSUPPORTED_SCHEMA_VERSION),
                DatabasePreflightV9.verify(context, testFile)
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun emptySchema11WithoutMarkerIsEligibleForInterruptedFirstCreateRecovery() {
        createProductionDatabase()
        try {
            assertEquals(true, DatabasePreflightV9.isEmptySchema11(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun nonEmptySchema11IsNotEligibleForMarkerlessRecovery() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            testFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL(
            """INSERT INTO items(
                tradeName, activeIngredient, strength, dosageForm, company, category,
                location, barcode, requiresPrescription, stripsPerBox, boxSalePrice,
                reorderLevel, isActive, createdAt, requiresExpiry
            ) VALUES('Existing data','','','','','',NULL,NULL,0,NULL,NULL,0,1,1,0)"""
        )
        database.close()

        try {
            assertEquals(false, DatabasePreflightV9.isEmptySchema11(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun zeroVersionEmptySqliteFileCanBeCompletedByRoom() {
        context.deleteDatabase(testDb)
        testFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(testFile, null).close()
        try {
            assertEquals(true, DatabasePreflightV9.isUninitializedEmptyFile(testFile))
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun invalidSqliteHeaderIsRejected() {
        context.deleteDatabase(testDb)
        testFile.parentFile?.mkdirs()
        testFile.writeText("not a SQLite database")
        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.SQLITE_HEADER_INVALID),
                DatabasePreflightV9.verify(context, testFile)
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun supportSQLiteFixturePersistsIntegrityViolationAfterReopen() {
        context.deleteDatabase(testDb)
        try {
            val supportDatabase = helper.createDatabase(testDb, 16)
            try {
                supportDatabase.execSQL(
                    "CREATE TABLE integrity_check_fixture (value INTEGER NOT NULL CHECK(value > 0))"
                )
                supportDatabase.execSQL("PRAGMA ignore_check_constraints = ON")
                supportDatabase.execSQL("INSERT INTO integrity_check_fixture(value) VALUES(0)")
                supportDatabase.execSQL("PRAGMA ignore_check_constraints = OFF")
            } finally {
                supportDatabase.close()
            }

            val readOnlyDatabase = SQLiteDatabase.openDatabase(
                testFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            )
            val integrityRows = try {
            val persistedValues = readOnlyDatabase.rawQuery(
                "SELECT value FROM integrity_check_fixture",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getLong(0))
                }
            }
            assertEquals(
                "CHECK fixture row must still exist with value 0 after reopening; actual: $persistedValues",
                listOf(0L),
                persistedValues
            )

            readOnlyDatabase.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
            } finally {
                readOnlyDatabase.close()
            }

            assertTrue(
                "SupportSQLiteDatabase fixture should persist CHECK violation after reopen; actual: $integrityRows",
                integrityRows.any { it.contains("CHECK constraint failed") }
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun integrityCheckFailureIsRejectedBeforeRoomOpens() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 16).close()

        val database = SQLiteDatabase.openDatabase(
            testFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            database.execSQL(
                "CREATE TABLE integrity_check_fixture (value INTEGER NOT NULL CHECK(value > 0))"
            )
            database.execSQL("PRAGMA ignore_check_constraints = ON")
            database.execSQL("INSERT INTO integrity_check_fixture(value) VALUES(0)")
            database.execSQL("PRAGMA ignore_check_constraints = OFF")
        } finally {
            database.close()
        }

        val readOnlyDatabase = SQLiteDatabase.openDatabase(
            testFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        )
        val integrityRows = try {
            val persistedValues = readOnlyDatabase.rawQuery(
                "SELECT value FROM integrity_check_fixture",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getLong(0))
                }
            }
            assertEquals(
                "CHECK fixture row must still exist with value 0 after reopening; actual: $persistedValues",
                listOf(0L),
                persistedValues
            )

            readOnlyDatabase.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }
        } finally {
            readOnlyDatabase.close()
        }
        assertTrue(
            "Fixture must fail PRAGMA integrity_check after reopening; actual: $integrityRows",
            integrityRows.any { it.contains("CHECK constraint failed") }
        )

        assertEquals(
            DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.SQLITE_INTEGRITY_CHECK_FAILED),
            DatabasePreflightV9.verify(context, testFile)
        )
        context.deleteDatabase(testDb)
    }

    @Test
    fun missingRequiredTableIsRejectedBeforeRoomOpens() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            testFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL("DROP TABLE item_changes")
        database.close()

        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.REQUIRED_TABLE_MISSING),
                DatabasePreflightV9.verify(context, testFile)
            )
        } finally {
            context.deleteDatabase(testDb)
        }
    }

    private fun createProductionDatabase() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 11).close()
    }
}
