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


    @Test
    fun stockMovementsRejectUpdate() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)

            var rejected = false
            try {
                db.execSQL("UPDATE stock_movements SET note = 'changed' WHERE batchId = ?", arrayOf(batchId))
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Stock movement UPDATE must be rejected", rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun stockMovementsRejectDelete() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)

            var rejected = false
            try {
                db.execSQL("DELETE FROM stock_movements WHERE batchId = ?", arrayOf(batchId))
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Stock movement DELETE must be rejected", rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchBalanceUpdateEnforcesAllBounds() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId, qtyReceived = 2, qtyRemaining = 2, costRemaining = 200)

            fun assertUpdateRejected(sql: String, args: Array<Any>) {
                var rejected = false
                try {
                    db.execSQL(sql, args)
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                    rejected = true
                }
                assertTrue("Expected batch balance update to be rejected: $sql", rejected)
                db.query(
                    "SELECT qtyRemaining, costRemaining FROM batches WHERE batchId = ?",
                    arrayOf(batchId)
                ).use { cursor ->
                    check(cursor.moveToFirst())
                    assertEquals(2, cursor.getInt(0))
                    assertEquals(200L, cursor.getLong(1))
                }
            }

            assertUpdateRejected(
                "UPDATE batches SET qtyRemaining = ? WHERE batchId = ?",
                arrayOf(-1, batchId)
            )
            assertUpdateRejected(
                "UPDATE batches SET costRemaining = ? WHERE batchId = ?",
                arrayOf(-1L, batchId)
            )
            assertUpdateRejected(
                "UPDATE batches SET qtyRemaining = ? WHERE batchId = ?",
                arrayOf(3, batchId)
            )
            assertUpdateRejected(
                "UPDATE batches SET qtyRemaining = ?, costRemaining = ? WHERE batchId = ?",
                arrayOf(0, 100L, batchId)
            )

            db.execSQL(
                "UPDATE batches SET qtyRemaining = 0, costRemaining = 0 WHERE batchId = ?",
                arrayOf(batchId)
            )
            db.query(
                "SELECT qtyRemaining, costRemaining FROM batches WHERE batchId = ?",
                arrayOf(batchId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertEquals(0L, cursor.getLong(1))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchesRejectDelete() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)

            var rejected = false
            try {
                db.execSQL("DELETE FROM batches WHERE batchId = ?", arrayOf(batchId))
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Batch DELETE must be rejected", rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchSellableFlagIsImmutable() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)

            var rejected = false
            try {
                db.execSQL("UPDATE batches SET isSellable = 0 WHERE batchId = ?", arrayOf(batchId))
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Changing isSellable must be rejected", rejected)

            db.execSQL("UPDATE batches SET isSellable = 1 WHERE batchId = ?", arrayOf(batchId))
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchSupplierReturnedMustRemainZero() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)

            var rejected = false
            try {
                db.execSQL(
                    "UPDATE batches SET qtySupplierReturned = 1 WHERE batchId = ?",
                    arrayOf(batchId)
                )
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Non-zero supplier return quantity must be rejected", rejected)

            db.execSQL(
                "UPDATE batches SET qtySupplierReturned = 0 WHERE batchId = ?",
                arrayOf(batchId)
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchSnapshotFieldsAreImmutable() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val secondItemId = insertItem(db, "Trigger test item 2")
            val purchaseLineId = insertDraftPurchaseLine(db, itemId)
            val batchId = insertOpeningBatch(db, itemId)

            fun assertUpdateRejected(sql: String, args: Array<Any>) {
                var rejected = false
                try {
                    db.execSQL(sql, args)
                } catch (_: android.database.sqlite.SQLiteConstraintException) {
                    rejected = true
                }
                assertTrue("Expected batch snapshot update to be rejected: $sql", rejected)
            }

            assertUpdateRejected(
                "UPDATE batches SET baseUnitsPerBox = 2 WHERE batchId = ?",
                arrayOf(batchId)
            )
            assertUpdateRejected(
                "UPDATE batches SET itemId = ? WHERE batchId = ?",
                arrayOf(secondItemId, batchId)
            )
            assertUpdateRejected(
                "UPDATE batches SET source = 'PURCHASE' WHERE batchId = ?",
                arrayOf(batchId)
            )
            assertUpdateRejected(
                "UPDATE batches SET purchaseLineId = ? WHERE batchId = ?",
                arrayOf(purchaseLineId, batchId)
            )

            // No-op writes are permitted when the snapshot value does not change.
            db.execSQL("UPDATE batches SET baseUnitsPerBox = 1 WHERE batchId = ?", arrayOf(batchId))
            db.execSQL("UPDATE batches SET itemId = ? WHERE batchId = ?", arrayOf(itemId, batchId))
            db.execSQL("UPDATE batches SET source = 'OPENING' WHERE batchId = ?", arrayOf(batchId))
            db.execSQL("UPDATE batches SET purchaseLineId = NULL WHERE batchId = ?", arrayOf(batchId))
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun stockOutMovementMustMatchBatchDelta() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)

            val validBatchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, validBatchId, itemId, 1, 100)
            db.execSQL(
                "UPDATE batches SET qtyRemaining = 0, costRemaining = 0 WHERE batchId = ?",
                arrayOf(validBatchId)
            )
            insertStockOutMovement(db, validBatchId, itemId, -1, -100)

            val mismatchItemId = insertItem(db, "Trigger test item 2")
            val mismatchBatchId = insertOpeningBatch(db, mismatchItemId)
            insertOpeningMovement(db, mismatchBatchId, mismatchItemId, 1, 100)
            db.execSQL(
                "UPDATE batches SET qtyRemaining = 0, costRemaining = 0 WHERE batchId = ?",
                arrayOf(mismatchBatchId)
            )

            var rejected = false
            try {
                insertStockOutMovement(db, mismatchBatchId, mismatchItemId, -1, -99)
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                rejected = true
            }
            assertTrue("Mismatched STOCK_OUT movement delta must be rejected", rejected)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun itemChangeHistoryRejectsUpdate() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            insertItemChange(db, itemId)

            var rejectionMessage: String? = null
            try {
                db.execSQL(
                    "UPDATE item_changes SET oldValue = 'tampered' WHERE itemId = ?",
                    arrayOf(itemId)
                )
            } catch (error: android.database.sqlite.SQLiteConstraintException) {
                rejectionMessage = error.message
            }

            assertTrue(
                "item_changes UPDATE must be rejected by its immutability trigger: $rejectionMessage",
                rejectionMessage.orEmpty().contains("PHARMACY_V9:E_ITEM_CHANGE_IMMUTABLE")
            )
            db.query(
                "SELECT oldValue FROM item_changes WHERE itemId = ?",
                arrayOf(itemId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals("old name", cursor.getString(0))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun itemChangeHistoryRejectsDelete() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            insertItemChange(db, itemId)

            var rejectionMessage: String? = null
            try {
                db.execSQL("DELETE FROM item_changes WHERE itemId = ?", arrayOf(itemId))
            } catch (error: android.database.sqlite.SQLiteConstraintException) {
                rejectionMessage = error.message
            }

            assertTrue(
                "item_changes DELETE must be rejected by its immutability trigger: $rejectionMessage",
                rejectionMessage.orEmpty().contains("PHARMACY_V9:E_ITEM_CHANGE_IMMUTABLE")
            )
            db.query(
                "SELECT COUNT(*) FROM item_changes WHERE itemId = ?",
                arrayOf(itemId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun itemWithHistoryRejectsDelete() {
        val db = helper.createDatabase(testDb, 11)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            insertItemChange(db, itemId)

            var rejectionMessage: String? = null
            try {
                db.execSQL("DELETE FROM items WHERE itemId = ?", arrayOf(itemId))
            } catch (error: android.database.sqlite.SQLiteConstraintException) {
                rejectionMessage = error.message
            }

            assertTrue(
                "Deleting an item with history must be rejected by its history trigger: $rejectionMessage",
                rejectionMessage.orEmpty().contains("PHARMACY_V9:E_ITEM_DELETE_NOT_ALLOWED")
            )
            db.query(
                "SELECT COUNT(*) FROM items WHERE itemId = ?",
                arrayOf(itemId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    private fun insertItemChange(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        itemId: Long
    ) {
        db.execSQL(
            """INSERT INTO item_changes(
                itemId, changedAt, fieldName, oldValue, newValue, reason
            ) VALUES(?,1,'tradeName','old name','new name','trigger test')""",
            arrayOf(itemId)
        )
    }

    private fun insertOpeningBatch(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        itemId: Long,
        qtyReceived: Int = 1,
        qtyRemaining: Int = 1,
        costRemaining: Long = 100
    ): Long {
        db.execSQL(
            """INSERT INTO batches(
                itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
            ) VALUES(?,1,'OPENING',NULL,NULL,?,?,0,?,100,0,NULL,NULL,1,1)""",
            arrayOf(itemId, qtyReceived, qtyRemaining, costRemaining)
        )
        return db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
    }

    private fun insertOpeningMovement(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        qtyDelta: Int,
        costDelta: Long
    ) {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(1,'OPENING',?,?,?, ?,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL)""",
            arrayOf(batchId, itemId, qtyDelta, costDelta)
        )
    }

    private fun insertStockOutMovement(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        qtyDelta: Int,
        costDelta: Long
    ) {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(1,'STOCK_OUT',?,?,?, ?,NULL,NULL,NULL,NULL,'DAMAGED',NULL,NULL,NULL)""",
            arrayOf(batchId, itemId, qtyDelta, costDelta)
        )
    }

    private fun insertDraftPurchaseLine(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        itemId: Long
    ): Long {
        db.execSQL(
            "INSERT INTO suppliers(name, phone, notes, isActive, createdAt) VALUES('Trigger test supplier', NULL, NULL, 1, 1)"
        )
        val supplierId = db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
        db.execSQL(
            """INSERT INTO purchase_invoices(
                supplierId, supplierInvoiceNo, status, invoiceDate, generalDiscount,
                netTotal, requestUuid, createdAt, confirmedAt
            ) VALUES(?,NULL,'DRAFT',1,0,100,'trigger-test-purchase',1,NULL)""",
            arrayOf(supplierId)
        )
        val purchaseId = db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
        db.execSQL(
            """INSERT INTO purchase_lines(
                purchaseId, itemId, baseUnitsPerBox, paidQty, freeQty, lineTotal,
                lineDiscount, expiryDate, costIsEstimated, paidBoxes, freeBoxes,
                unitPurchasePrice, unitCost, initialRoundingDelta
            ) VALUES(?,?,1,1,0,100,0,NULL,0,1,0,100,100,0)""",
            arrayOf(purchaseId, itemId)
        )
        return db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
    }

    private fun insertItem(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        tradeName: String = "Trigger test item"
    ): Long {
        db.execSQL(
            """INSERT INTO items(
                tradeName, activeIngredient, strength, dosageForm, company, category,
                location, barcode, requiresPrescription, stripsPerBox, boxSalePrice,
                reorderLevel, isActive, createdAt, requiresExpiry
            ) VALUES(?, '', '', '', '', '', NULL, NULL, 0, NULL, NULL, 0, 1, 1, 0)""",
            arrayOf(tradeName)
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
