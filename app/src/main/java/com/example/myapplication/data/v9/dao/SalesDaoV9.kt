package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import com.example.myapplication.data.v9.entity.InvoiceCounterEntity
import androidx.room.Query
import com.example.myapplication.data.v9.entity.SaleAllocationEntity
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import com.example.myapplication.data.v9.entity.SalesLineEntity

@Dao
interface SalesDaoV9 {
    @Query("SELECT * FROM sales_invoices WHERE cartUuid = :cartUuid LIMIT 1")
    suspend fun getInvoiceByCartUuid(cartUuid: String): SalesInvoiceEntity?

    @Insert
    suspend fun insertInvoice(invoice: SalesInvoiceEntity): Long

    @Insert
    suspend fun insertLine(line: SalesLineEntity): Long

    @Query("SELECT * FROM invoice_counters WHERE yearMonth = :yearMonth LIMIT 1")
    suspend fun getInvoiceCounter(yearMonth: Int): InvoiceCounterEntity?

    @Insert
    suspend fun insertInvoiceCounter(counter: InvoiceCounterEntity): Long

    @Query("UPDATE invoice_counters SET lastNumber = :nextNumber WHERE yearMonth = :yearMonth AND lastNumber = :expectedNumber")
    suspend fun advanceInvoiceCounter(yearMonth: Int, expectedNumber: Long, nextNumber: Long): Int

    @Query("SELECT * FROM sales_invoices ORDER BY COALESCE(confirmedAt, saleId) DESC, saleId DESC")
    fun observeInvoices(): kotlinx.coroutines.flow.Flow<List<SalesInvoiceEntity>>

    @Query("""
        SELECT * FROM sales_invoices
        WHERE confirmedAt IS NOT NULL
          AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
        ORDER BY confirmedAt DESC, saleId DESC
    """)
    fun observeInvoicesForConfirmedAtRange(
        fromMillis: Long,
        toMillis: Long
    ): kotlinx.coroutines.flow.Flow<List<SalesInvoiceEntity>>

    @Query("SELECT * FROM sales_invoices WHERE saleId = :saleId LIMIT 1")
    suspend fun getInvoice(saleId: Long): SalesInvoiceEntity?

    @Query("SELECT * FROM sales_lines WHERE saleId = :saleId ORDER BY lineId")
    suspend fun linesFor(saleId: Long): List<SalesLineEntity>

    @Query("""SELECT l.lineId, l.itemId, i.tradeName AS itemName, l.qty, l.unitPrice, l.lineTotal
        FROM sales_lines l INNER JOIN items i ON i.itemId = l.itemId
        WHERE l.saleId = :saleId ORDER BY l.lineId""")
    suspend fun lineDetailsFor(saleId: Long): List<SaleLineDetailV9>

    @Query("""SELECT a.* FROM sale_allocations a
        INNER JOIN sales_lines l ON l.lineId = a.lineId
        WHERE l.saleId = :saleId ORDER BY a.allocId""")
    suspend fun allocationsFor(saleId: Long): List<SaleAllocationEntity>

    @Query("""SELECT EXISTS(
        SELECT 1 FROM customer_returns r
        INNER JOIN sale_allocations a ON a.allocId = r.allocId
        INNER JOIN sales_lines l ON l.lineId = a.lineId
        WHERE l.saleId = :saleId
    )""")
    suspend fun hasCustomerReturn(saleId: Long): Boolean

    @Insert
    suspend fun insertAllocation(allocation: SaleAllocationEntity): Long


    /** Must be the final state transition in the sale-confirmation transaction. */
    @Query("""UPDATE sales_invoices SET status = 'CONFIRMED', confirmedAt = :confirmedAt
        WHERE saleId = :saleId AND status = 'PENDING'
        AND confirmedAt IS NULL AND cancelledAt IS NULL AND cancelReason IS NULL""")
    suspend fun confirmPending(saleId: Long, confirmedAt: Long): Int

    /** Call only after all reversal movements have been inserted in the same transaction. */
    @Query("""UPDATE sales_invoices SET status = 'CANCELLED', cancelledAt = :cancelledAt,
        cancelReason = :cancelReason
        WHERE saleId = :saleId AND status = 'CONFIRMED' AND confirmedAt IS NOT NULL
        AND cancelledAt IS NULL AND cancelReason IS NULL""")
    suspend fun markCancelled(saleId: Long, cancelledAt: Long, cancelReason: String?): Int
}


data class SaleLineDetailV9(
    val lineId: Long,
    val itemId: Long,
    val itemName: String,
    val qty: Long,
    val unitPrice: Long,
    val lineTotal: Long
)
