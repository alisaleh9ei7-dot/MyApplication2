package com.example.myapplication.data.v9.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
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

    private data class CorruptionFixture(
        val checkName: String,
        val corrupt: (SupportSQLiteDatabase) -> Unit
    )

    @Test
    fun integrityCheckFailureIsReportedByDirectSqlVerifier() {
        val db = helper.createDatabase(testDb, 16)
        try {
            db.execSQL(
                "CREATE TABLE integrity_check_fixture (value INTEGER NOT NULL CHECK(value > 0))"
            )
            db.execSQL("PRAGMA ignore_check_constraints = ON")
            db.execSQL("INSERT INTO integrity_check_fixture(value) VALUES(0)")
            db.execSQL("PRAGMA ignore_check_constraints = OFF")

            val result = DatabaseVerifierV9.verify(db)
            assertTrue(
                "Expected sqlite_integrity_check in errors, actual: ${result.errors}",
                result.errors.contains("sqlite_integrity_check")
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun foreignKeyCheckFailureIsReportedByDirectSqlVerifier() {
        val db = helper.createDatabase(testDb, 16)
        try {
            db.execSQL("PRAGMA foreign_keys=OFF")
            db.execSQL(
                "INSERT INTO item_changes(itemId, changedAt, fieldName) VALUES(999999, 1, 'test')"
            )

            val result = DatabaseVerifierV9.verify(db)
            assertTrue(
                "Expected sqlite_foreign_key_check in errors, actual: ${result.errors}",
                result.errors.any { it.startsWith("sqlite_foreign_key_check") }
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun emptySchema16DatabasePassesAllDirectSqlChecks() {
        val db = helper.createDatabase(testDb, 16)
        try {
            val result = DatabaseVerifierV9.verify(db)
            assertTrue(result.errors.joinToString(), result.isValid)
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun negativeActiveSupplierPaymentIsReportedByDirectSqlVerifier() {
        val db = helper.createDatabase(testDb, 16)
        try {
            val supplierId = insertSupplier(db)
            insertSupplierEntry(db, supplierId = supplierId, type = "PAYMENT", amount = -1)

            val result = DatabaseVerifierV9.verify(db)
            assertTrue(
                "Expected negative_confirmed_purchase_or_supplier_payment in errors, actual: ${result.errors}",
                result.errors.any { it.startsWith("negative_confirmed_purchase_or_supplier_payment") }
            )
        } finally {
            db.close()
            InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(testDb)
        }
    }

    @Test
    fun everyNamedVerifyDataCheckHasAnIntentionalCorruptionFixture() {
        val fixtures = listOf(
            CorruptionFixture("unsupported_movement_type") { db ->
                insertMovement(db, itemId = 1, type = "UNSUPPORTED")
            },
            CorruptionFixture("unsupported_batch_source") { db ->
                insertBatch(db, itemId = 1, source = "UNSUPPORTED")
            },
            CorruptionFixture("non_box_item_factor") { db ->
                insertItem(db, stripsPerBox = 10)
            },
            CorruptionFixture("non_box_purchase_line") { db ->
                insertPurchaseLine(db, purchaseId = 1, itemId = 1, baseUnitsPerBox = 2)
            },
            CorruptionFixture("non_box_batch") { db ->
                insertBatch(db, itemId = 1, baseUnitsPerBox = 2)
            },
            CorruptionFixture("non_box_sale_line") { db ->
                val saleId = insertSaleInvoice(db)
                insertSaleLine(db, saleId = saleId, itemId = 1, unitType = "STRIP")
            },
            CorruptionFixture("sale_invoice_state_or_timing") { db ->
                insertSaleInvoice(db, status = "CONFIRMED", confirmedAt = null)
            },
            CorruptionFixture("purchase_invoice_state_or_timing") { db ->
                insertPurchaseInvoice(db, status = "DRAFT", confirmedAt = 1)
            },
            CorruptionFixture("sale_line_totals") { db ->
                insertSaleInvoice(db, grossTotal = 1)
            },
            CorruptionFixture("sale_line_values") { db ->
                val saleId = insertSaleInvoice(db)
                insertSaleLine(db, saleId = saleId, itemId = 1, qty = 0)
            },
            CorruptionFixture("pending_sale_has_postings") { db ->
                val saleId = insertSaleInvoice(db)
                insertMovement(db, itemId = 1, type = "SALE", saleId = saleId)
            },
            CorruptionFixture("confirmed_sale_allocation_totals") { db ->
                val saleId = insertSaleInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                insertSaleLine(db, saleId = saleId, itemId = 1)
            },
            CorruptionFixture("sale_reference_cost_snapshot_mismatch") { db ->
                insertItem(db)
                insertSupplier(db)
                val purchaseId = insertPurchaseInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                val purchaseLineId = insertPurchaseLine(
                    db, purchaseId = purchaseId, itemId = 1, paidBoxes = 1,
                    paidQty = 1, lineTotal = 10, unitPurchasePrice = 10
                )
                val batchId = insertBatch(
                    db, itemId = 1, source = "PURCHASE", purchaseLineId = purchaseLineId,
                    qtyReceived = 1, qtyRemaining = 0, costRemaining = 0
                )
                val saleId = insertSaleInvoice(db, status = "CONFIRMED", confirmedAt = 2)
                val lineId = insertSaleLine(db, saleId = saleId, itemId = 1)
                insertAllocation(db, lineId, batchId, referenceCostFrozen = 0)
            },
            CorruptionFixture("sale_allocation_without_matching_movement") { db ->
                insertItem(db)
                val batchId = insertBatch(db, itemId = 1)
                val saleId = insertSaleInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                val lineId = insertSaleLine(db, saleId = saleId, itemId = 1)
                insertAllocation(db, lineId, batchId)
            },
            CorruptionFixture("sale_movement_without_allocation") { db ->
                insertItem(db)
                val batchId = insertBatch(db, itemId = 1)
                val saleId = insertSaleInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                insertSaleLine(db, saleId = saleId, itemId = 1)
                insertMovement(
                    db, itemId = 1, type = "SALE", batchId = batchId, saleId = saleId,
                    allocId = 999, qtyDelta = -1, costDelta = -1
                )
            },
            CorruptionFixture("sale_movement_timestamp_mismatch") { db ->
                insertItem(db)
                val batchId = insertBatch(db, itemId = 1)
                val saleId = insertSaleInvoice(db, status = "CONFIRMED", confirmedAt = 2)
                insertMovement(
                    db, itemId = 1, type = "SALE", batchId = batchId, saleId = saleId,
                    movementDate = 1, qtyDelta = -1, costDelta = -1
                )
            },
            CorruptionFixture("sale_cancel_reversal_mismatch") { db ->
                insertItem(db)
                val batchId = insertBatch(db, itemId = 1)
                val saleId = insertSaleInvoice(
                    db, status = "CANCELLED", confirmedAt = 1,
                    cancelledAt = 2, cancelReason = "test"
                )
                insertMovement(
                    db, itemId = 1, type = "SALE", batchId = batchId, saleId = saleId,
                    invoiceRef = "INV-TEST", qtyDelta = -1, costDelta = -1
                )
            },
            CorruptionFixture("orphan_or_duplicate_sale_cancel") { db ->
                insertMovement(db, itemId = 1, type = "SALE_CANCEL", qtyDelta = 1)
            },
            CorruptionFixture("purchase_line_values") { db ->
                insertSupplier(db)
                val purchaseId = insertPurchaseInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                insertPurchaseLine(
                    db, purchaseId = purchaseId, itemId = 1, baseUnitsPerBox = 2,
                    paidBoxes = 1, paidQty = 1
                )
            },
            CorruptionFixture("purchase_invoice_total") { db ->
                insertSupplier(db)
                insertPurchaseInvoice(db, status = "CONFIRMED", confirmedAt = 1)
            },
            CorruptionFixture("purchase_posting_mismatch") { db ->
                insertSupplier(db)
                val purchaseId = insertPurchaseInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                insertPurchaseLine(
                    db, purchaseId = purchaseId, itemId = 1, paidBoxes = 1,
                    paidQty = 1, lineTotal = 10, unitPurchasePrice = 10
                )
            },
            CorruptionFixture("purchase_duplicate_batch_or_movement") { db ->
                insertSupplier(db)
                val purchaseId = insertPurchaseInvoice(db, status = "CONFIRMED", confirmedAt = 1)
                insertPurchaseLine(
                    db, purchaseId = purchaseId, itemId = 1, paidBoxes = 1,
                    paidQty = 1, lineTotal = 10, unitPurchasePrice = 10
                )
            },
            CorruptionFixture("batch_balance_bounds") { db ->
                insertBatch(db, itemId = 1, qtyReceived = 1, qtyRemaining = -1)
            },
            CorruptionFixture("batch_ledger_quantity_mismatch") { db ->
                insertBatch(db, itemId = 1, qtyReceived = 2, qtyRemaining = 1)
            },
            CorruptionFixture("batch_ledger_cost_mismatch") { db ->
                insertBatch(db, itemId = 1, qtyReceived = 1, qtyRemaining = 1, costRemaining = 1)
            },
            CorruptionFixture("opening_batch_movement_mismatch") { db ->
                insertBatch(db, itemId = 1, source = "OPENING")
            },
            CorruptionFixture("purchase_batch_movement_mismatch") { db ->
                insertBatch(db, itemId = 1, source = "PURCHASE", purchaseLineId = null)
            },
            CorruptionFixture("stock_out_movement_invalid") { db ->
                insertMovement(db, itemId = 1, type = "STOCK_OUT", qtyDelta = 1)
            },
            CorruptionFixture("movement_link_shape_invalid") { db ->
                insertMovement(db, itemId = 1, type = "OPENING", qtyDelta = -1)
            },
            CorruptionFixture("supplier_entry_values") { db ->
                insertSupplier(db)
                insertSupplierEntry(db, supplierId = 1, type = "UNSUPPORTED")
            },
            CorruptionFixture("unsupported_active_supplier_receipt") { db ->
                insertSupplier(db)
                insertSupplierEntry(db, supplierId = 1, type = "RECEIPT")
            },
            CorruptionFixture("duplicate_active_supplier_opening") { db ->
                insertSupplier(db)
                insertSupplierEntry(db, supplierId = 1, type = "OPENING")
                insertSupplierEntry(db, supplierId = 1, type = "OPENING")
            },
            CorruptionFixture("negative_confirmed_purchase_or_supplier_payment") { db ->
                insertSupplier(db)
                insertPurchaseInvoice(db, status = "CONFIRMED", confirmedAt = 1, netTotal = -1)
            },
            CorruptionFixture("expense_cash_link_invalid") { db ->
                db.execSQL(
                    """INSERT INTO cash_entries(entryDate,type,amount,note,status,expenseId)
                       VALUES(1,'CASH_OUT',100,'orphan expense link','ACTIVE',999)"""
                )
            },
            CorruptionFixture("customer_returns_not_supported") { db ->
                db.execSQL(
                    """INSERT INTO customer_returns(
                        allocId,qtyBase,refundAmount,costAmount,quarantineBatchId,returnedAt,reason
                    ) VALUES(1,1,0,0,1,1,'unsupported')"""
                )
            }
        )

        val expectedNames = setOf(
            "unsupported_movement_type", "unsupported_batch_source", "non_box_item_factor",
            "non_box_purchase_line", "non_box_batch", "non_box_sale_line",
            "sale_invoice_state_or_timing", "purchase_invoice_state_or_timing",
            "sale_line_totals", "sale_line_values", "pending_sale_has_postings",
            "confirmed_sale_allocation_totals", "sale_reference_cost_snapshot_mismatch",
            "sale_allocation_without_matching_movement", "sale_movement_without_allocation",
            "sale_movement_timestamp_mismatch", "sale_cancel_reversal_mismatch",
            "orphan_or_duplicate_sale_cancel", "purchase_line_values", "purchase_invoice_total",
            "purchase_posting_mismatch", "purchase_duplicate_batch_or_movement",
            "batch_balance_bounds", "batch_ledger_quantity_mismatch", "batch_ledger_cost_mismatch",
            "opening_batch_movement_mismatch", "purchase_batch_movement_mismatch",
            "stock_out_movement_invalid", "movement_link_shape_invalid", "supplier_entry_values",
            "unsupported_active_supplier_receipt", "duplicate_active_supplier_opening",
            "negative_confirmed_purchase_or_supplier_payment", "expense_cash_link_invalid",
            "customer_returns_not_supported"
        )
        assertTrue(
            "Fixture list must match every named verifier check",
            fixtures.map { it.checkName }.toSet() == expectedNames &&
                fixtures.size == expectedNames.size
        )

        fixtures.forEachIndexed { index, fixture ->
            val dbName = "v9_verifier_corruption_$index.db"
            val db = helper.createDatabase(dbName, 16)
            try {
                // Deliberately corrupt fixtures must be visible to direct SQL verification;
                // foreign-key violations are independently reported by verifyData as well.
                db.execSQL("PRAGMA foreign_keys=OFF")
                fixture.corrupt(db)
                val result = DatabaseVerifierV9.verify(db)
                assertTrue(
                    "${fixture.checkName} was not reported. Actual errors: ${result.errors}",
                    result.errors.any { it.startsWith(fixture.checkName) }
                )
            } finally {
                db.close()
                InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
            }
        }
    }

    private fun insertItem(
        db: SupportSQLiteDatabase,
        stripsPerBox: Int? = null
    ): Long {
        db.execSQL(
            """INSERT INTO items(
                tradeName,activeIngredient,strength,dosageForm,company,category,
                location,barcode,requiresPrescription,stripsPerBox,boxSalePrice,
                reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES('Verifier item','','','','','',NULL,NULL,0,?,NULL,0,1,1,0)""",
            arrayOf(stripsPerBox)
        )
        return lastId(db)
    }

    private fun insertSupplier(db: SupportSQLiteDatabase): Long {
        db.execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Verifier supplier',1,1)")
        return lastId(db)
    }

    private fun insertSupplierEntry(
        db: SupportSQLiteDatabase,
        supplierId: Long,
        type: String,
        amount: Long = 1
    ) {
        db.execSQL(
            """INSERT INTO supplier_entries(
                supplierId,type,amount,entryDate,status,cancelReason,cancelledAt
            ) VALUES(?,?,?,1,'ACTIVE',NULL,NULL)""",
            arrayOf(supplierId, type, amount)
        )
    }

    private fun insertPurchaseInvoice(
        db: SupportSQLiteDatabase,
        status: String = "DRAFT",
        confirmedAt: Long? = null,
        netTotal: Long = 0
    ): Long {
        db.execSQL(
            """INSERT INTO purchase_invoices(
                supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(1,?,1,0,?,'verifier-purchase-' || lower(hex(randomblob(4))),1,?)""",
            arrayOf(status, netTotal, confirmedAt)
        )
        return lastId(db)
    }

    private fun insertPurchaseLine(
        db: SupportSQLiteDatabase,
        purchaseId: Long,
        itemId: Long,
        baseUnitsPerBox: Int = 1,
        paidBoxes: Int = 0,
        paidQty: Int = 0,
        lineTotal: Long = 0,
        unitPurchasePrice: Long = 0
    ): Long {
        db.execSQL(
            """INSERT INTO purchase_lines(
                purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(?,?,?, ?,0,?,0,0,?,0,?,0,0)""",
            arrayOf(
                purchaseId, itemId, baseUnitsPerBox, paidQty, lineTotal,
                paidBoxes, unitPurchasePrice
            )
        )
        return lastId(db)
    }

    private fun insertBatch(
        db: SupportSQLiteDatabase,
        itemId: Long,
        source: String = "OPENING",
        purchaseLineId: Long? = null,
        baseUnitsPerBox: Int = 1,
        qtyReceived: Long = 1,
        qtyRemaining: Long = 1,
        costRemaining: Long = 0
    ): Long {
        db.execSQL(
            """INSERT INTO batches(
                itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,
                qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,
                costIsEstimated,salePrice,expiryDate,receivedAt,isSellable
            ) VALUES(?,?,?, ?,NULL,?,?,0,?,0,0,NULL,NULL,1,1)""",
            arrayOf(
                itemId, baseUnitsPerBox, source, purchaseLineId,
                qtyReceived, qtyRemaining, costRemaining
            )
        )
        return lastId(db)
    }

    private fun insertSaleInvoice(
        db: SupportSQLiteDatabase,
        status: String = "PENDING",
        confirmedAt: Long? = null,
        cancelledAt: Long? = null,
        cancelReason: String? = null,
        grossTotal: Long = 0
    ): Long {
        db.execSQL(
            """INSERT INTO sales_invoices(
                displayNo,status,confirmedAt,cancelledAt,cancelReason,customerName,
                prescriptionImageName,grossTotal,discountTotal,netTotal,cartUuid
            ) VALUES('INV-VERIFIER-' || lower(hex(randomblob(4))),?,?,?,?,NULL,NULL,?,0,?,'cart-' || lower(hex(randomblob(4))))""",
            arrayOf(status, confirmedAt, cancelledAt, cancelReason, grossTotal, grossTotal)
        )
        return lastId(db)
    }

    private fun insertSaleLine(
        db: SupportSQLiteDatabase,
        saleId: Long,
        itemId: Long,
        unitType: String = "BOX",
        qty: Long = 1
    ): Long {
        db.execSQL(
            """INSERT INTO sales_lines(
                saleId,itemId,unitType,qty,stripsPerBoxFrozen,baseQty,
                unitPrice,lineDiscount,lineTotal
            ) VALUES(?,?,?, ?,1,?,100,0,100)""",
            arrayOf(saleId, itemId, unitType, qty, qty)
        )
        return lastId(db)
    }

    private fun insertAllocation(
        db: SupportSQLiteDatabase,
        lineId: Long,
        batchId: Long,
        referenceCostFrozen: Long = 0
    ) {
        db.execSQL(
            """INSERT INTO sale_allocations(
                lineId,batchId,qtyBase,revenueFrozen,costFrozen,referenceCostFrozen
            ) VALUES(?,?,1,100,1,?)""",
            arrayOf(lineId, batchId, referenceCostFrozen)
        )
    }

    private fun insertMovement(
        db: SupportSQLiteDatabase,
        itemId: Long,
        type: String,
        batchId: Long? = null,
        saleId: Long? = null,
        allocId: Long? = null,
        reversesMovementId: Long? = null,
        movementDate: Long = 1,
        invoiceRef: String? = null,
        qtyDelta: Long = 1,
        costDelta: Long = 0
    ) {
        db.execSQL(
            """INSERT INTO stock_movements(
                movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,
                saleId,allocId,reversesMovementId,reason,note,customerReturnId,purchaseCorrectionLineId
            ) VALUES(?,?,?,?,?,?,?,?,?,?,NULL,NULL,NULL,NULL)""",
            arrayOf(
                movementDate, type, batchId, itemId, qtyDelta, costDelta,
                invoiceRef, saleId, allocId, reversesMovementId
            )
        )
    }

    private fun lastId(db: SupportSQLiteDatabase): Long =
        db.query("SELECT last_insert_rowid()").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
}
