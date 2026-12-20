package com.example.myapplication.data.v9.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseVerifierV9Test {
    private val testDb = "v9_verifier_test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test
    fun emptySchema11DatabasePassesAllDirectSqlChecks() {
        val db = helper.createDatabase(testDb, 11)
        try {
            val result = DatabaseVerifierV9.verify(db)
            assertTrue(result.errors.joinToString(), result.isValid)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun verifierReportsEveryIntegrityFailureWithoutOpeningRoom() {
        val db = helper.createDatabase(testDb, 11)
        try {
            db.execSQL(
                """INSERT INTO items(
                    tradeName, activeIngredient, strength, dosageForm, company, category,
                    location, barcode, requiresPrescription, stripsPerBox, boxSalePrice,
                    reorderLevel, isActive, createdAt, requiresExpiry
                ) VALUES('Legacy strip item','','','','','',NULL,NULL,0,10,NULL,0,1,1,0)"""
            )
            val result = DatabaseVerifierV9.verify(db)
            assertEquals(false, result.isValid)
            assertTrue(result.errors.any { it.startsWith("non_box_item_factor") })
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }
}
