package com.example.myapplication.data.v9.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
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

    private fun invoice(
        displayNo: String,
        status: SaleStatus,
        confirmedAt: Long?,
        netTotal: Long
    ) = SalesInvoiceEntity(
        displayNo = displayNo,
        status = status,
        confirmedAt = confirmedAt,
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
