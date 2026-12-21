package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Query

@Dao
interface ReportDaoV9 {
    @Query("""
        SELECT COALESCE(SUM(netTotal), 0) FROM sales_invoices
        WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
    """)
    suspend fun salesTotal(fromMillis: Long, toMillis: Long): Long

    @Query("""
        SELECT COALESCE(SUM(a.revenueFrozen - a.costFrozen), 0)
        FROM sale_allocations a
        INNER JOIN sales_lines l ON l.lineId = a.lineId
        INNER JOIN sales_invoices i ON i.saleId = l.saleId
        WHERE i.status = 'CONFIRMED' AND i.confirmedAt >= :fromMillis AND i.confirmedAt < :toMillis
    """)
    suspend fun salesProfit(fromMillis: Long, toMillis: Long): Long

    @Query("""
        SELECT COALESCE(SUM(netTotal), 0) FROM purchase_invoices
        WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
    """)
    suspend fun purchaseTotal(fromMillis: Long, toMillis: Long): Long

    @Query("""
        SELECT COALESCE(SUM(amount), 0) FROM expenses
        WHERE status = 'ACTIVE' AND expenseDate >= :fromMillis AND expenseDate < :toMillis
    """)
    suspend fun expenseTotal(fromMillis: Long, toMillis: Long): Long

    @Query("SELECT COALESCE(SUM(costRemaining), 0) FROM batches WHERE qtyRemaining > 0")
    suspend fun inventoryCostValue(): Long

    @Query("""
        SELECT COUNT(*) FROM items i
        WHERE i.isActive = 1 AND COALESCE(NULLIF(i.reorderLevel, 0), :defaultThreshold) > 0
          AND COALESCE((SELECT SUM(b.qtyRemaining) FROM batches b WHERE b.itemId = i.itemId), 0) <= COALESCE(NULLIF(i.reorderLevel, 0), :defaultThreshold)
    """)
    suspend fun lowStockCount(defaultThreshold: Long): Int

    @Query("""
        SELECT COUNT(*) FROM batches
        WHERE qtyRemaining > 0 AND expiryDate IS NOT NULL
          AND expiryDate >= :todayEpochDay AND expiryDate <= :cutoffEpochDay
    """)
    suspend fun expiringBatchCount(todayEpochDay: Long, cutoffEpochDay: Long): Int

    @Query("""
        SELECT COUNT(*) FROM sales_invoices
        WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
    """)
    suspend fun confirmedSalesCount(fromMillis: Long, toMillis: Long): Int
}
