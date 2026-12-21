package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.UnitType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class V9PageServicesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "v9_page_services_test.db"
    private val now = 1_800_000_000_000L
    private var db: PharmacyDatabaseV9? = null

    @After
    fun tearDown() {
        db?.close()
        db = null
        context.deleteDatabase(dbName)
    }

    @Test
    fun saleDraftCreation_isIdempotentAndDoesNotPostStock() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Sale draft item", boxSalePrice = 100_000L, createdAt = now)
        )
        val opening = OpeningStockServiceV9(
            database,
            FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        ).addOpeningStock(itemId, qtyBoxes = 2L, remainingCost = 2_000L)
        assertTrue(opening is OpeningStockResultV9.Added)

        val cartUuid = UUID.randomUUID().toString()
        val service = SaleDraftServiceV9(
            database,
            FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        )
        val line = SaleLineDraftV9(itemId = itemId, qty = 2L, unitPrice = 100_000L)

        val first = service.createPendingSale(cartUuid, null, listOf(line))
        assertTrue(first is SaleDraftResultV9.Created)
        val created = first as SaleDraftResultV9.Created

        val invoice = database.salesDao().getInvoice(created.saleId)
        requireNotNull(invoice)
        assertEquals(SaleStatus.PENDING, invoice.status)
        assertEquals(200_000L, invoice.grossTotal)
        assertEquals(200_000L, invoice.netTotal)
        assertTrue(created.displayNo.matches(Regex("INV-[0-9]{6}-000001-[A-F0-9]{4}")))

        val storedLine = database.salesDao().linesFor(created.saleId).single()
        assertEquals(UnitType.BOX, storedLine.unitType)
        assertEquals(2L, storedLine.qty)
        assertEquals(1, storedLine.stripsPerBoxFrozen)
        assertEquals(2L, storedLine.baseQty)

        val retry = service.createPendingSale(cartUuid, null, listOf(line))
        assertEquals(SaleDraftResultV9.AlreadyCreated(created.saleId, created.displayNo), retry)
        assertEquals(
            SaleDraftResultV9.RequestKeyConflict,
            service.createPendingSale(cartUuid, null, listOf(line.copy(qty = 1L)))
        )
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM sales_invoices"))
        assertEquals(1L, scalar(database, "SELECT lastNumber FROM invoice_counters"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM stock_movements WHERE type = 'OPENING'"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM stock_movements WHERE type = 'SALE'"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM sale_allocations"))
        assertEquals(2L, scalar(database, "SELECT qtyRemaining FROM batches"))
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun openingStockAndStockOut_keepBatchAndMovementLedgerBalanced() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Opening stock item", createdAt = now)
        )
        val clock = FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        val opening = OpeningStockServiceV9(database, clock).addOpeningStock(
            itemId = itemId,
            qtyBoxes = 3L,
            remainingCost = 1_001L
        )
        assertTrue(opening is OpeningStockResultV9.Added)
        val batchId = (opening as OpeningStockResultV9.Added).batchId

        val stockOut = StockOutServiceV9(database, clock)
        val firstOut = stockOut.record(batchId, 1L, StockOutReasonV9.DAMAGED)
        assertTrue(firstOut is StockOutResultV9.Recorded)
        assertEquals(333L, (firstOut as StockOutResultV9.Recorded).costOut)
        assertBatch(database, batchId, 2L, 668L)

        val finalOut = stockOut.record(batchId, 2L, StockOutReasonV9.DAMAGED)
        assertTrue(finalOut is StockOutResultV9.Recorded)
        assertEquals(668L, (finalOut as StockOutResultV9.Recorded).costOut)
        assertBatch(database, batchId, 0L, 0L)

        val sql = database.openHelper.writableDatabase
        assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM stock_movements WHERE type = 'STOCK_OUT'"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM stock_movements WHERE type = 'OPENING'"))
        assertTrue(DatabaseVerifierV9.verify(sql).errors.joinToString(), DatabaseVerifierV9.verify(sql).isValid)
    }

    @Test
    fun expensesSettingsAndReportQueriesUseV9Data() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(ItemEntity(tradeName = "Low stock item", createdAt = now))
        assertTrue(itemId > 0L)

        SettingsServiceV9(database).saveAll(
            mapOf("low_stock_threshold" to "4", "expiry_alert_days" to "60", "currency_symbol" to "ل.س")
        )
        assertEquals("4", database.settingDao().getValue("low_stock_threshold"))

        val expenseResult = ExpenseServiceV9(
            database, FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        ).add(amount = 12_500L, category = "Utilities", description = "Electricity")
        assertTrue(expenseResult is ExpenseResultV9.Saved)

        val day = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of("UTC")).toLocalDate()
        val from = day.atStartOfDay(java.time.ZoneId.of("UTC")).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(java.time.ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(12_500L, database.reportDao().expenseTotal(from, to))
        assertEquals(1, database.reportDao().lowStockCount(4L))
        assertEquals(0L, database.reportDao().salesTotal(from, to))
        assertEquals(0L, database.reportDao().purchaseTotal(from, to))
        assertEquals(0L, database.reportDao().inventoryCostValue())

        val expenseId = (expenseResult as ExpenseResultV9.Saved).expenseId
        assertEquals(ExpenseResultV9.Cancelled, ExpenseServiceV9(database).cancel(expenseId))
        assertEquals(0L, database.reportDao().expenseTotal(from, to))
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    private fun newDatabase(): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        return Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also {
                db = it
                DatabaseTriggersV9.ensureTriggers(it.openHelper.writableDatabase)
            }
    }

    private fun scalar(database: PharmacyDatabaseV9, query: String): Long =
        database.openHelper.writableDatabase.query(query).use {
            check(it.moveToFirst())
            it.getLong(0)
        }

    private fun assertBatch(database: PharmacyDatabaseV9, batchId: Long, qty: Long, cost: Long) {
        database.openHelper.writableDatabase.query(
            "SELECT qtyRemaining, costRemaining FROM batches WHERE batchId = ?",
            arrayOf(batchId.toString())
        ).use {
            assertTrue(it.moveToFirst())
            assertEquals(qty, it.getLong(0))
            assertEquals(cost, it.getLong(1))
        }
    }
}
