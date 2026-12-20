package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.UnitType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
class SalePostingV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "sale_posting_v9_test.db"
    private val now = 1_800_000_000_000L
    private var db: PharmacyDatabaseV9? = null

    @After
    fun tearDown() {
        db?.close()
        db = null
        context.deleteDatabase(dbName)
    }

    @Test
    fun partialThenFinalSaleAllocatesExactRemainingCost_andCancellationRestoresFrozenCost() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Test medicine", createdAt = now)
        )
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            """INSERT INTO batches (
                itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
            ) VALUES (?, 1, 'OPENING', NULL, NULL, 3, 3, 0, 1000, 333, 0, NULL, NULL, ?, 1)""",
            arrayOf(itemId, now)
        )
        val batchId = sql.query(
            "SELECT batchId FROM batches WHERE itemId = ? AND source = 'OPENING' AND receivedAt = ? ORDER BY batchId DESC LIMIT 1",
            arrayOf(itemId.toString(), now.toString())
        ).use { c ->
            check(c.moveToFirst())
            c.getLong(0)
        }
        sql.execSQL(
            """INSERT INTO stock_movements (
                movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                purchaseCorrectionLineId
            ) VALUES (?, 'OPENING', ?, ?, 3, 1000, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)""",
            arrayOf(now, batchId, itemId)
        )

        val firstSaleId = insertPendingSale(database, itemId, "INV-TEST-1", "cart-1", 1, 1_000L, UnitType.BOX)
        val clock = FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        val saleService = SaleServiceV9(database, clock)
        assertTrue(saleService.confirmPendingSale(firstSaleId) is SaleConfirmationResultV9.Confirmed)
        assertBatchBalance(database, batchId, expectedQty = 2L, expectedCost = 667L)
        sql.query(
            "SELECT qtyBase, costFrozen FROM sale_allocations WHERE lineId IN (SELECT lineId FROM sales_lines WHERE saleId = ?)",
            arrayOf(firstSaleId.toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1L, c.getLong(0))
            assertEquals(333L, c.getLong(1))
        }

        val secondSaleId = insertPendingSale(database, itemId, "INV-TEST-2", "cart-2", 2, 1_000L, UnitType.BOX)
        assertTrue(saleService.confirmPendingSale(secondSaleId) is SaleConfirmationResultV9.Confirmed)
        assertBatchBalance(database, batchId, expectedQty = 0L, expectedCost = 0L)

        sql.query(
            "SELECT qtyBase, costFrozen FROM sale_allocations WHERE lineId IN (SELECT lineId FROM sales_lines WHERE saleId = ?)",
            arrayOf(secondSaleId.toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2L, c.getLong(0))
            assertEquals(667L, c.getLong(1))
        }

        val cancellation = SaleCancellationServiceV9(database, clock)
            .cancelConfirmedSale(secondSaleId, "test reversal")
        assertTrue(cancellation is SaleCancellationResultV9.Cancelled)
        assertBatchBalance(database, batchId, expectedQty = 2L, expectedCost = 667L)

        val verification = DatabaseVerifierV9.verify(sql)
        assertTrue(verification.errors.joinToString(), verification.isValid)

        sql.query(
            "SELECT qtyDelta, costDelta FROM stock_movements WHERE saleId = ? AND type = 'SALE_CANCEL'",
            arrayOf(secondSaleId.toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2L, c.getLong(0))
            assertEquals(667L, c.getLong(1))
        }
    }

    @Test
    fun rejectsStripSaleWithoutPostingStockOrLedger() = runBlocking {
        val database = newDatabase(installTriggers = false)
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Box only medicine", createdAt = now)
        )
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            """INSERT INTO batches (
                itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
            ) VALUES (?, 1, 'OPENING', NULL, NULL, 2, 2, 0, 500, 250, 0, NULL, NULL, ?, 1)""",
            arrayOf(itemId, now)
        )
        val saleId = insertPendingSale(
            database, itemId, "INV-TEST-STRIP", "cart-strip", 1, 100L, UnitType.STRIP
        )

        val result = SaleServiceV9(
            database, FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        ).confirmPendingSale(saleId)

        assertEquals(SaleConfirmationResultV9.InvalidSaleLine, result)
        sql.query("SELECT qtyRemaining, costRemaining FROM batches", emptyArray<Any?>()).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2L, c.getLong(0))
            assertEquals(500L, c.getLong(1))
        }
        sql.query("SELECT COUNT(*) FROM stock_movements WHERE saleId = ?", arrayOf(saleId.toString())).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM sale_allocations", emptyArray<Any?>()).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
    }

    private suspend fun insertPendingSale(
        database: PharmacyDatabaseV9,
        itemId: Long,
        displayNo: String,
        cartUuid: String,
        qty: Long,
        unitPrice: Long,
        unitType: UnitType
    ): Long {
        val sql = database.openHelper.writableDatabase
        val total = Math.multiplyExact(qty, unitPrice)
        sql.execSQL(
            """INSERT INTO sales_invoices (
                displayNo, status, confirmedAt, cancelledAt, cancelReason, customerName,
                prescriptionImageName, grossTotal, discountTotal, netTotal, cartUuid
            ) VALUES (?, 'PENDING', NULL, NULL, NULL, NULL, NULL, ?, 0, ?, ?)""",
            arrayOf(displayNo, total, total, cartUuid)
        )
        val saleId = sql.query(
            "SELECT saleId FROM sales_invoices WHERE displayNo = ?",
            arrayOf(displayNo)
        ).use { c ->
            check(c.moveToFirst())
            c.getLong(0)
        }
        sql.execSQL(
            """INSERT INTO sales_lines (
                saleId, itemId, unitType, qty, stripsPerBoxFrozen, baseQty,
                unitPrice, lineDiscount, lineTotal
            ) VALUES (?, ?, ?, ?, 1, ?, ?, 0, ?)""",
            arrayOf(saleId, itemId, unitType.name, qty, qty, unitPrice, total)
        )
        return saleId
    }

    private fun assertBatchBalance(
        database: PharmacyDatabaseV9,
        batchId: Long,
        expectedQty: Long,
        expectedCost: Long
    ) {
        database.openHelper.writableDatabase.query(
            "SELECT qtyRemaining, costRemaining FROM batches WHERE batchId = ?",
            arrayOf(batchId.toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(expectedQty, c.getLong(0))
            assertEquals(expectedCost, c.getLong(1))
        }
    }

    private fun newDatabase(installTriggers: Boolean = true): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        val database = Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        if (installTriggers) {
            DatabaseTriggersV9.ensureTriggers(database.openHelper.writableDatabase)
        }
        return database.also { db = it }
    }
}
