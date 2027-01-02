package com.example.myapplication.data.v9.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.PurchaseInvoiceEntity
import com.example.myapplication.data.v9.entity.PurchaseStatus
import com.example.myapplication.data.v9.entity.PurchaseCorrectionEntity
import com.example.myapplication.data.v9.entity.ExpenseEntity
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.SupplierEntity
import com.example.myapplication.data.v9.entity.SaleAllocationEntity
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import com.example.myapplication.data.v9.entity.SalesLineEntity
import com.example.myapplication.data.v9.entity.UnitType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class ReportDaoV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database: PharmacyDatabaseV9? = null

    @After
    fun tearDown() {
        database?.close()
        database = null
    }

    @Test
    fun expiredBatchRowsOnlyReturnsExpiredBatchesWithRemainingQuantity() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val batchDao = db.batchDao()
        val itemId = db.itemDao().insert(
            ItemEntity(tradeName = "دواء اختبار", strength = "500 mg", createdAt = 1L)
        )
        val today = LocalDate.of(2026, 12, 23).toEpochDay()

        val olderExpiredId = batchDao.insert(batch(itemId, today - 10L, 4L))
        batchDao.insert(batch(itemId, today - 2L, 0L))
        batchDao.insert(batch(itemId, today, 5L))
        batchDao.insert(batch(itemId, today + 1L, 6L))
        batchDao.insert(batch(itemId, null, 7L))
        val recentlyExpiredId = batchDao.insert(batch(itemId, today - 1L, 2L))

        val result = db.reportDao().expiredBatchRows(today)

        assertEquals(listOf(olderExpiredId, recentlyExpiredId), result.map { it.batchId })
        assertEquals(listOf(4L, 2L), result.map { it.qtyRemaining })
        assertEquals(listOf(today - 10L, today - 1L), result.map { it.expiryDate })
    }

    @Test
    fun lowStockCountUsesOnlyActiveItemsWithConfiguredPositiveThreshold() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val itemDao = db.itemDao()
        val batchDao = db.batchDao()

        val lowItemId = itemDao.insert(
            ItemEntity(tradeName = "صنف منخفض", reorderLevel = 5L, createdAt = 1L)
        )
        val adequateItemId = itemDao.insert(
            ItemEntity(tradeName = "صنف كاف", reorderLevel = 5L, createdAt = 1L)
        )
        itemDao.insert(
            ItemEntity(tradeName = "بلا حد إعادة طلب", reorderLevel = 0L, createdAt = 1L)
        )
        itemDao.insert(
            ItemEntity(tradeName = "صنف غير نشط", reorderLevel = 5L, isActive = false, createdAt = 1L)
        )
        batchDao.insert(batch(lowItemId, null, 3L))
        batchDao.insert(batch(adequateItemId, null, 6L))

        assertEquals(1, db.reportDao().lowStockCount(defaultThreshold = 0L))
    }

    @Test
    fun todaySalesRowsIncludesOnlyConfirmedInvoicesInsideLocalDayRange() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val dao = db.salesDao()

        dao.insertInvoice(invoice("confirmed-today", SaleStatus.CONFIRMED, 1_500L, 900L))
        dao.insertInvoice(invoice("cancelled-today", SaleStatus.CANCELLED, 1_700L, 800L))
        dao.insertInvoice(invoice("pending-today", SaleStatus.PENDING, null, 700L))
        dao.insertInvoice(invoice("confirmed-outside", SaleStatus.CONFIRMED, 2_500L, 600L))

        val result = db.reportDao().todaySalesRows(fromMillis = 1_000L, toMillis = 2_000L)

        assertEquals(listOf("confirmed-today"), result.map { it.displayNo })
        assertEquals(listOf(900L), result.map { it.netTotal })
    }

    @Test
    fun salesRowsByConfirmationDateIncludesLaterCancelledInvoicesAndExcludesPending() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val dao = db.salesDao()

        dao.insertInvoice(invoice("confirmed-in-range", SaleStatus.CONFIRMED, 1_500L, 900L))
        dao.insertInvoice(
            invoice(
                "cancelled-after-range",
                SaleStatus.CANCELLED,
                1_700L,
                800L,
                cancelledAt = 2_500L
            )
        )
        dao.insertInvoice(invoice("pending-in-range", SaleStatus.PENDING, null, 700L))
        dao.insertInvoice(invoice("confirmed-outside", SaleStatus.CONFIRMED, 2_500L, 600L))

        val result = db.reportDao().salesRowsByConfirmationDate(
            fromMillis = 1_000L,
            toMillis = 2_000L
        )

        assertEquals(
            listOf("cancelled-after-range", "confirmed-in-range"),
            result.map { it.displayNo }
        )
        assertEquals(listOf(800L, 900L), result.map { it.netTotal })
    }

    @Test
    fun confirmedSalesRowsByConfirmationDateExcludesCancelledAndPendingInvoices() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }

        db.salesDao().insertInvoice(invoice("confirmed", SaleStatus.CONFIRMED, 1_500L, 900L))
        db.salesDao().insertInvoice(
            invoice(
                "cancelled",
                SaleStatus.CANCELLED,
                1_700L,
                800L,
                cancelledAt = 2_500L
            )
        )
        db.salesDao().insertInvoice(invoice("pending", SaleStatus.PENDING, null, 700L))
        db.salesDao().insertInvoice(invoice("outside-range", SaleStatus.CONFIRMED, 2_500L, 600L))

        val result = db.reportDao().confirmedSalesRowsByConfirmationDate(
            fromMillis = 1_000L,
            toMillis = 2_000L
        )

        assertEquals(listOf("confirmed"), result.map { it.displayNo })
        assertEquals(listOf(900L), result.map { it.netTotal })
    }

    @Test
    fun cancelledSaleRemainsInConfirmationMonthAndCancellationIsReportedInCancellationMonth() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }

        db.salesDao().insertInvoice(
            invoice(
                "sale-cancelled-later",
                SaleStatus.CANCELLED,
                1_500L,
                900L,
                cancelledAt = 2_500L
            )
        )

        val confirmationMonth = db.reportDao().monthlyProfitSummary(
            fromMillis = 1_000L,
            toMillis = 2_000L
        )
        val cancellationMonth = db.reportDao().monthlyProfitSummary(
            fromMillis = 2_000L,
            toMillis = 3_000L
        )
        val operationalConfirmationMonth = db.reportDao().monthlySummary(
            fromMillis = 1_000L,
            toMillis = 2_000L
        )

        assertEquals(900L, confirmationMonth.salesTotal)
        assertEquals(1, confirmationMonth.salesCount)
        assertEquals(0L, confirmationMonth.cancellationsTotal)
        assertEquals(0L, cancellationMonth.salesTotal)
        assertEquals(0, cancellationMonth.salesCount)
        assertEquals(900L, cancellationMonth.cancellationsTotal)
        assertEquals(1, cancellationMonth.cancellationCount)
        assertEquals(900L, operationalConfirmationMonth.salesTotal)
        assertEquals(1, operationalConfirmationMonth.salesCount)
    }

    @Test
    fun itemMovementRowsAggregateConfirmedSalesWithoutAllocationMultiplication() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val itemDao = db.itemDao()
        val batchDao = db.batchDao()
        val salesDao = db.salesDao()

        val itemA = itemDao.insert(ItemEntity(tradeName = "دواء ألف", createdAt = 1L))
        val itemB = itemDao.insert(ItemEntity(tradeName = "دواء باء", createdAt = 1L))
        val batchA1 = batchDao.insert(BatchEntity(
            itemId = itemA, source = BatchSource.OPENING, qtyReceived = 100L,
            qtyRemaining = 100L, costRemaining = 0L, receivedAt = 1L
        ))
        val batchA2 = batchDao.insert(BatchEntity(
            itemId = itemA, source = BatchSource.OPENING, qtyReceived = 100L,
            qtyRemaining = 100L, costRemaining = 0L, receivedAt = 2L
        ))
        val batchB1 = batchDao.insert(BatchEntity(
            itemId = itemB, source = BatchSource.OPENING, qtyReceived = 100L,
            qtyRemaining = 100L, costRemaining = 0L, receivedAt = 3L
        ))

        insertMovementSale(db, "at-start", itemA, SaleStatus.CONFIRMED, 1_000L, 5L, 100L,
            listOf(batchA1 to 3L, batchA2 to 2L))
        insertMovementSale(db, "at-end-minus-one", itemA, SaleStatus.CONFIRMED, 1_999L, 2L, 40L,
            listOf(batchA2 to 2L))
        insertMovementSale(db, "cancelled", itemA, SaleStatus.CANCELLED, 1_500L, 9L, 900L,
            listOf(batchA1 to 9L))
        insertMovementSale(db, "pending", itemA, SaleStatus.PENDING, null, 7L, 700L, emptyList())
        insertMovementSale(db, "before-range", itemA, SaleStatus.CONFIRMED, 999L, 11L, 1_100L,
            listOf(batchA1 to 11L))
        insertMovementSale(db, "at-end", itemA, SaleStatus.CONFIRMED, 2_000L, 13L, 1_300L,
            listOf(batchA1 to 13L))
        insertMovementSale(db, "other-item", itemB, SaleStatus.CONFIRMED, 1_200L, 1L, 20L,
            listOf(batchB1 to 1L))

        val rows = db.reportDao().itemMovementRows(fromMillis = 1_000L, toMillis = 2_000L)

        assertEquals(listOf(itemA, itemB), rows.map { it.itemId })
        assertEquals(7L, rows[0].quantity)
        assertEquals(140L, rows[0].sales)
        assertEquals(2, rows[0].batchCount)
        assertEquals(1L, rows[1].quantity)
        assertEquals(20L, rows[1].sales)
        assertEquals(1, rows[1].batchCount)
    }

    @Test
    fun monthlySummaryUsesConfirmationDatesSignedCorrectionsAndActiveExpensesOnly() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, PharmacyDatabaseV9::class.java)
            .allowMainThreadQueries().build().also { database = it }
        val supplierId = db.supplierDao().insertSupplier(SupplierEntity(name = "مورد اختبار", createdAt = 1L))
        db.salesDao().insertInvoice(invoice("sale-in-range", SaleStatus.CONFIRMED, 1_000L, 500L))
        db.salesDao().insertInvoice(
            invoice(
                "sale-cancelled",
                SaleStatus.CANCELLED,
                1_500L,
                900L,
                cancelledAt = 2_500L
            )
        )
        db.salesDao().insertInvoice(invoice("sale-at-end", SaleStatus.CONFIRMED, 2_000L, 700L))
        db.purchaseDao().insertInvoice(PurchaseInvoiceEntity(
            supplierId = supplierId, status = PurchaseStatus.CONFIRMED, invoiceDate = 500L,
            netTotal = 300L, requestUuid = "purchase-in", createdAt = 1L, confirmedAt = 1_999L
        ))
        db.purchaseDao().insertInvoice(PurchaseInvoiceEntity(
            supplierId = supplierId, status = PurchaseStatus.CONFIRMED, invoiceDate = 1_200L,
            netTotal = 800L, requestUuid = "purchase-out", createdAt = 1L, confirmedAt = 2_000L
        ))
        db.purchaseDao().insertInvoice(PurchaseInvoiceEntity(
            supplierId = supplierId, status = PurchaseStatus.DRAFT, invoiceDate = 1_200L,
            netTotal = 700L, requestUuid = "purchase-draft", createdAt = 1L, confirmedAt = null
        ))
        val correctionDao = db.purchaseCorrectionDao()
        correctionDao.insertCorrection(PurchaseCorrectionEntity(
            purchaseId = 1L, requestUuid = "corr-plus", correctionDate = 400L, reason = "test",
            status = "CONFIRMED", supplierAmountDelta = 50L, createdAt = 1L, confirmedAt = 1_000L
        ))
        correctionDao.insertCorrection(PurchaseCorrectionEntity(
            purchaseId = 1L, requestUuid = "corr-minus", correctionDate = 2_500L, reason = "test",
            status = "CONFIRMED", supplierAmountDelta = -10L, createdAt = 1L, confirmedAt = 1_999L
        ))
        correctionDao.insertCorrection(PurchaseCorrectionEntity(
            purchaseId = 1L, requestUuid = "corr-cancelled", correctionDate = 1_200L, reason = "test",
            status = "CANCELLED", supplierAmountDelta = 900L, createdAt = 1L, confirmedAt = 1_500L
        ))
        correctionDao.insertCorrection(PurchaseCorrectionEntity(
            purchaseId = 1L, requestUuid = "corr-at-end", correctionDate = 1_200L, reason = "test",
            status = "CONFIRMED", supplierAmountDelta = 1_000L, createdAt = 1L, confirmedAt = 2_000L
        ))
        db.expenseDao().insert(ExpenseEntity(expenseDate = 1_000L, category = "نقل", amount = 40L))
        db.expenseDao().insert(ExpenseEntity(expenseDate = 1_500L, category = "كهرباء", amount = 60L))
        db.expenseDao().insert(ExpenseEntity(expenseDate = 1_600L, category = "ملغى", amount = 700L, status = RecordStatus.CANCELLED))
        db.expenseDao().insert(ExpenseEntity(expenseDate = 2_000L, category = "خارج الفترة", amount = 800L))

        val result = db.reportDao().monthlySummary(fromMillis = 1_000L, toMillis = 2_000L)

        assertEquals(1_400L, result.salesTotal)
        assertEquals(2, result.salesCount)
        assertEquals(300L, result.purchasesTotal)
        assertEquals(1, result.purchasesCount)
        assertEquals(40L, result.correctionDelta)
        assertEquals(2, result.correctionCount)
        assertEquals(100L, result.expensesTotal)
        assertEquals(2, result.expensesCount)
    }
    @Test
    fun unknownBasicPriceAllocationIsCountedOnceAcrossSaleAndCancellationMovements() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val itemId = db.itemDao().insert(ItemEntity(tradeName = "صنف بلا سعر أساسي", createdAt = 1L))
        val batchId = db.batchDao().insert(
            BatchEntity(
                itemId = itemId,
                source = BatchSource.OPENING,
                qtyReceived = 1L,
                qtyRemaining = 0L,
                costRemaining = 0L,
                receivedAt = 1L
            )
        )
        val saleId = db.salesDao().insertInvoice(
            SalesInvoiceEntity(
                displayNo = "INV-UNKNOWN",
                status = SaleStatus.CANCELLED,
                confirmedAt = 1_500L,
                cancelledAt = 2_500L,
                grossTotal = 100L,
                netTotal = 100L,
                cartUuid = "unknown-basic-price"
            )
        )
        val lineId = db.salesDao().insertLine(
            SalesLineEntity(
                saleId = saleId,
                itemId = itemId,
                unitType = UnitType.BOX,
                qty = 1L,
                stripsPerBoxFrozen = 1,
                baseQty = 1L,
                unitPrice = 100L,
                lineTotal = 100L
            )
        )
        val allocationId = db.salesDao().insertAllocation(
            SaleAllocationEntity(
                lineId = lineId,
                batchId = batchId,
                qtyBase = 1L,
                revenueFrozen = 100L,
                costFrozen = 50L,
                basicPurchasePriceFrozen = null
            )
        )
        db.openHelper.writableDatabase.execSQL(
            """INSERT INTO stock_movements(
                movementId,movementDate,type,batchId,itemId,qtyDelta,costDelta,
                invoiceRef,saleId,allocId,reversesMovementId,reason
            ) VALUES
                (1,1500,'SALE',?,?,-1,-50,'INV-UNKNOWN',?,?,NULL,NULL),
                (2,2000,'SALE_CANCEL',?,?,1,50,'INV-UNKNOWN',?,NULL,1,NULL)""",
            arrayOf(batchId,itemId,saleId,allocationId,batchId,itemId,saleId)
        )

        val result = db.reportDao().monthlyProfitSummary(1_000L, 3_000L)

        assertEquals(100L, result.salesTotal)
        assertEquals(100L, result.cancellationsTotal)
        assertEquals(0L, result.basicPurchasePriceOfSales)
        assertEquals(1, result.basicPurchasePriceMissingAllocationCount)
        assertEquals(0L, result.actualCostOfSales)
    }

    private suspend fun insertMovementSale(
        db: PharmacyDatabaseV9,
        displayNo: String,
        itemId: Long,
        status: SaleStatus,
        confirmedAt: Long?,
        quantity: Long,
        lineTotal: Long,
        allocations: List<Pair<Long, Long>>
    ) {
        val saleId = db.salesDao().insertInvoice(
            SalesInvoiceEntity(
                displayNo = displayNo,
                status = status,
                confirmedAt = confirmedAt,
                cancelledAt = if (status == SaleStatus.CANCELLED) 3_000L else null,
                grossTotal = lineTotal,
                netTotal = lineTotal,
                cartUuid = displayNo
            )
        )
        val lineId = db.salesDao().insertLine(
            SalesLineEntity(
                saleId = saleId,
                itemId = itemId,
                unitType = UnitType.BOX,
                qty = quantity,
                stripsPerBoxFrozen = 1,
                baseQty = quantity,
                unitPrice = lineTotal / quantity,
                lineTotal = lineTotal
            )
        )
        allocations.forEach { (batchId, allocatedQty) ->
            db.salesDao().insertAllocation(
                SaleAllocationEntity(
                    lineId = lineId,
                    batchId = batchId,
                    qtyBase = allocatedQty,
                    revenueFrozen = 0L,
                    costFrozen = 0L
                )
            )
        }
    }

    private fun invoice(
        displayNo: String,
        status: SaleStatus,
        confirmedAt: Long?,
        netTotal: Long,
        cancelledAt: Long? = null
    ) = SalesInvoiceEntity(
        displayNo = displayNo,
        status = status,
        confirmedAt = confirmedAt,
        cancelledAt = cancelledAt,
        grossTotal = netTotal,
        netTotal = netTotal,
        cartUuid = displayNo
    )

    private fun batch(itemId: Long, expiryDate: Long?, qtyRemaining: Long) = BatchEntity(
        itemId = itemId,
        source = BatchSource.OPENING,
        qtyReceived = qtyRemaining,
        qtyRemaining = qtyRemaining,
        costRemaining = 0L,
        expiryDate = expiryDate,
        receivedAt = 1L
    )
}
