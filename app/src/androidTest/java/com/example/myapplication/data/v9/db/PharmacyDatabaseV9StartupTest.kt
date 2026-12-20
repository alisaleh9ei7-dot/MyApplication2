package com.example.myapplication.data.v9.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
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
            assertEquals("database=pharmacy_v9.db\nversion=11", marker.readText().trim())
        } finally {
            database.close()
            resetSingleton()
        }
    }

    @Test
    fun missingDatabaseWithExistingMarkerEntersSafeMode() {
        marker.writeText("database=pharmacy_v9.db\nversion=11")

        val failure = runCatching { PharmacyDatabaseV9.getDatabase(context) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().startsWith("E_SAFE_MODE:"))
    }

    @Test
    fun invalidMarkerWithExistingDatabaseEntersSafeMode() {
        val created = PharmacyDatabaseV9.getDatabase(context)
        created.close()
        resetSingleton()
        marker.writeText("database=other.db\nversion=11")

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
            assertEquals("database=pharmacy_v9.db\nversion=11", marker.readText().trim())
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
        val companionField = PharmacyDatabaseV9::class.java.getDeclaredField("Companion")
        companionField.isAccessible = true
        val companion = companionField.get(null)
        val instanceField = companion.javaClass.getDeclaredField("INSTANCE")
        instanceField.isAccessible = true
        (instanceField.get(companion) as? PharmacyDatabaseV9)?.close()
        instanceField.set(companion, null)
    }
}
