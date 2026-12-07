package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.myapplication.data.v9.entity.SaleAllocationEntity
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import com.example.myapplication.data.v9.entity.SalesLineEntity

@Dao
interface SalesDaoV9 {
    @Query("SELECT * FROM sales_invoices WHERE saleId = :saleId LIMIT 1")
    suspend fun getInvoice(saleId: Long): SalesInvoiceEntity?

    @Query("SELECT * FROM sales_lines WHERE saleId = :saleId ORDER BY lineId")
    suspend fun linesFor(saleId: Long): List<SalesLineEntity>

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
