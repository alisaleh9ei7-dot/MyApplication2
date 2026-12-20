package com.example.myapplication.data.v9.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabasePreflightV9Test {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testDb = "v9_database_preflight_test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test
    fun missingDatabaseIsAllowedForFreshRoomCreation() {
        context.deleteDatabase(testDb)
        // The preflight uses the production V9 filename, so remove that file for this isolated check.
        val productionFile = context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        try {
            assertEquals(DatabasePreflightV9.Result.FreshDatabase, DatabasePreflightV9.verify(context))
        } finally {
            productionFile.delete()
        }
    }

    @Test
    fun validSchema11DatabasePassesReadOnlyChecks() {
        createProductionDatabase()
        try {
            assertEquals(
                DatabasePreflightV9.Result.VerifiedExisting(11),
                DatabasePreflightV9.verify(context)
            )
        } finally {
            context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        }
    }

    @Test
    fun schemaIdentityMismatchIsRejectedBeforeRoomOpens() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL("UPDATE room_master_table SET identity_hash = 'unexpected' WHERE id = 42")
        database.close()

        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.ROOM_IDENTITY_HASH_MISMATCH),
                DatabasePreflightV9.verify(context)
            )
        } finally {
            context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        }
    }

    @Test
    fun foreignKeyViolationIsRejectedBeforeRoomOpens() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME).absolutePath,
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
                DatabasePreflightV9.verify(context)
            )
        } finally {
            context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        }
    }

    @Test
    fun unsupportedSchemaVersionIsRejected() {
        createProductionDatabase()
        val database = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        database.execSQL("PRAGMA user_version = 12")
        database.close()

        try {
            assertEquals(
                DatabasePreflightV9.Result.Rejected(DatabasePreflightV9.Reason.UNSUPPORTED_SCHEMA_VERSION),
                DatabasePreflightV9.verify(context)
            )
        } finally {
            context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        }
    }

    private fun createProductionDatabase() {
        context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        helper.createDatabase(PharmacyDatabaseV9.DATABASE_NAME, 11).close()
    }
}
