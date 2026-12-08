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
}
