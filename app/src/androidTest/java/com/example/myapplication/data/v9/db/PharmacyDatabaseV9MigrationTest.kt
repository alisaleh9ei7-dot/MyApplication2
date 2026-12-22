package com.example.myapplication.data.v9.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PharmacyDatabaseV9MigrationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testDb = "room9_supplier_request_uuid_migration.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test fun migration9To10PreservesLegacySupplierEntriesAndAddsUniqueNullableKey() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 9).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Legacy Supplier',1,1)")
            execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status) VALUES(1,'PAYMENT',50,1,'ACTIVE')")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 10, true, PharmacyDatabaseV9.MIGRATION_9_10
        )
        migrated.query("SELECT amount,requestUuid FROM supplier_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(50L, it.getLong(0))
            assertTrue(it.isNull(1))
        }
        migrated.execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status,requestUuid) VALUES(1,'PAYMENT',1,2,'ACTIVE','cccccccc-cccc-4ccc-8ccc-cccccccccccc')")
        var duplicateRejected = false
        try {
            migrated.execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status,requestUuid) VALUES(1,'PAYMENT',1,3,'ACTIVE','cccccccc-cccc-4ccc-8ccc-cccccccccccc')")
        } catch (_: Exception) {
            duplicateRejected = true
        }
        assertTrue(duplicateRejected)
        migrated.close()
        context.deleteDatabase(testDb)
    }


    @Test fun migration11To12PreservesHistoricalRowsAndAddsNullableUniqueExpenseLink() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 11).apply {
            execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(100,'Rent','Old expense',500,'ACTIVE')")
            execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status) VALUES(100,'CASH_OUT',500,'Old cash out','ACTIVE')")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 12, true, PharmacyDatabaseV9.MIGRATION_11_12
        )
        migrated.query("SELECT expenseId FROM cash_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertTrue(it.isNull(0))
        }
        migrated.query("SELECT amount,status FROM expenses WHERE expenseId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(500L, it.getLong(0))
            assertEquals("ACTIVE", it.getString(1))
        }
        migrated.query("SELECT amount,status FROM cash_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(500L, it.getLong(0))
            assertEquals("ACTIVE", it.getString(1))
        }

        migrated.execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(200,'Utilities',NULL,700,'ACTIVE')")
        migrated.execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status,expenseId) VALUES(200,'CASH_OUT',700,'Utilities', 'ACTIVE', 2)")
        var duplicateRejected = false
        try {
            migrated.execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status,expenseId) VALUES(201,'CASH_OUT',700,'Duplicate', 'ACTIVE', 2)")
        } catch (_: Exception) {
            duplicateRejected = true
        }
        assertTrue(duplicateRejected)
        migrated.close()
        context.deleteDatabase(testDb)
    }

    @Test fun migration10To11PreservesLegacySupplierEntriesAndAddsPreviewSnapshotColumns() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 10).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Legacy Supplier',1,1)")
            execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status) VALUES(1,'PAYMENT',75,1,'ACTIVE')")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 11, true, PharmacyDatabaseV9.MIGRATION_10_11
        )
        migrated.query("SELECT amount FROM supplier_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(75L, it.getLong(0))
        }

        val expectedColumns = setOf(
            "previewedAt",
            "previewQtyReceived",
            "previewQtyRemaining",
            "previewCostRemaining",
            "previewUnitCost",
            "previewLastMovementId"
        )
        val actualColumns = mutableSetOf<String>()
        migrated.query("PRAGMA table_info(purchase_corrections)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) actualColumns += cursor.getString(nameIndex)
        }
        assertTrue(actualColumns.contains("previewedAt"))
        val lineColumns = mutableSetOf<String>()
        migrated.query("PRAGMA table_info(purchase_correction_lines)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) lineColumns += cursor.getString(nameIndex)
        }
        assertTrue(lineColumns.containsAll(expectedColumns - "previewedAt"))
        migrated.close()
        context.deleteDatabase(testDb)
    }
}
