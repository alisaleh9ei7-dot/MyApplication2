package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.UnitType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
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

    @Before
    fun setUp() {
        DatabaseReadinessGate.markReadyForTests()
    }

    @After
    fun tearDown() {
        db?.close()
        db = null
        context.deleteDatabase(dbName)
        DatabaseReadinessGate.resetForTests()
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
            "SELECT qtyBase, costFrozen, basicPurchasePriceFrozen FROM sale_allocations WHERE lineId IN (SELECT lineId FROM sales_lines WHERE saleId = ?)",
            arrayOf(firstSaleId.toString())
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1L, c.getLong(0))
            assertEquals(333L, c.getLong(1))
            assertTrue(c.isNull(2))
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
    fun purchasedBatchSaleFreezesReferenceCostAtOriginalPurchasePriceIncludingFreeBoxes() = runBlocking {
        val database=newDatabase()
        val itemId=database.itemDao().insert(ItemEntity(tradeName="Promotion medicine",createdAt=now))
        val sql=database.openHelper.writableDatabase
        sql.execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Test supplier',1,?)",arrayOf(now))
        sql.execSQL("""INSERT INTO purchase_invoices(purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt)
            VALUES(1,1,'DRAFT',?,0,0,'purchase-test',?)""",arrayOf(now,now))
        sql.execSQL("""INSERT INTO purchase_lines(lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta)
            VALUES(1,1,?,1,1,1,100,0,0,1,1,100,50,0)""",arrayOf(itemId))
        sql.execSQL("""INSERT INTO batches(batchId,itemId,baseUnitsPerBox,source,purchaseLineId,qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,costIsEstimated,receivedAt,isSellable,basicPurchasePrice)
            VALUES(1,?,1,'PURCHASE',1,2,2,0,100,50,0,?,1,150)""",arrayOf(itemId,now))
        sql.execSQL("""INSERT INTO stock_movements(movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef)
            VALUES(?,'PURCHASE',1,?,2,100,'PUR-1')""",arrayOf(now,itemId))
        sql.execSQL("UPDATE purchase_invoices SET status='CONFIRMED',confirmedAt=?,netTotal=100 WHERE purchaseId=1",arrayOf(now))
        val saleId=insertPendingSale(database,itemId,"INV-PROMO-1","cart-promo",1,200L,UnitType.BOX)
        val result=SaleServiceV9(database,FixedAppClock(now,TimeZone.getTimeZone("UTC"))).confirmPendingSale(saleId)
        assertTrue(result is SaleConfirmationResultV9.Confirmed)
        sql.query("SELECT costFrozen,referenceCostFrozen,basicPurchasePriceFrozen FROM sale_allocations WHERE lineId IN (SELECT lineId FROM sales_lines WHERE saleId=?)",arrayOf(saleId.toString())).use{
            assertTrue(it.moveToFirst())
            assertEquals(50L,it.getLong(0))
            assertEquals(100L,it.getLong(1))
            assertEquals(150L,it.getLong(2))
        }
    }


    @Test
    fun saleAcrossPurchasedBatchesFreezesEachBatchBasicPurchasePrice() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(ItemEntity(tradeName = "Two batch medicine", createdAt = now))
        val sql = database.openHelper.writableDatabase
        sql.execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Two batch supplier',1,?)", arrayOf(now))
        sql.execSQL("""INSERT INTO purchase_invoices(purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt)
            VALUES(1,1,'DRAFT',?,0,300,'two-batch-purchase',?,NULL)""", arrayOf(now, now))
        sql.execSQL("""INSERT INTO purchase_lines(lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta)
            VALUES(1,1,?,1,1,1,100,0,0,1,1,100,50,0)""", arrayOf(itemId))
        sql.execSQL("""INSERT INTO purchase_lines(lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta)
            VALUES(2,1,?,1,1,1,200,0,0,1,1,200,100,0)""", arrayOf(itemId))
        sql.execSQL("""INSERT INTO batches(batchId,itemId,baseUnitsPerBox,source,purchaseLineId,qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,costIsEstimated,receivedAt,isSellable,basicPurchasePrice)
            VALUES(1,?,1,'PURCHASE',1,2,2,0,100,50,0,?,1,100)""", arrayOf(itemId, now))
        sql.execSQL("""INSERT INTO batches(batchId,itemId,baseUnitsPerBox,source,purchaseLineId,qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,costIsEstimated,receivedAt,isSellable,basicPurchasePrice)
            VALUES(2,?,1,'PURCHASE',2,2,2,0,200,100,0,?,1,200)""", arrayOf(itemId, now + 1))
        sql.execSQL("""INSERT INTO stock_movements(movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef)
            VALUES(?,'PURCHASE',1,?,2,100,'PUR-1')""", arrayOf(now, itemId))
        sql.execSQL("""INSERT INTO stock_movements(movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef)
            VALUES(?,'PURCHASE',2,?,2,200,'PUR-1')""", arrayOf(now + 1, itemId))
        sql.execSQL(
            "UPDATE purchase_invoices SET status='CONFIRMED', confirmedAt=? WHERE purchaseId=1",
            arrayOf(now + 2)
        )

        val saleId = insertPendingSale(database, itemId, "INV-TWO-BATCH", "cart-two-batch", 3, 300L, UnitType.BOX)
        val result = SaleServiceV9(database, FixedAppClock(now + 2, TimeZone.getTimeZone("UTC")))
            .confirmPendingSale(saleId)
        assertTrue(result is SaleConfirmationResultV9.Confirmed)

        sql.query(
            """SELECT a.batchId, a.qtyBase, a.costFrozen, a.basicPurchasePriceFrozen
               FROM sale_allocations a
               INNER JOIN sales_lines l ON l.lineId = a.lineId
               WHERE l.saleId = ? ORDER BY a.batchId""",
            arrayOf(saleId.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1L, cursor.getLong(0))
            assertEquals(2L, cursor.getLong(1))
            assertEquals(100L, cursor.getLong(2))
            assertEquals(200L, cursor.getLong(3))
            assertTrue(cursor.moveToNext())
            assertEquals(2L, cursor.getLong(0))
            assertEquals(1L, cursor.getLong(1))
            assertEquals(100L, cursor.getLong(2))
            assertEquals(200L, cursor.getLong(3))
            assertTrue(!cursor.moveToNext())
        }

        // Cancellation must restore both batches using the original frozen actual costs,
        // while leaving each allocation's frozen basic purchase price untouched.
        val cancellation = SaleCancellationServiceV9(
            database, FixedAppClock(now + 3, TimeZone.getTimeZone("UTC"))
        ).cancelConfirmedSale(saleId, "two-batch cancellation")
        assertEquals(SaleCancellationResultV9.Cancelled(saleId, 2), cancellation)

        assertBatchBalance(database, 1L, expectedQty = 2L, expectedCost = 100L)
        assertBatchBalance(database, 2L, expectedQty = 2L, expectedCost = 200L)

        sql.query(
            """SELECT a.batchId, a.qtyBase, a.costFrozen, a.basicPurchasePriceFrozen
               FROM sale_allocations a
               INNER JOIN sales_lines l ON l.lineId = a.lineId
               WHERE l.saleId = ? ORDER BY a.batchId""",
            arrayOf(saleId.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1L, cursor.getLong(0))
            assertEquals(2L, cursor.getLong(1))
            assertEquals(100L, cursor.getLong(2))
            assertEquals(200L, cursor.getLong(3))
            assertTrue(cursor.moveToNext())
            assertEquals(2L, cursor.getLong(0))
            assertEquals(1L, cursor.getLong(1))
            assertEquals(100L, cursor.getLong(2))
            assertEquals(200L, cursor.getLong(3))
            assertTrue(!cursor.moveToNext())
        }

        sql.query(
            """SELECT COUNT(*)
               FROM stock_movements cancelled
               INNER JOIN stock_movements original
                 ON original.movementId = cancelled.reversesMovementId
               WHERE cancelled.saleId = ? AND cancelled.type = 'SALE_CANCEL'
                 AND original.type = 'SALE'
                 AND cancelled.qtyDelta = -original.qtyDelta
                 AND cancelled.costDelta = -original.costDelta""",
            arrayOf(saleId.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(2, cursor.getInt(0))
        }
        val verification = DatabaseVerifierV9.verify(sql)
        assertTrue(verification.errors.joinToString(), verification.isValid)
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


    @Test
    fun retryWithSameRequestKeyUsesFrozenPayloadAfterItemChanges_andDifferentPayloadConflicts() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Retry medicine", boxSalePrice = 1_000L, createdAt = now)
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
        val batchId = sql.query(
            "SELECT batchId FROM batches WHERE itemId = ? AND receivedAt = ?",
            arrayOf(itemId.toString(), now.toString())
        ).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getLong(0)
        }
        sql.execSQL(
            """INSERT INTO stock_movements (
                movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                purchaseCorrectionLineId
            ) VALUES (?, 'OPENING', ?, ?, 2, 500, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)""",
            arrayOf(now, batchId, itemId)
        )

        val clock = FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        val service = SaleDraftServiceV9(database, clock)
        val cartUuid = "33333333-3333-4333-8333-333333333333"
        val payload = listOf(SaleLineDraftV9(itemId, 1L, 1_000L))
        val created = service.createPendingSale(cartUuid, null, payload)
        assertTrue(created is SaleDraftResultV9.Created)
        val original = created as SaleDraftResultV9.Created

        sql.execSQL(
            "UPDATE items SET boxSalePrice = 2000, isActive = 0 WHERE itemId = ?",
            arrayOf(itemId)
        )

        assertEquals(
            SaleDraftResultV9.AlreadyCreated(original.saleId, original.displayNo),
            service.createPendingSale(cartUuid, null, payload)
        )
        assertEquals(
            SaleDraftResultV9.RequestKeyConflict,
            service.createPendingSale(
                cartUuid,
                null,
                listOf(SaleLineDraftV9(itemId, 2L, 1_000L))
            )
        )
        sql.query("SELECT COUNT(*) FROM sales_invoices WHERE cartUuid = ?", arrayOf(cartUuid)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
    }

    @Test
    fun saleExcludesExpiredBatchesAndAllocatesByNearestValidExpiry() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Expiry FEFO medicine", boxSalePrice = 1_000L, createdAt = now)
        )
        val clock = FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        val today = java.time.Instant.ofEpochMilli(now)
            .atZone(java.time.ZoneId.of("UTC")).toLocalDate().toEpochDay()
        val expiryDays = listOf(today - 1L, today + 5L, today + 20L)
        val sql = database.openHelper.writableDatabase

        val batchIds = expiryDays.mapIndexed { index, expiryDay ->
            val receivedAt = now + index
            sql.execSQL(
                """INSERT INTO batches (
                    itemId, baseUnitsPerBox, source, purchaseLineId, parentBatchId,
                    qtyReceived, qtyRemaining, qtySupplierReturned, costRemaining, unitCost,
                    costIsEstimated, salePrice, expiryDate, receivedAt, isSellable
                ) VALUES (?, 1, 'OPENING', NULL, NULL, 1, 1, 0, 100, 100, 0, 1000, ?, ?, 1)""",
                arrayOf(itemId, expiryDay, receivedAt)
            )
            val batchId = sql.query(
                "SELECT batchId FROM batches WHERE itemId = ? AND receivedAt = ?",
                arrayOf(itemId.toString(), receivedAt.toString())
            ).use { cursor ->
                check(cursor.moveToFirst())
                cursor.getLong(0)
            }
            sql.execSQL(
                """INSERT INTO stock_movements (
                    movementDate, type, batchId, itemId, qtyDelta, costDelta, invoiceRef,
                    saleId, allocId, reversesMovementId, reason, note, customerReturnId,
                    purchaseCorrectionLineId
                ) VALUES (?, 'OPENING', ?, ?, 1, 100, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)""",
                arrayOf(receivedAt, batchId, itemId)
            )
            batchId
        }

        val draftService = SaleDraftServiceV9(database, clock)
        assertEquals(
            SaleDraftResultV9.InsufficientStock(itemId, 3L, 2L),
            draftService.createPendingSale(
                "11111111-1111-4111-8111-111111111111",
                null,
                listOf(SaleLineDraftV9(itemId, 3L, 1_000L))
            )
        )

        val created = draftService.createPendingSale(
            "22222222-2222-4222-8222-222222222222",
            null,
            listOf(SaleLineDraftV9(itemId, 2L, 1_000L))
        )
        assertTrue(created is SaleDraftResultV9.Created)
        val saleId = (created as SaleDraftResultV9.Created).saleId
        assertTrue(SaleServiceV9(database, clock).confirmPendingSale(saleId)
            is SaleConfirmationResultV9.Confirmed)

        sql.query(
            """SELECT b.expiryDate, a.basicPurchasePriceFrozen FROM sale_allocations a
               INNER JOIN batches b ON b.batchId = a.batchId
               INNER JOIN sales_lines l ON l.lineId = a.lineId
               WHERE l.saleId = ? ORDER BY b.expiryDate ASC""",
            arrayOf(saleId.toString())
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(today + 5L, cursor.getLong(0))
            assertTrue(cursor.isNull(1))
            assertTrue(cursor.moveToNext())
            assertEquals(today + 20L, cursor.getLong(0))
            assertTrue(cursor.isNull(1))
            assertTrue(!cursor.moveToNext())
        }

        assertBatchBalance(database, batchIds[0], expectedQty = 1L, expectedCost = 100L)
        assertBatchBalance(database, batchIds[1], expectedQty = 0L, expectedCost = 0L)
        assertBatchBalance(database, batchIds[2], expectedQty = 0L, expectedCost = 0L)

        val expiredStockOut = StockOutServiceV9(database, clock)
            .record(batchIds[0], 1L, StockOutReasonV9.EXPIRED)
        assertTrue(expiredStockOut is StockOutResultV9.Recorded)
        assertBatchBalance(database, batchIds[0], expectedQty = 0L, expectedCost = 0L)
        assertTrue(DatabaseVerifierV9.verify(sql).errors.joinToString(), DatabaseVerifierV9.verify(sql).isValid)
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
