package com.example.myapplication.data.v9.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SalesDaoV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database: PharmacyDatabaseV9? = null

    @After
    fun tearDown() {
        database?.close()
        database = null
    }

    @Test
    fun confirmedAtRangeIncludesCancelledConfirmedInvoicesAndUsesExclusiveEnd() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build().also { database = it }
        val dao = db.salesDao()

        dao.insertInvoice(invoice("INV-BEFORE", "cart-before", SaleStatus.CONFIRMED, 999L))
        val startBoundaryId = dao.insertInvoice(
            invoice("INV-START", "cart-start", SaleStatus.CONFIRMED, 1_000L)
        )
        val regularId = dao.insertInvoice(
            invoice("INV-IN-RANGE", "cart-in-range", SaleStatus.CONFIRMED, 1_500L)
        )
        val cancelledId = dao.insertInvoice(
            invoice(
                "INV-CANCELLED",
                "cart-cancelled",
                SaleStatus.CANCELLED,
                1_800L,
                cancelledAt = 1_900L
            )
        )
        dao.insertInvoice(invoice("INV-END", "cart-end", SaleStatus.CONFIRMED, 2_000L))
        dao.insertInvoice(invoice("INV-PENDING", "cart-pending", SaleStatus.PENDING, null))

        val result = dao.observeInvoicesForConfirmedAtRange(1_000L, 2_000L).first()

        assertEquals(listOf(cancelledId, regularId, startBoundaryId), result.map { it.saleId })
    }

    private fun invoice(
        displayNo: String,
        cartUuid: String,
        status: SaleStatus,
        confirmedAt: Long?,
        cancelledAt: Long? = null
    ) = SalesInvoiceEntity(
        displayNo = displayNo,
        status = status,
        confirmedAt = confirmedAt,
        cancelledAt = cancelledAt,
        grossTotal = 100L,
        netTotal = 100L,
        cartUuid = cartUuid
    )
}
