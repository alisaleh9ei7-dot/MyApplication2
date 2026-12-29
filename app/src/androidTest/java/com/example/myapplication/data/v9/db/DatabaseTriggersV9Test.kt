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

    @Test
    fun rejectsStripSalesAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            db.execSQL(
                """INSERT INTO sales_invoices(
                    displayNo, status, confirmedAt, cancelledAt, cancelReason, customerName,
                    prescriptionImageName, grossTotal, discountTotal, netTotal, cartUuid
                ) VALUES('INV-TRIGGER-STRIP','PENDING',NULL,NULL,NULL,NULL,NULL,100,0,100,'trigger-strip')"""
            )
            var rejected = false
            try {
                db.execSQL(
                    """INSERT INTO sales_lines(
                        saleId, itemId, unitType, qty, stripsPerBoxFrozen, baseQty,
                        unitPrice, lineDiscount, lineTotal
                    ) VALUES(1, ?, 'STRIP', 1, 10, 1, 100, 0, 100)""",
                    arrayOf(itemId)
                )
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue(rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun rejectsAnyUpdateStatementThatTargetsQtyReceived() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            db.execSQL(
                """INSERT INTO batches(
                    itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                    qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                    costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
                ) VALUES(?,1,'OPENING',NULL,NULL,1,1,0,100,100,0,NULL,NULL,1,1)""",
                arrayOf(itemId)
            )
            var rejected = false
            try {
                db.execSQL("UPDATE batches SET qtyReceived = qtyReceived WHERE batchId = 1")
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue(rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun rejectsCustomerReturnRowsAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            var rejected = false
            try {
                db.execSQL(
                    """INSERT INTO customer_returns(
                        allocId, qtyBase, refundAmount, costAmount, quarantineBatchId,
                        returnedAt, reason
                    ) VALUES(1,1,0,0,1,1,'not supported')"""
                )
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue(rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun openingMovementMustExactlyMatchBatchBalanceDelta() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            db.execSQL(
                """INSERT INTO batches(
                    itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                    qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                    costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
                ) VALUES(?,1,'OPENING',NULL,NULL,1,1,0,100,100,0,NULL,NULL,1,1)""",
                arrayOf(itemId)
            )
            var mismatchedRejected = false
            try {
                db.execSQL(
                    """INSERT INTO stock_movements(
                        movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                        saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                        purchaseCorrectionLineId
                    ) VALUES(1,'OPENING',1,?,1,99,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL)""",
                    arrayOf(itemId)
                )
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                mismatchedRejected = true
            }
            assertTrue(mismatchedRejected)

            db.execSQL(
                """INSERT INTO stock_movements(
                    movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                    saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                    purchaseCorrectionLineId
                ) VALUES(1,'OPENING',1,?,1,100,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL)""",
                arrayOf(itemId)
            )
            val result = DatabaseVerifierV9.verify(db)
            assertTrue(result.errors.joinToString(), result.isValid)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchInsertRequiresZeroCostWhenRemainingQuantityIsZero() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)

            fun insertBatch(qtyRemaining: Int, costRemaining: Long) {
                db.execSQL(
                    """INSERT INTO batches(
                        itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                        qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                        costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
                    ) VALUES(?,1,'OPENING',NULL,NULL,1,?,0,?,100,0,NULL,NULL,1,1)""",
                    arrayOf(itemId, qtyRemaining, costRemaining)
                )
            }

            var rejected = false
            try {
                insertBatch(0, 100)
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Zero quantity with positive cost must be rejected", rejected)

            val countAfterRejectedInsert = db.query(
                "SELECT COUNT(*) FROM batches WHERE itemId = ?",
                arrayOf(itemId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(0, countAfterRejectedInsert)

            // A depleted batch must have zero cost.
            insertBatch(0, 0)

            // Positive quantity with zero cost remains valid (free stock).
            insertBatch(1, 0)

            val acceptedCount = db.query(
                "SELECT COUNT(*) FROM batches WHERE itemId = ?",
                arrayOf(itemId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(2, acceptedCount)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    private fun insertItem(db: androidx.sqlite.db.SupportSQLiteDatabase): Long {
        db.execSQL(
            """INSERT INTO items(
                tradeName, activeIngredient, strength, dosageForm, company, category,
                location, barcode, requiresPrescription, stripsPerBox, boxSalePrice,
                reorderLevel, isActive, createdAt, requiresExpiry
            ) VALUES('Trigger test item','','','','','',NULL,NULL,0,NULL,NULL,0,1,1,0)"""
        )
        return db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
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
