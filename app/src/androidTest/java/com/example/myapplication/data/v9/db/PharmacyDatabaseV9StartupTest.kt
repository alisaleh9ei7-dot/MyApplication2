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
            assertEquals("database=pharmacy_v9.db\nversion=16", marker.readText().trim())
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
    fun existingDatabaseWithValidMarkerCanBeClosedAndReopenedWithDataIntact() {
        val firstOpen = PharmacyDatabaseV9.getDatabase(context)
        try {
            firstOpen.openHelper.writableDatabase.execSQL(
                """INSERT INTO settings ("key", value, description)
                   VALUES ('startup-reopen-before', 'preserved', NULL)"""
            )
        } finally {
            firstOpen.close()
            resetSingleton()
        }

        val reopened = PharmacyDatabaseV9.getDatabase(context)
        try {
            val db = reopened.openHelper.writableDatabase
            assertEquals(16, db.version)
            assertEquals("database=pharmacy_v9.db\nversion=16", marker.readText().trim())

            db.query(
                """SELECT value FROM settings WHERE "key"='startup-reopen-before'"""
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals("preserved", it.getString(0))
            }

            db.execSQL(
                """INSERT INTO settings ("key", value, description)
                   VALUES ('startup-reopen-after', 'writable', NULL)"""
            )
            db.query(
                """SELECT value FROM settings WHERE "key"='startup-reopen-after'"""
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals("writable", it.getString(0))
            }
        } finally {
            reopened.close()
        }
    }

    @Test
    fun existingSchema11DatabaseMigratesAndUpdatesMarkerOnlyAfterVerification() {
        migrationHelper.createDatabase(PharmacyDatabaseV9.DATABASE_NAME, 11).apply {
            execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(10,'Rent','Legacy',400,'ACTIVE')")
            execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status) VALUES(10,'CASH_OUT',400,'Legacy cash','ACTIVE')")
            close()
        }
        marker.writeText("database=pharmacy_v9.db\nversion=11\n")

        val database = PharmacyDatabaseV9.getDatabase(context)
        try {
            assertEquals(16, database.openHelper.writableDatabase.version)
            assertEquals("database=pharmacy_v9.db\nversion=16", marker.readText().trim())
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
    fun existingSchema12DatabaseMigratesExpiryDatesAndUpdatesMarker() {
        val epochDay = java.time.LocalDate.of(2030, 1, 31).toEpochDay()
        val legacyMillis = Math.multiplyExact(epochDay, 86_400_000L)
        migrationHelper.createDatabase(PharmacyDatabaseV9.DATABASE_NAME, 12).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Startup Supplier',1,1)")
            execSQL("""INSERT INTO items(
                tradeName,activeIngredient,strength,dosageForm,company,category,
                requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES('Startup Expiry Item','','','','','',0,0,1,1,1)""")
            execSQL("""INSERT INTO purchase_invoices(
                supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt
            ) VALUES(1,'DRAFT',1,0,0,'startup-expiry-test',1)""")
            execSQL("""INSERT INTO purchase_lines(
                purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                expiryDate,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(1,1,1,1,0,100,0,$legacyMillis,0,1,0,100,100,0)""")
            close()
        }
        marker.writeText("database=pharmacy_v9.db\nversion=12\n")

        val database = PharmacyDatabaseV9.getDatabase(context)
        try {
            assertEquals(16, database.openHelper.writableDatabase.version)
            assertEquals("database=pharmacy_v9.db\nversion=16", marker.readText().trim())
            database.openHelper.writableDatabase.query(
                "SELECT expiryDate FROM purchase_lines WHERE purchaseId=1"
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals(epochDay, it.getLong(0))
            }
        } finally {
            database.close()
            resetSingleton()
        }
    }

    @Test
    fun existingSchema13DatabaseMigratesAndKeepsExistingDraftLinesWithoutProposal() {
        migrationHelper.createDatabase(PharmacyDatabaseV9.DATABASE_NAME, 13).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Schema13 Supplier',1,1)")
            execSQL("""INSERT INTO items(
                tradeName,activeIngredient,strength,dosageForm,company,category,
                requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES('Schema13 Item','','','','','',0,0,1,1,0)""")
            execSQL("""INSERT INTO purchase_invoices(
                supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt
            ) VALUES(1,'DRAFT',1,0,0,'schema13-draft-test',1)""")
            execSQL("""INSERT INTO purchase_lines(
                purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(1,1,1,1,0,100,0,0,1,0,100,100,0)""")
            close()
        }
        marker.writeText("database=pharmacy_v9.db\nversion=13\n")

        val database = PharmacyDatabaseV9.getDatabase(context)
        try {
            assertEquals(16, database.openHelper.writableDatabase.version)
            assertEquals("database=pharmacy_v9.db\nversion=16", marker.readText().trim())
            database.openHelper.writableDatabase.query(
                "SELECT proposedBoxSalePrice FROM purchase_lines WHERE purchaseId=1"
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
        marker.writeText("database=pharmacy_v9.db\nversion=13")

        val failure = runCatching { PharmacyDatabaseV9.getDatabase(context) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().startsWith("E_SAFE_MODE:"))
    }

    @Test
    fun invalidMarkerWithExistingDatabaseEntersSafeMode() {
        val created = PharmacyDatabaseV9.getDatabase(context)
        created.close()
        resetSingleton()
        marker.writeText("database=other.db\nversion=13")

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
            assertEquals("database=pharmacy_v9.db\nversion=16", marker.readText().trim())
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
