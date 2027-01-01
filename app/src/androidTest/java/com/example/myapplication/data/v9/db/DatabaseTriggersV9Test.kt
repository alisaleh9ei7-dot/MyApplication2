package com.example.myapplication.data.v9.db

import android.database.sqlite.SQLiteDatabase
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
    fun itemConversionFieldMustRemainNullAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            assertTriggerRejected(db, "PHARMACY_V9:E_BOX_ONLY") {
                db.execSQL(
                    """INSERT INTO items(
                        tradeName,activeIngredient,strength,dosageForm,company,category,
                        location,barcode,requiresPrescription,stripsPerBox,boxSalePrice,
                        reorderLevel,isActive,createdAt,requiresExpiry
                    ) VALUES('Non-box insert','','','','','',NULL,NULL,0,10,NULL,0,1,1,0)"""
                )
            }

            val itemId = insertItem(db, "Box-only item update")
            assertTriggerRejected(db, "PHARMACY_V9:E_BOX_ONLY") {
                db.execSQL(
                    "UPDATE items SET stripsPerBox=10 WHERE itemId=?",
                    arrayOf(itemId)
                )
            }

            db.execSQL(
                "UPDATE items SET stripsPerBox=NULL WHERE itemId=?",
                arrayOf(itemId)
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun purchaseLineBoxFactorMustRemainOneAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val supplierId = insertTriggerSupplier(db, "Box-only purchase supplier")
            val itemId = insertItem(db, "Box-only purchase item")
            val purchaseId = insertTriggerPurchaseInvoice(
                db, supplierId, 100, "box-only-purchase-line"
            )

            // Isolate the dedicated box-only guards from the overlapping value validators.
            db.execSQL("DROP TRIGGER trg_v9_purchase_line_values_insert")
            db.execSQL("DROP TRIGGER trg_v9_purchase_line_values_update")

            assertTriggerRejected(db, "PHARMACY_V9:E_BOX_ONLY") {
                db.execSQL(
                    """INSERT INTO purchase_lines(
                        purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,
                        lineDiscount,expiryDate,costIsEstimated,paidBoxes,freeBoxes,
                        unitPurchasePrice,unitCost,initialRoundingDelta
                    ) VALUES(?,?,2,1,0,100,0,NULL,0,1,0,100,100,0)""",
                    arrayOf(purchaseId, itemId)
                )
            }

            val lineId = insertTriggerPurchaseLine(db, purchaseId, itemId)
            assertTriggerRejected(db, "PHARMACY_V9:E_BOX_ONLY") {
                db.execSQL(
                    "UPDATE purchase_lines SET baseUnitsPerBox=2 WHERE lineId=?",
                    arrayOf(lineId)
                )
            }
            db.execSQL(
                "UPDATE purchase_lines SET baseUnitsPerBox=1 WHERE lineId=?",
                arrayOf(lineId)
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun batchSourceRequiresPilotPurchaseOrOpeningShape() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db, "Batch source item")
            val otherItemId = insertItem(db, "Batch source other item")
            val supplierId = insertTriggerSupplier(db, "Batch source supplier")
            val purchaseId = insertTriggerPurchaseInvoice(
                db, supplierId, 100, "batch-source-validation"
            )
            val purchaseLineId = insertTriggerPurchaseLine(db, purchaseId, itemId)
            val validParentBatchId = insertOpeningBatch(db, itemId)

            fun assertBatchRejected(
                item: Long = itemId,
                source: String = "OPENING",
                baseUnitsPerBox: Int = 1,
                purchaseLine: Long? = null,
                parentBatch: Long? = null,
                qtySupplierReturned: Int = 0,
                isSellable: Int = 1
            ) {
                assertTriggerRejected(db, "PHARMACY_V9:E_BATCH_SOURCE_INVALID") {
                    db.execSQL(
                        """INSERT INTO batches(
                            itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,
                            qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,
                            costIsEstimated,salePrice,expiryDate,receivedAt,isSellable
                        ) VALUES(?,?,?,?,?,1,1,?,100,100,0,NULL,NULL,1,?)""",
                        arrayOf(
                            item, baseUnitsPerBox, source, purchaseLine, parentBatch,
                            qtySupplierReturned, isSellable
                        )
                    )
                }
            }

            assertBatchRejected(source = "CUSTOMER_RETURN")
            assertBatchRejected(source = "PURCHASE")
            assertBatchRejected(source = "PURCHASE", purchaseLine = purchaseLineId, item = otherItemId)
            assertBatchRejected(purchaseLine = purchaseLineId)
            assertBatchRejected(parentBatch = validParentBatchId)
            assertBatchRejected(baseUnitsPerBox = 2)
            assertBatchRejected(qtySupplierReturned = 1)
            assertBatchRejected(isSellable = 0)

            // Both permitted source shapes remain insertable.
            insertOpeningBatch(db, itemId)
            val validPurchaseBatchId = insertTriggerPurchaseBatch(
                db, itemId, purchaseLineId, 1, 1, 100
            )
            assertTrue(validPurchaseBatchId > 0)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun openingMovementRejectsInvalidSourceLinksAndItemMismatch() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db, "Opening movement item")
            val otherItemId = insertItem(db, "Opening movement other item")

            val wrongItemBatch = insertOpeningBatch(db, itemId)
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, wrongItemBatch, otherItemId, 1, 100
                )
            }
            insertOpeningMovement(db, wrongItemBatch, itemId, 1, 100)

            val invoiceBatch = insertOpeningBatch(db, itemId)
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, invoiceBatch, itemId, 1, 100, invoiceRef = "OPEN-REF"
                )
            }
            insertOpeningMovement(db, invoiceBatch, itemId, 1, 100)

            val validBatch = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, validBatch, itemId, 1, 100)
            var duplicateRejected = false
            try {
                insertOpeningMovement(db, validBatch, itemId, 0, 0)
            } catch (_: android.database.sqlite.SQLiteConstraintException) {
                duplicateRejected = true
            }
            assertTrue("A second OPENING movement for the same batch must be rejected", duplicateRejected)

            val validResult = DatabaseVerifierV9.verify(db)
            assertTrue(validResult.errors.joinToString(), validResult.isValid)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }


    @Test
    fun openingMovementRejectsInvalidQuantityCostAndMissingOrForbiddenLinks() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            // Isolate the OPENING validator so its own rejection condition is observed.
            db.execSQL("DROP TRIGGER trg_v9_movement_matches_batch_delta")
            db.execSQL("DROP TRIGGER trg_v9_movement_link_shape")
            val itemId = insertItem(db, "Opening invalid movement item")

            val zeroQuantityBatch = insertOpeningBatch(
                db, itemId, qtyReceived = 1, qtyRemaining = 0, costRemaining = 0
            )
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, zeroQuantityBatch, itemId, 0, 0
                )
            }

            val zeroCostBatch = insertOpeningBatch(
                db, itemId, qtyReceived = 1, qtyRemaining = 1, costRemaining = 0
            )
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, zeroCostBatch, itemId, 1, -1
                )
            }

            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, null, itemId, 1, 100
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, zeroCostBatch, itemId, 1, 0, saleId = 1
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, zeroCostBatch, itemId, 1, 0, allocId = 1
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_OPENING_MOVEMENT_INVALID") {
                insertOpeningMovementWithLinks(
                    db, zeroCostBatch, itemId, 1, 0, reversesMovementId = 1
                )
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun unsupportedMovementTypesAreRejectedAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db, "Movement type item")
            val batchId = insertOpeningBatch(db, itemId)

            assertTriggerRejected(db, "PHARMACY_V9:E_MOVEMENT_TYPE_UNSUPPORTED") {
                db.execSQL(
                    """INSERT INTO stock_movements(
                        movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                        saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                        purchaseCorrectionLineId
                    ) VALUES(1,'PURCHASE_CORRECTION',?,?,1,100,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL)""",
                    arrayOf(batchId, itemId)
                )
            }

            insertOpeningMovement(db, batchId, itemId, 1, 100)
            val result = DatabaseVerifierV9.verify(db)
            assertTrue(result.errors.joinToString(), result.isValid)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun movementLinkShapeRejectsDeferredReferencesOnOpeningAndPurchase() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db, "Movement link item")
            val openingBatchId = insertOpeningBatch(db, itemId)

            assertTriggerRejected(db, "PHARMACY_V9:E_MOVEMENT_LINK_INVALID") {
                insertOpeningMovementWithLinks(
                    db, openingBatchId, itemId, 1, 100, customerReturnId = 1
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_MOVEMENT_LINK_INVALID") {
                insertOpeningMovementWithLinks(
                    db, openingBatchId, itemId, 1, 100, purchaseCorrectionLineId = 1
                )
            }

            val supplierId = insertTriggerSupplier(db, "Movement link supplier")
            val purchaseId = insertTriggerPurchaseInvoice(
                db, supplierId, 100, "movement-link-purchase"
            )
            val lineId = insertTriggerPurchaseLine(db, purchaseId, itemId)
            val purchaseBatchId = insertTriggerPurchaseBatch(
                db, itemId, lineId, 1, 1, 100
            )

            assertTriggerRejected(db, "PHARMACY_V9:E_MOVEMENT_LINK_INVALID") {
                insertPurchaseMovementWithDeferredReference(
                    db, purchaseBatchId, itemId, purchaseId, customerReturnId = 1
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_MOVEMENT_LINK_INVALID") {
                insertPurchaseMovementWithDeferredReference(
                    db, purchaseBatchId, itemId, purchaseId, purchaseCorrectionLineId = 1
                )
            }

            insertOpeningMovement(db, openingBatchId, itemId, 1, 100)
            insertTriggerPurchaseMovement(
                db, purchaseBatchId, itemId, 1, 100, "PUR-$purchaseId"
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun repairsChangedKnownTriggerDefinition() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            db.execSQL("DROP TRIGGER trg_v9_movements_no_update")
            db.execSQL(
                """CREATE TRIGGER trg_v9_movements_no_update
                   BEFORE UPDATE ON stock_movements
                   BEGIN SELECT 1; END"""
            )

            DatabaseTriggersV9.ensureTriggers(db)

            val repairedSql = db.query(
                "SELECT sql FROM sqlite_master WHERE type='trigger' AND name='trg_v9_movements_no_update'"
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertTrue(
                "Changed trigger definition must be replaced with the canonical guard",
                repairedSql.contains("PHARMACY_V9:E_MOVEMENT_IMMUTABLE")
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun ensureTriggersSupportsDirectSQLiteDatabaseStartupPath() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roomDb = helper.createDatabase(testDb, 16)
        roomDb.close()
        val sqlite = SQLiteDatabase.openDatabase(
            context.getDatabasePath(testDb).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            DatabaseTriggersV9.ensureTriggers(sqlite)
            val installed = sqlite.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name NOT LIKE 'sqlite_%'",
                null
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(DatabaseTriggersV9.TRIGGERS.size, installed)
        } finally {
            sqlite.close()
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun directSQLitePathRepairsChangedKnownTriggerDefinition() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roomDb = helper.createDatabase(testDb, 16)
        roomDb.close()
        val sqlite = SQLiteDatabase.openDatabase(
            context.getDatabasePath(testDb).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            DatabaseTriggersV9.ensureTriggers(sqlite)
            sqlite.execSQL("DROP TRIGGER trg_v9_movements_no_update")
            sqlite.execSQL(
                """CREATE TRIGGER trg_v9_movements_no_update
                   BEFORE UPDATE ON stock_movements
                   BEGIN SELECT 1; END"""
            )

            DatabaseTriggersV9.ensureTriggers(sqlite)

            val repairedSql = sqlite.rawQuery(
                "SELECT sql FROM sqlite_master WHERE type='trigger' AND name='trg_v9_movements_no_update'",
                null
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertTrue(
                "Direct SQLite startup path must restore the canonical movement guard",
                repairedSql.contains("PHARMACY_V9:E_MOVEMENT_IMMUTABLE")
            )
        } finally {
            sqlite.close()
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun directSQLitePathRefusesUnknownPersistentTriggerWithoutDeletingIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val roomDb = helper.createDatabase(testDb, 16)
        roomDb.close()
        val sqlite = SQLiteDatabase.openDatabase(
            context.getDatabasePath(testDb).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            sqlite.execSQL(
                "CREATE TRIGGER unexpected_v9_sqlite_trigger AFTER INSERT ON items " +
                    "BEGIN SELECT 1; END"
            )

            var rejection: IllegalStateException? = null
            try {
                DatabaseTriggersV9.ensureTriggers(sqlite)
            } catch (error: IllegalStateException) {
                rejection = error
            }

            assertTrue(
                "Direct SQLite startup path must reject an unknown persistent trigger",
                rejection?.message?.contains("unexpected_v9_sqlite_trigger") == true
            )
            val unknownCount = sqlite.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name='unexpected_v9_sqlite_trigger'",
                null
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(1, unknownCount)

            val knownCount = sqlite.rawQuery(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name='trg_v9_movements_no_update'",
                null
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals(0, knownCount)
        } finally {
            sqlite.close()
            context.deleteDatabase(testDb)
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

            fun insertBatch(
                qtyRemaining: Int,
                costRemaining: Long,
                qtyReceived: Int = 1
            ) {
                db.execSQL(
                    """INSERT INTO batches(
                        itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                        qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                        costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
                    ) VALUES(?,1,'OPENING',NULL,NULL,?,?,0,?,100,0,NULL,NULL,1,1)""",
                    arrayOf(itemId, qtyReceived, qtyRemaining, costRemaining)
                )
            }

            assertTriggerRejected(db, "PHARMACY_V9:E_BATCH_BALANCE_INVALID") {
                insertBatch(qtyRemaining = 0, costRemaining = 0, qtyReceived = 0)
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_BATCH_BALANCE_INVALID") {
                insertBatch(qtyRemaining = -1, costRemaining = 0)
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_BATCH_BALANCE_INVALID") {
                insertBatch(qtyRemaining = 1, costRemaining = -1)
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_BATCH_BALANCE_INVALID") {
                insertBatch(qtyRemaining = 2, costRemaining = 100)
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
            insertOpeningMovement(db, batchId, itemId, 2, 200)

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
                "UPDATE batches SET qtyRemaining = ?, costRemaining = ? WHERE batchId = ?",
                arrayOf(0, 100L, batchId)
            )

            // A quantity increase is valid only when its matching append-only movement
            // explains both the quantity and cost deltas.
            db.execSQL(
                "UPDATE batches SET qtyRemaining = 3, costRemaining = 300 WHERE batchId = ?",
                arrayOf(batchId)
            )
            val beforeMovement = DatabaseVerifierV9.verify(db)
            assertTrue(beforeMovement.errors.any { it.startsWith("batch_ledger_quantity_mismatch") })
            assertTrue(beforeMovement.errors.any { it.startsWith("batch_ledger_cost_mismatch") })
            db.execSQL(
                """INSERT INTO stock_movements(
                    movementDate,type,batchId,itemId,qtyDelta,costDelta,reason,note
                ) VALUES(2,'BATCH_ADJUSTMENT',?,?,1,100,'MANUAL_BATCH_EDIT','test adjustment')""",
                arrayOf(batchId, itemId)
            )
            assertTrue(DatabaseVerifierV9.verify(db).isValid)

            db.execSQL(
                "UPDATE batches SET qtyRemaining = 0, costRemaining = 0 WHERE batchId = ?",
                arrayOf(batchId)
            )
            db.execSQL(
                """INSERT INTO stock_movements(
                    movementDate,type,batchId,itemId,qtyDelta,costDelta,reason,note
                ) VALUES(3,'BATCH_ADJUSTMENT',?,?,-3,-300,'MANUAL_BATCH_EDIT','zero remaining')""",
                arrayOf(batchId, itemId)
            )
            assertTrue(DatabaseVerifierV9.verify(db).isValid)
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


    @Test
    fun saleInvoiceInitialStateIsEnforced() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val pendingId = insertSaleInvoice(db, "INV-TRIGGER-INITIAL", "cart-initial")
            assertEquals("PENDING", db.query(
                "SELECT status FROM sales_invoices WHERE saleId = ?", arrayOf(pendingId)
            ).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) })

            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_INITIAL_STATE") {
                db.execSQL(
                    """INSERT INTO sales_invoices(
                        displayNo,status,confirmedAt,cancelledAt,cancelReason,customerName,
                        prescriptionImageName,grossTotal,discountTotal,netTotal,cartUuid
                    ) VALUES('INV-TRIGGER-INVALID-INITIAL','CONFIRMED',1,NULL,NULL,NULL,NULL,0,0,0,'cart-invalid-initial')"""
                )
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun saleConfirmationRequiresConsistentPosting() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)
            val invoiceRef = "INV-TRIGGER-CONFIRM"
            val saleId = insertSaleInvoice(db, invoiceRef, "cart-confirm")
            val lineId = insertSaleLine(db, saleId, itemId)

            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_STATE_TRANSITION") {
                db.execSQL(
                    "UPDATE sales_invoices SET status='CONFIRMED', confirmedAt=2 WHERE saleId=?",
                    arrayOf(saleId)
                )
            }

            val allocId = insertSaleAllocation(db, lineId, batchId)
            db.execSQL(
                "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
                arrayOf(batchId)
            )
            insertSaleMovement(db, batchId, itemId, saleId, allocId, invoiceRef, -1, -100, 2)
            db.execSQL(
                "UPDATE sales_invoices SET status='CONFIRMED', confirmedAt=2 WHERE saleId=?",
                arrayOf(saleId)
            )
            assertEquals("CONFIRMED", db.query(
                "SELECT status FROM sales_invoices WHERE saleId=?", arrayOf(saleId)
            ).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) })
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun confirmedSaleHeaderAndLinesAreImmutable() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val sale = prepareConfirmedSale(db, "INV-TRIGGER-IMMUTABLE", "cart-immutable")

            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_HEADER_IMMUTABLE") {
                db.execSQL(
                    "UPDATE sales_invoices SET customerName='Changed' WHERE saleId=?",
                    arrayOf(sale.saleId)
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_RECORD_DELETE_NOT_ALLOWED") {
                db.execSQL("DELETE FROM sales_lines WHERE lineId=?", arrayOf(sale.lineId))
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_RECORD_DELETE_NOT_ALLOWED") {
                db.execSQL("DELETE FROM sales_invoices WHERE saleId=?", arrayOf(sale.saleId))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }


    @Test
    fun confirmedSaleLineRejectsUpdateAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val sale = prepareConfirmedSale(
                db, "INV-TRIGGER-SALE-LINE-IMMUTABLE", "cart-sale-line-immutable"
            )

            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_LINE_IMMUTABLE") {
                db.execSQL(
                    "UPDATE sales_lines SET qty=2 WHERE lineId=?",
                    arrayOf(sale.lineId)
                )
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun confirmedPurchaseRejectsNewLineAtSqlBoundary() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val supplierId = insertTriggerSupplier(db, "Confirmed purchase line supplier")
            val firstItemId = insertItem(db, "Confirmed purchase existing item")
            val secondItemId = insertItem(db, "Confirmed purchase late item")
            val purchaseId = insertTriggerPurchaseInvoice(
                db, supplierId, 100, "confirmed-purchase-line-insert"
            )
            val existingLineId = insertTriggerPurchaseLine(db, purchaseId, firstItemId)
            val batchId = insertTriggerPurchaseBatch(
                db, firstItemId, existingLineId, 1, 1, 100
            )
            insertTriggerPurchaseMovement(
                db, batchId, firstItemId, 1, 100, "PUR-$purchaseId"
            )
            db.execSQL(
                "UPDATE purchase_invoices SET status='CONFIRMED', confirmedAt=2 WHERE purchaseId=?",
                arrayOf(purchaseId)
            )

            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_LINE_NOT_DRAFT") {
                insertTriggerPurchaseLine(db, purchaseId, secondItemId)
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun saleAllocationsAreValidatedAndImmutable() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)
            val saleId = insertSaleInvoice(db, "INV-TRIGGER-ALLOC", "cart-alloc")
            val lineId = insertSaleLine(db, saleId, itemId)

            assertTriggerRejected(db, "PHARMACY_V9:E_ALLOCATION_INVALID") {
                insertSaleAllocation(
                    db, lineId, batchId, qtyBase = 2,
                    revenueFrozen = 200, costFrozen = 200, referenceCostFrozen = 200
                )
            }

            val allocId = insertSaleAllocation(db, lineId, batchId)
            assertTriggerRejected(db, "PHARMACY_V9:E_ALLOCATION_IMMUTABLE") {
                db.execSQL(
                    "UPDATE sale_allocations SET qtyBase=2 WHERE allocId=?",
                    arrayOf(allocId)
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_ALLOCATION_IMMUTABLE") {
                db.execSQL("DELETE FROM sale_allocations WHERE allocId=?", arrayOf(allocId))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun saleMovementMustMatchAllocation() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(
                db, itemId, qtyReceived = 2, qtyRemaining = 2, costRemaining = 100
            )
            insertOpeningMovement(db, batchId, itemId, 2, 100)
            val invoiceRef = "INV-TRIGGER-MOVEMENT"
            val saleId = insertSaleInvoice(db, invoiceRef, "cart-movement")
            val lineId = insertSaleLine(db, saleId, itemId)
            val allocId = insertSaleAllocation(db, lineId, batchId)

            db.execSQL(
                "UPDATE batches SET qtyRemaining=1, costRemaining=1 WHERE batchId=?",
                arrayOf(batchId)
            )
            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_MOVEMENT_INVALID") {
                insertSaleMovement(db, batchId, itemId, saleId, allocId, invoiceRef, -1, -99, 2)
            }

            db.execSQL(
                "UPDATE batches SET qtyRemaining=1, costRemaining=0 WHERE batchId=?",
                arrayOf(batchId)
            )
            insertSaleMovement(db, batchId, itemId, saleId, allocId, invoiceRef, -1, -100, 2)
            assertEquals(1, db.query(
                "SELECT COUNT(*) FROM stock_movements WHERE saleId=? AND type='SALE'",
                arrayOf(saleId)
            ).use { cursor -> check(cursor.moveToFirst()); cursor.getInt(0) })
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun saleCancellationRequiresExactReversal() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val sale = prepareConfirmedSale(db, "INV-TRIGGER-CANCEL", "cart-cancel")

            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_STATE_TRANSITION") {
                db.execSQL(
                    """UPDATE sales_invoices
                       SET status='CANCELLED', cancelledAt=3, cancelReason='USER_REQUEST'
                       WHERE saleId=?""",
                    arrayOf(sale.saleId)
                )
            }

            db.execSQL(
                "UPDATE batches SET qtyRemaining=1, costRemaining=100 WHERE batchId=?",
                arrayOf(sale.batchId)
            )
            assertTriggerRejected(db, "PHARMACY_V9:E_SALE_CANCEL_INVALID") {
                insertSaleCancelMovement(
                    db, sale.batchId, sale.itemId, sale.saleId, sale.invoiceRef,
                    sale.openingMovementId, 1, 100, 3, "USER_REQUEST"
                )
            }

            insertSaleCancelMovement(
                db, sale.batchId, sale.itemId, sale.saleId, sale.invoiceRef,
                sale.saleMovementId, 1, 100, 3, "USER_REQUEST"
            )
            db.execSQL(
                """UPDATE sales_invoices
                   SET status='CANCELLED', cancelledAt=3, cancelReason='USER_REQUEST'
                   WHERE saleId=?""",
                arrayOf(sale.saleId)
            )
            assertEquals("CANCELLED", db.query(
                "SELECT status FROM sales_invoices WHERE saleId=?", arrayOf(sale.saleId)
            ).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) })
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }


    @Test
    fun purchaseInvoiceConfirmationRequiresCompletePosting() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val supplierId = insertTriggerSupplier(db)
            val itemId = insertItem(db)

            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_INITIAL_STATE") {
                db.execSQL(
                    """INSERT INTO purchase_invoices(
                        supplierId,supplierInvoiceNo,status,invoiceDate,generalDiscount,
                        netTotal,requestUuid,createdAt,confirmedAt
                    ) VALUES(?,NULL,'CONFIRMED',1,0,100,'invalid-initial-purchase',1,1)""",
                    arrayOf(supplierId)
                )
            }

            val purchaseId = insertTriggerPurchaseInvoice(db, supplierId, 100, "purchase-confirm")
            val lineId = insertTriggerPurchaseLine(db, purchaseId, itemId)

            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_STATE_TRANSITION") {
                db.execSQL(
                    "UPDATE purchase_invoices SET status='CONFIRMED', confirmedAt=2 WHERE purchaseId=?",
                    arrayOf(purchaseId)
                )
            }

            val batchId = insertTriggerPurchaseBatch(db, itemId, lineId, 1, 1, 100)
            insertTriggerPurchaseMovement(db, batchId, itemId, 1, 100, "PUR-" + purchaseId)

            db.execSQL(
                "UPDATE purchase_invoices SET status='CONFIRMED', confirmedAt=2 WHERE purchaseId=?",
                arrayOf(purchaseId)
            )
            assertEquals("CONFIRMED", db.query(
                "SELECT status FROM purchase_invoices WHERE purchaseId=?",
                arrayOf(purchaseId)
            ).use { cursor -> check(cursor.moveToFirst()); cursor.getString(0) })
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun purchaseLinesValidateValuesAndRemainEditableInDraft() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val supplierId = insertTriggerSupplier(db)
            val itemId = insertItem(db)
            val purchaseId = insertTriggerPurchaseInvoice(db, supplierId, 100, "purchase-line-values")

            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_LINE_INVALID") {
                insertTriggerPurchaseLine(
                    db, purchaseId, itemId, unitPurchasePrice = -1
                )
            }

            val lineId = insertTriggerPurchaseLine(db, purchaseId, itemId)
            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_LINE_INVALID") {
                db.execSQL(
                    "UPDATE purchase_lines SET unitPurchasePrice=-1 WHERE lineId=?",
                    arrayOf(lineId)
                )
            }

            db.execSQL(
                "UPDATE purchase_lines SET unitPurchasePrice=120, lineTotal=120 WHERE lineId=?",
                arrayOf(lineId)
            )
            db.query(
                "SELECT unitPurchasePrice,lineTotal FROM purchase_lines WHERE lineId=?",
                arrayOf(lineId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals(120L, cursor.getLong(0))
                assertEquals(120L, cursor.getLong(1))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun confirmedPurchaseHeaderAndLinesAreImmutableAndCannotBeDeleted() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val supplierId = insertTriggerSupplier(db)
            val itemId = insertItem(db)
            val purchaseId = insertTriggerPurchaseInvoice(db, supplierId, 100, "purchase-immutable")
            val lineId = insertTriggerPurchaseLine(db, purchaseId, itemId)
            val batchId = insertTriggerPurchaseBatch(db, itemId, lineId, 1, 1, 100)
            insertTriggerPurchaseMovement(db, batchId, itemId, 1, 100, "PUR-" + purchaseId)
            db.execSQL(
                "UPDATE purchase_invoices SET status='CONFIRMED', confirmedAt=2 WHERE purchaseId=?",
                arrayOf(purchaseId)
            )

            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_HEADER_IMMUTABLE") {
                db.execSQL(
                    "UPDATE purchase_invoices SET supplierInvoiceNo='CHANGED' WHERE purchaseId=?",
                    arrayOf(purchaseId)
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_LINE_IMMUTABLE") {
                db.execSQL(
                    "UPDATE purchase_lines SET unitPurchasePrice=101 WHERE lineId=?",
                    arrayOf(lineId)
                )
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_LINE_DELETE_NOT_ALLOWED") {
                db.execSQL("DELETE FROM purchase_lines WHERE lineId=?", arrayOf(lineId))
            }
            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_DELETE_NOT_ALLOWED") {
                db.execSQL("DELETE FROM purchase_invoices WHERE purchaseId=?", arrayOf(purchaseId))
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun purchaseMovementMustMatchDraftPurchaseAndBatch() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val supplierId = insertTriggerSupplier(db)
            val firstItemId = insertItem(db, "Purchase movement item 1")
            val secondItemId = insertItem(db, "Purchase movement item 2")
            val purchaseId = insertTriggerPurchaseInvoice(db, supplierId, 200, "purchase-movement")
            val firstLineId = insertTriggerPurchaseLine(db, purchaseId, firstItemId)
            val secondLineId = insertTriggerPurchaseLine(
                db, purchaseId, secondItemId, paidBoxes = 2, paidQty = 2,
                unitPurchasePrice = 50, lineTotal = 100
            )

            val firstBatchId = insertTriggerPurchaseBatch(db, firstItemId, firstLineId, 1, 1, 100)
            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_MOVEMENT_INVALID") {
                insertTriggerPurchaseMovement(
                    db, firstBatchId, firstItemId, 1, 100, "WRONG-PURCHASE-REF"
                )
            }
            insertTriggerPurchaseMovement(
                db, firstBatchId, firstItemId, 1, 100, "PUR-" + purchaseId
            )

            val secondBatchId = insertTriggerPurchaseBatch(
                db, secondItemId, secondLineId, 2, 1, 100
            )
            assertTriggerRejected(db, "PHARMACY_V9:E_PURCHASE_MOVEMENT_INVALID") {
                insertTriggerPurchaseMovement(
                    db, secondBatchId, secondItemId, 1, 100, "PUR-" + purchaseId
                )
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }


    @Test
    fun stockOutRejectsUnsupportedReasons() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)
            db.execSQL(
                "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
                arrayOf(batchId)
            )

            for (reason in listOf<String?>(null, "", "RETURNED", "EXPIRED_UNKNOWN")) {
                assertStockOutRejected(db, batchId, itemId, -1, -100, reason)
            }

            // Each supported reason is accepted on its own valid batch.
            for (reason in listOf("EXPIRED", "DAMAGED", "ENTRY_ERROR")) {
                val validBatchId = insertOpeningBatch(db, itemId)
                insertOpeningMovement(db, validBatchId, itemId, 1, 100)
                db.execSQL(
                    "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
                    arrayOf(validBatchId)
                )
                insertStockOutMovementWithFields(
                    db, validBatchId, itemId, -1, -100, reason
                )
            }
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun stockOutRejectsInvalidQuantityAndCostSigns() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db)
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)
            db.execSQL(
                "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
                arrayOf(batchId)
            )

            assertStockOutRejected(db, batchId, itemId, 0, -100, "DAMAGED")
            assertStockOutRejected(db, batchId, itemId, 1, -100, "DAMAGED")
            assertStockOutRejected(db, batchId, itemId, -1, 1, "DAMAGED")
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun stockOutRejectsMissingBatchAndMismatchedItem() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db, "Stock out item 1")
            val otherItemId = insertItem(db, "Stock out item 2")
            val batchId = insertOpeningBatch(db, itemId)
            insertOpeningMovement(db, batchId, itemId, 1, 100)
            db.execSQL(
                "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
                arrayOf(batchId)
            )

            assertStockOutRejected(db, 999999L, itemId, -1, -100, "DAMAGED")
            assertStockOutRejected(db, batchId, otherItemId, -1, -100, "DAMAGED")
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun stockOutRejectsForbiddenSaleAndInvoiceReferences() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val sale = prepareConfirmedSale(db, "INV-STOCKOUT-LINK", "stockout-link-cart")
            val otherItemId = insertItem(db, "Stock out link item")
            val batchId = insertOpeningBatch(db, otherItemId)
            insertOpeningMovement(db, batchId, otherItemId, 1, 100)
            db.execSQL(
                "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
                arrayOf(batchId)
            )

            assertStockOutRejected(
                db, batchId, otherItemId, -1, -100, "DAMAGED",
                invoiceRef = sale.invoiceRef
            )
            assertStockOutRejected(
                db, batchId, otherItemId, -1, -100, "DAMAGED",
                saleId = sale.saleId
            )
            val allocId = db.query(
                "SELECT allocId FROM sale_allocations WHERE lineId=?",
                arrayOf(sale.lineId)
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getLong(0)
            }
            assertStockOutRejected(
                db, batchId, otherItemId, -1, -100, "DAMAGED",
                saleId = sale.saleId, allocId = allocId
            )
            assertStockOutRejected(
                db, batchId, otherItemId, -1, -100, "DAMAGED",
                reversesMovementId = sale.openingMovementId
            )
            assertStockOutRejected(
                db, batchId, otherItemId, -1, -100, "DAMAGED",
                customerReturnId = 1L
            )
            assertStockOutRejected(
                db, batchId, otherItemId, -1, -100, "DAMAGED",
                purchaseCorrectionLineId = 1L
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    private data class SaleFixture(
        val saleId: Long,
        val itemId: Long,
        val batchId: Long,
        val lineId: Long,
        val invoiceRef: String,
        val openingMovementId: Long,
        val saleMovementId: Long
    )

    private fun prepareConfirmedSale(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        invoiceRef: String,
        cartUuid: String
    ): SaleFixture {
        val itemId = insertItem(db)
        val batchId = insertOpeningBatch(db, itemId)
        insertOpeningMovement(db, batchId, itemId, 1, 100)
        val openingMovementId = lastInsertId(db)
        val saleId = insertSaleInvoice(db, invoiceRef, cartUuid)
        val lineId = insertSaleLine(db, saleId, itemId)
        val allocId = insertSaleAllocation(db, lineId, batchId)
        db.execSQL(
            "UPDATE batches SET qtyRemaining=0, costRemaining=0 WHERE batchId=?",
            arrayOf(batchId)
        )
        val saleMovementId = insertSaleMovement(
            db, batchId, itemId, saleId, allocId, invoiceRef, -1, -100, 2
        )
        db.execSQL(
            "UPDATE sales_invoices SET status='CONFIRMED', confirmedAt=2 WHERE saleId=?",
            arrayOf(saleId)
        )
        return SaleFixture(
            saleId, itemId, batchId, lineId, invoiceRef, openingMovementId, saleMovementId
        )
    }

    private fun insertSaleInvoice(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        displayNo: String,
        cartUuid: String
    ): Long {
        db.execSQL(
            """INSERT INTO sales_invoices(
                displayNo,status,confirmedAt,cancelledAt,cancelReason,customerName,
                prescriptionImageName,grossTotal,discountTotal,netTotal,cartUuid
            ) VALUES(?,'PENDING',NULL,NULL,NULL,NULL,NULL,100,0,100,?)""",
            arrayOf(displayNo, cartUuid)
        )
        return lastInsertId(db)
    }

    private fun insertSaleLine(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        saleId: Long,
        itemId: Long
    ): Long {
        db.execSQL(
            """INSERT INTO sales_lines(
                saleId,itemId,unitType,qty,stripsPerBoxFrozen,baseQty,
                unitPrice,lineDiscount,lineTotal
            ) VALUES(?,?,'BOX',1,1,1,100,0,100)""",
            arrayOf(saleId, itemId)
        )
        return lastInsertId(db)
    }

    private fun insertSaleAllocation(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        lineId: Long,
        batchId: Long,
        qtyBase: Long = 1,
        revenueFrozen: Long = 100,
        costFrozen: Long = 100,
        referenceCostFrozen: Long = 100
    ): Long {
        db.execSQL(
            """INSERT INTO sale_allocations(
                lineId,batchId,qtyBase,revenueFrozen,costFrozen,referenceCostFrozen
            ) VALUES(?,?,?,?,?,?)""",
            arrayOf(lineId, batchId, qtyBase, revenueFrozen, costFrozen, referenceCostFrozen)
        )
        return lastInsertId(db)
    }

    private fun insertSaleMovement(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        saleId: Long,
        allocId: Long,
        invoiceRef: String,
        qtyDelta: Int,
        costDelta: Long,
        movementDate: Long
    ): Long {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(?,'SALE',?,?,?,?,?,?,?,NULL,NULL,NULL,NULL,NULL)""",
            arrayOf(movementDate, batchId, itemId, qtyDelta, costDelta, invoiceRef, saleId, allocId)
        )
        return lastInsertId(db)
    }

    private fun insertSaleCancelMovement(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        saleId: Long,
        invoiceRef: String,
        reversesMovementId: Long,
        qtyDelta: Int,
        costDelta: Long,
        movementDate: Long,
        reason: String
    ): Long {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(?,'SALE_CANCEL',?,?,?,?,?,?,NULL,?,?,NULL,NULL,NULL)""",
            arrayOf(
                movementDate, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                saleId, reversesMovementId, reason
            )
        )
        return lastInsertId(db)
    }

    private fun lastInsertId(db: androidx.sqlite.db.SupportSQLiteDatabase): Long =
        db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }

    private fun assertTriggerRejected(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        expectedMessage: String,
        operation: () -> Unit
    ) {
        var rejectionMessage: String? = null
        try {
            operation()
        } catch (error: android.database.sqlite.SQLiteConstraintException) {
            rejectionMessage = error.message
        }
        assertTrue(
            "Expected trigger rejection $expectedMessage, got: $rejectionMessage",
            rejectionMessage.orEmpty().contains(expectedMessage)
        )
    }


    private fun insertOpeningMovementWithLinks(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long?,
        itemId: Long,
        qtyDelta: Int,
        costDelta: Long,
        invoiceRef: String? = null,
        saleId: Long? = null,
        allocId: Long? = null,
        reversesMovementId: Long? = null,
        customerReturnId: Long? = null,
        purchaseCorrectionLineId: Long? = null
    ) {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(1,'OPENING',?,?,?,?,?,?,?, ?,NULL,NULL,?,?)""",
            arrayOf(
                batchId, itemId, qtyDelta, costDelta, invoiceRef, saleId,
                allocId, reversesMovementId, customerReturnId, purchaseCorrectionLineId
            )
        )
    }

    private fun insertPurchaseMovementWithDeferredReference(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        purchaseId: Long,
        customerReturnId: Long? = null,
        purchaseCorrectionLineId: Long? = null
    ) {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(1,'PURCHASE',?,?,1,100, 'PUR-' || ?,NULL,NULL,NULL,NULL,NULL,?,?)""",
            arrayOf(batchId, itemId, purchaseId, customerReturnId, purchaseCorrectionLineId)
        )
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

    @Test
    fun manualBatchAdjustmentPreservesLedgerAndAllowsCorrectedRemainingQuantity() {
        val db = helper.createDatabase(testDb, 16)
        try {
            DatabaseTriggersV9.ensureTriggers(db)
            val itemId = insertItem(db, "Manual batch adjustment item")
            val batchId = insertOpeningBatch(
                db, itemId, qtyReceived = 2, qtyRemaining = 2, costRemaining = 200
            )
            insertOpeningMovement(db, batchId, itemId, 2, 200)

            db.execSQL(
                "UPDATE batches SET qtyRemaining=3,costRemaining=300 WHERE batchId=?",
                arrayOf(batchId)
            )
            db.execSQL(
                """INSERT INTO stock_movements(
                    movementDate,type,batchId,itemId,qtyDelta,costDelta,reason,note
                ) VALUES(2,'BATCH_ADJUSTMENT',?,?,1,100,'MANUAL_BATCH_EDIT','increase')""",
                arrayOf(batchId, itemId)
            )
            db.execSQL(
                "UPDATE batches SET qtyRemaining=1,costRemaining=100 WHERE batchId=?",
                arrayOf(batchId)
            )
            db.execSQL(
                """INSERT INTO stock_movements(
                    movementDate,type,batchId,itemId,qtyDelta,costDelta,reason,note
                ) VALUES(3,'BATCH_ADJUSTMENT',?,?,-2,-200,'MANUAL_BATCH_EDIT','decrease')""",
                arrayOf(batchId, itemId)
            )

            val result = DatabaseVerifierV9.verify(db)
            assertTrue(result.errors.joinToString(), result.isValid)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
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


    private fun assertStockOutRejected(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        qtyDelta: Int,
        costDelta: Long,
        reason: String?,
        invoiceRef: String? = null,
        saleId: Long? = null,
        allocId: Long? = null,
        reversesMovementId: Long? = null,
        customerReturnId: Long? = null,
        purchaseCorrectionLineId: Long? = null
    ) {
        var rejected = false
        try {
            insertStockOutMovementWithFields(
                db, batchId, itemId, qtyDelta, costDelta, reason,
                invoiceRef, saleId, allocId, reversesMovementId,
                customerReturnId, purchaseCorrectionLineId
            )
        } catch (_: android.database.sqlite.SQLiteException) {
            rejected = true
        }
        assertTrue(
            "Invalid STOCK_OUT must be rejected (qty=$qtyDelta, cost=$costDelta, reason=$reason)",
            rejected
        )
    }

    private fun insertStockOutMovementWithFields(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        qtyDelta: Int,
        costDelta: Long,
        reason: String?,
        invoiceRef: String? = null,
        saleId: Long? = null,
        allocId: Long? = null,
        reversesMovementId: Long? = null,
        customerReturnId: Long? = null,
        purchaseCorrectionLineId: Long? = null
    ) {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(1,'STOCK_OUT',?,?,?,?,?,?,?,?,?,?,?,?)""",
            arrayOf(
                batchId, itemId, qtyDelta, costDelta, invoiceRef,
                saleId, allocId, reversesMovementId, reason, null,
                customerReturnId, purchaseCorrectionLineId
            )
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


    private fun insertTriggerSupplier(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        name: String = "Purchase trigger supplier"
    ): Long {
        db.execSQL(
            "INSERT INTO suppliers(name,phone,notes,isActive,createdAt) VALUES(?,NULL,NULL,1,1)",
            arrayOf(name)
        )
        return lastInsertId(db)
    }

    private fun insertTriggerPurchaseInvoice(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        supplierId: Long,
        netTotal: Long,
        requestUuid: String
    ): Long {
        db.execSQL(
            """INSERT INTO purchase_invoices(
                supplierId,supplierInvoiceNo,status,invoiceDate,generalDiscount,
                netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(?,NULL,'DRAFT',1,0,?,?,1,NULL)""",
            arrayOf(supplierId, netTotal, requestUuid)
        )
        return lastInsertId(db)
    }

    private fun insertTriggerPurchaseLine(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        purchaseId: Long,
        itemId: Long,
        paidBoxes: Int = 1,
        freeBoxes: Int = 0,
        paidQty: Int = paidBoxes,
        freeQty: Int = freeBoxes,
        unitPurchasePrice: Long = 100,
        lineTotal: Long = 100
    ): Long {
        db.execSQL(
            """INSERT INTO purchase_lines(
                purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,
                lineDiscount,expiryDate,costIsEstimated,paidBoxes,freeBoxes,
                unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(?,?,1,?,?,?,0,NULL,0,?,?,?, ?,0)""",
            arrayOf(
                purchaseId, itemId, paidQty, freeQty, lineTotal,
                paidBoxes, freeBoxes, unitPurchasePrice, unitPurchasePrice
            )
        )
        return lastInsertId(db)
    }

    private fun insertTriggerPurchaseBatch(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        itemId: Long,
        purchaseLineId: Long,
        qtyReceived: Int,
        qtyRemaining: Int,
        costRemaining: Long
    ): Long {
        db.execSQL(
            """INSERT INTO batches(
                itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,
                qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,
                costIsEstimated,salePrice,expiryDate,receivedAt,isSellable
            ) VALUES(?,1,'PURCHASE',?,NULL,?,?,0,?,100,0,NULL,NULL,1,1)""",
            arrayOf(itemId, purchaseLineId, qtyReceived, qtyRemaining, costRemaining)
        )
        return lastInsertId(db)
    }

    private fun insertTriggerPurchaseMovement(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        batchId: Long,
        itemId: Long,
        qtyDelta: Int,
        costDelta: Long,
        invoiceRef: String
    ): Long {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,
                purchaseCorrectionLineId
            ) VALUES(1,'PURCHASE',?,?,?,?,?,NULL,NULL,NULL,NULL,NULL,NULL,NULL)""",
            arrayOf(batchId, itemId, qtyDelta, costDelta, invoiceRef)
        )
        return lastInsertId(db)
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
