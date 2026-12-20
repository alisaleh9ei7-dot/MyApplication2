package com.example.myapplication.data.v9.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseTriggersV9Test {
    private val testDb = "v9_triggers_test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test
    fun installsCompleteTriggerSetAndIsIdempotent() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            assertEquals(
                DatabaseTriggersV9.TRIGGERS.size,
                triggerCount(db)
            )

            DatabaseTriggersV9.ensureTriggers(db)
            assertEquals(
                DatabaseTriggersV9.TRIGGERS.size,
                triggerCount(db)
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun repairsMissingKnownTrigger() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            db.execSQL("DROP TRIGGER trg_v9_movements_no_update")
            assertEquals(DatabaseTriggersV9.TRIGGERS.size - 1, triggerCount(db))

            DatabaseTriggersV9.ensureTriggers(db)
            assertEquals(DatabaseTriggersV9.TRIGGERS.size, triggerCount(db))
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun refusesUnknownPersistentTriggerWithoutDeletingIt() {
        val db = helper.createDatabase(testDb, 11)
        try {
            db.execSQL(
                "CREATE TRIGGER unexpected_v9_trigger AFTER INSERT ON items " +
                    "BEGIN SELECT 1; END"
            )
            var rejected = false
            try {
                DatabaseTriggersV9.ensureTriggers(db)
            } catch (_: IllegalStateException) {
                rejected = true
            }
            assertTrue(rejected)
            assertEquals(1, countNamedTrigger(db, "unexpected_v9_trigger"))
            assertEquals(0, countNamedTrigger(db, "trg_v9_movements_no_update"))
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    private fun triggerCount(db: androidx.sqlite.db.SupportSQLiteDatabase): Int =
        db.query(
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name NOT LIKE 'sqlite_%'"
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private fun countNamedTrigger(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        name: String
    ): Int = db.query(
        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'trigger' AND name = ?",
        arrayOf(name)
    ).use { cursor ->
        check(cursor.moveToFirst())
        cursor.getInt(0)
    }
}
