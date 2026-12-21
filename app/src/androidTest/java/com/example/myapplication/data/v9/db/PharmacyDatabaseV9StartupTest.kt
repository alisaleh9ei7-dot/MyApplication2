package com.example.myapplication.data.v9.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PharmacyDatabaseV9StartupTest {
    private val context: Context =
        InstrumentationRegistry.getInstrumentation().targetContext
    private val marker = File(context.noBackupFilesDir, "pharmacy_v9.ok")

    @Before
    fun cleanBeforeTest() {
        resetSingleton()
        context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()
        File(marker.parentFile, "${marker.name}.tmp").delete()
    }

    @After
    fun cleanAfterTest() {
        resetSingleton()
        context.deleteDatabase(PharmacyDatabaseV9.DATABASE_NAME)
        marker.delete()
        File(marker.parentFile, "${marker.name}.tmp").delete()
    }

    @Test
    fun freshOpenWritesMarkerOnlyAfterDatabaseCreationCompletes() {
        val database = PharmacyDatabaseV9.getDatabase(context)
        try {
            assertTrue(context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME).isFile)
            assertTrue(marker.isFile)
            assertEquals("database=pharmacy_v9.db\nversion=12", marker.readText().trim())
        } finally {
            database.close()
            resetSingleton()
        }
    }


    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test
    fun existingSchema11DatabaseMigratesAndUpdatesMarkerOnlyAfterVerification() {
        migrationHelper.createDatabase(PharmacyDatabaseV9.DATABASE_NAME, 11).apply {
            execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(10,'Rent','Legacy',400,'ACTIVE')")
            execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status) VALUES(10,'CASH_OUT',400,'Legacy cash','ACTIVE')")
            close()
        }
        marker.writeText("database=pharmacy_v9.db\\nversion=11\\n")

        val database = PharmacyDatabaseV9.getDatabase(context)
        try {
            assertEquals(12, database.openHelper.writableDatabase.version)
            assertEquals("database=pharmacy_v9.db\\nversion=12", marker.readText().trim())
            database.openHelper.writableDatabase.query(
                "SELECT expenseId FROM cash_entries WHERE entryId=1"
            ).use {
                assertTrue(it.moveToFirst())
                assertTrue(it.isNull(0))
            }
        } finally {
            database.close()
            resetSingleton()
        }
    }

    @Test
    fun missingDatabaseWithExistingMarkerEntersSafeMode() {
        marker.writeText("database=pharmacy_v9.db\nversion=12")

        val failure = runCatching { PharmacyDatabaseV9.getDatabase(context) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().startsWith("E_SAFE_MODE:"))
    }

    @Test
    fun invalidMarkerWithExistingDatabaseEntersSafeMode() {
        val created = PharmacyDatabaseV9.getDatabase(context)
        created.close()
        resetSingleton()
        marker.writeText("database=other.db\nversion=12")

        val failure = runCatching { PharmacyDatabaseV9.getDatabase(context) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().startsWith("E_SAFE_MODE:"))
    }

    @Test
    fun emptySchemaWithoutMarkerIsRecoveredAndMarked() {
        val created = PharmacyDatabaseV9.getDatabase(context)
        created.close()
        resetSingleton()
        assertTrue(marker.delete())

        val reopened = PharmacyDatabaseV9.getDatabase(context)
        try {
            assertTrue(marker.isFile)
            assertEquals("database=pharmacy_v9.db\nversion=12", marker.readText().trim())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun databaseWithBusinessDataAndNoMarkerEntersSafeMode() {
        val created = PharmacyDatabaseV9.getDatabase(context)
        created.close()
        resetSingleton()
        marker.delete()

        val sqlite = SQLiteDatabase.openDatabase(
            context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            sqlite.execSQL(
                "INSERT INTO settings (\"key\", value, description) VALUES ('startup-test', 'present', NULL)"
            )
        } finally {
            sqlite.close()
        }

        val failure = runCatching { PharmacyDatabaseV9.getDatabase(context) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().startsWith("E_SAFE_MODE:"))
    }

    private fun resetSingleton() {
        val instanceField = PharmacyDatabaseV9::class.java.getDeclaredField("INSTANCE")
        instanceField.isAccessible = true
        (instanceField.get(null) as? PharmacyDatabaseV9)?.close()
        instanceField.set(null, null)
    }
}
