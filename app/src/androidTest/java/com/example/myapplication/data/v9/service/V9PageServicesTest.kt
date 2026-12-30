package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.ExpenseEntity
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.UnitType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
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
    fun saleDraftCreation_isIdempotentAndDoesNotPostStock() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Sale draft item", boxSalePrice = 100_123L, createdAt = now)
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
        val line = SaleLineDraftV9(itemId = itemId, qty = 2L, unitPrice = 100_123L)

        val first = service.createPendingSale(cartUuid, null, listOf(line))
        assertTrue(first is SaleDraftResultV9.Created)
        val created = first as SaleDraftResultV9.Created

        val invoice = database.salesDao().getInvoice(created.saleId)
        requireNotNull(invoice)
        assertEquals(SaleStatus.PENDING, invoice.status)
        assertEquals(200_246L, invoice.grossTotal)
        assertEquals(200_246L, invoice.netTotal)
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

        val day = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of("UTC")).toLocalDate()
        val from = day.atStartOfDay(java.time.ZoneId.of("UTC")).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(java.time.ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertTrue(database.reportDao().todaySalesRows(from, to).isEmpty())
        val confirmation = SaleServiceV9(database, FixedAppClock(now, TimeZone.getTimeZone("UTC")))
            .confirmPendingSale(created.saleId)
        assertTrue(confirmation is SaleConfirmationResultV9.Confirmed)
        val todaySales = database.reportDao().todaySalesRows(from, to)
        assertEquals(1, todaySales.size)
        assertEquals(200_246L, todaySales.single().netTotal)
        assertEquals(created.displayNo, todaySales.single().displayNo)
    }



    @Test
    fun cancellingHistoricalExpenseDoesNotChangeUnlinkedCashEntries() = runBlocking {
        val database = newDatabase()
        val oldExpenseId = database.expenseDao().insert(
            ExpenseEntity(
                expenseDate = now,
                category = "Rent",
                description = "Historical",
                amount = 8_000L,
                status = RecordStatus.ACTIVE
            )
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO cash_entries(entryDate,type,amount,note,status) VALUES($now,'CASH_OUT',8000,'Historical cash out','ACTIVE')"
        )

        assertEquals(ExpenseResultV9.Cancelled, ExpenseServiceV9(database).cancel(oldExpenseId))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM expenses WHERE expenseId = $oldExpenseId AND status = 'CANCELLED'"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM cash_entries WHERE expenseId IS NULL AND status = 'ACTIVE'"))
    }

    @Test
    fun expenseAndCashOutflowRollbackTogetherWhenCashInsertFails() = runBlocking {
        val database = newDatabase()
        database.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER test_fail_cash_insert BEFORE INSERT ON cash_entries
               BEGIN SELECT RAISE(ABORT, 'forced cash insert failure'); END"""
        )
        var failed = false
        try {
            ExpenseServiceV9(database, FixedAppClock(now, TimeZone.getTimeZone("UTC")))
                .add(amount = 3_000L, category = "Utilities")
        } catch (_: Exception) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM expenses"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM cash_entries"))
    }

    @Test
    fun openingStockAndStockOut_keepBatchAndMovementLedgerBalanced() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Opening stock item", requiresExpiry = true, createdAt = now)
        )
        val clock = FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        val today = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of("UTC")).toLocalDate().toEpochDay()
        val expiry = today + 20L
        val opening = OpeningStockServiceV9(database, clock).addOpeningStock(
            itemId = itemId,
            qtyBoxes = 3L,
            remainingCost = 1_001L,
            expiryDate = expiry
        )
        assertTrue(opening is OpeningStockResultV9.Added)
        val batchId = (opening as OpeningStockResultV9.Added).batchId
        val inventoryReport = database.reportDao().currentInventoryRows().single()
        assertEquals(3L, inventoryReport.qtyRemaining)
        val expiryReport = database.reportDao().expiringBatchRows(today, today + 30L).single()
        assertEquals(batchId, expiryReport.batchId)
        assertEquals(3L, expiryReport.qtyRemaining)

        val stockOut = StockOutServiceV9(database, clock)
        assertEquals(
            StockOutResultV9.ExpiryNotConfirmed,
            stockOut.record(batchId, 1L, StockOutReasonV9.EXPIRED)
        )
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
        assertEquals(12_500L, scalar(database, "SELECT SUM(amount) FROM expenses WHERE status = 'ACTIVE'"))
        assertEquals(1, database.reportDao().lowStockCount(4L))
        assertEquals(0, database.reportDao().expiringBatchCount(day.toEpochDay(), day.plusDays(60).toEpochDay()))

        val expenseId = (expenseResult as ExpenseResultV9.Saved).expenseId
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM cash_entries WHERE expenseId = $expenseId AND type = 'CASH_OUT' AND amount = 12500 AND status = 'ACTIVE'"))
        assertEquals(ExpenseResultV9.Cancelled, ExpenseServiceV9(database).cancel(expenseId))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM expenses WHERE status = 'ACTIVE'"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM cash_entries WHERE expenseId = $expenseId AND status = 'ACTIVE'"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM cash_entries WHERE expenseId = $expenseId AND status = 'CANCELLED'"))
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
