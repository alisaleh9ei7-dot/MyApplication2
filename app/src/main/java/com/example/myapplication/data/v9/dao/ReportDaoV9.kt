package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Query

data class CurrentInventoryReportRowV9(
    val itemId: Long,
    val tradeName: String,
    val strength: String,
    val company: String,
    val qtyRemaining: Long,
    val batchCount: Int
)

data class BatchExpiryReportRowV9(
    val batchId: Long,
    val itemId: Long,
    val tradeName: String,
    val strength: String,
    val expiryDate: Long,
    val qtyRemaining: Long
)

data class TodaySalesReportRowV9(
    val saleId: Long,
    val displayNo: String,
    val confirmedAt: Long,
    val customerName: String?,
    val netTotal: Long
)

data class ItemMovementReportRowV9(
    val itemId: Long,
    val tradeName: String,
    val strength: String,
    val company: String,
    val quantity: Long,
    val sales: Long,
    val batchCount: Int
)

data class MonthlySummaryReportV9(
    val salesTotal: Long,
    val salesCount: Int,
    val purchasesTotal: Long,
    val purchasesCount: Int,
    val correctionDelta: Long,
    val correctionCount: Int,
    val expensesTotal: Long,
    val expensesCount: Int
)

data class MonthlyProfitReportV9(
    val salesTotal: Long, val salesCount: Int,
    val cancellationsTotal: Long, val cancellationCount: Int,
    val referenceCostOfSales: Long,
    val basicPurchasePriceOfSales: Long,
    val basicPurchasePriceMissingAllocationCount: Int,
    val actualCostOfSales: Long,
    val writeOffLoss: Long, val expensesTotal: Long
)

@Dao
interface ReportDaoV9 {
    @Query("""
        SELECT i.itemId AS itemId, i.tradeName AS tradeName, i.strength AS strength,
            i.company AS company,
            COALESCE(SUM(CASE WHEN b.qtyRemaining > 0 THEN b.qtyRemaining ELSE 0 END), 0) AS qtyRemaining,
            COUNT(CASE WHEN b.qtyRemaining > 0 THEN 1 ELSE NULL END) AS batchCount
        FROM items i
        LEFT JOIN batches b ON b.itemId = i.itemId
        WHERE i.isActive = 1 OR EXISTS (
            SELECT 1 FROM batches bx WHERE bx.itemId = i.itemId AND bx.qtyRemaining > 0
        )
        GROUP BY i.itemId, i.tradeName, i.strength, i.company
        ORDER BY i.tradeName COLLATE NOCASE, i.itemId
    """)
    suspend fun currentInventoryRows(): List<CurrentInventoryReportRowV9>

    @Query("""
        SELECT b.batchId AS batchId, b.itemId AS itemId, i.tradeName AS tradeName,
            i.strength AS strength, b.expiryDate AS expiryDate, b.qtyRemaining AS qtyRemaining
        FROM batches b
        INNER JOIN items i ON i.itemId = b.itemId
        WHERE b.qtyRemaining > 0 AND b.expiryDate IS NOT NULL
            AND b.expiryDate >= :todayEpochDay AND b.expiryDate <= :cutoffEpochDay
        ORDER BY b.expiryDate ASC, i.tradeName COLLATE NOCASE, b.batchId
    """)
    suspend fun expiringBatchRows(
        todayEpochDay: Long,
        cutoffEpochDay: Long
    ): List<BatchExpiryReportRowV9>

    @Query("""
        SELECT b.batchId AS batchId, b.itemId AS itemId, i.tradeName AS tradeName,
            i.strength AS strength, b.expiryDate AS expiryDate, b.qtyRemaining AS qtyRemaining
        FROM batches b
        INNER JOIN items i ON i.itemId = b.itemId
        WHERE b.qtyRemaining > 0 AND b.expiryDate IS NOT NULL
            AND b.expiryDate < :todayEpochDay
        ORDER BY b.expiryDate ASC, i.tradeName COLLATE NOCASE, b.batchId
    """)
    suspend fun expiredBatchRows(todayEpochDay: Long): List<BatchExpiryReportRowV9>

    @Query("""
        SELECT saleId AS saleId, displayNo AS displayNo, confirmedAt AS confirmedAt,
            customerName AS customerName, netTotal AS netTotal
        FROM sales_invoices
        WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
        ORDER BY confirmedAt DESC, saleId DESC
    """)
    suspend fun todaySalesRows(fromMillis: Long, toMillis: Long): List<TodaySalesReportRowV9>

    /** Confirmed sales remain in their confirmation period even if cancelled later. */
    @Query("""
        SELECT saleId AS saleId, displayNo AS displayNo, confirmedAt AS confirmedAt,
            customerName AS customerName, netTotal AS netTotal
        FROM sales_invoices
        WHERE confirmedAt IS NOT NULL
          AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
        ORDER BY confirmedAt DESC, saleId DESC
    """)
    suspend fun salesRowsByConfirmationDate(
        fromMillis: Long,
        toMillis: Long
    ): List<TodaySalesReportRowV9>

    /** Dashboard chart includes only invoices that are still confirmed. */
    @Query("""
        SELECT saleId AS saleId, displayNo AS displayNo, confirmedAt AS confirmedAt,
            customerName AS customerName, netTotal AS netTotal
        FROM sales_invoices
        WHERE status = 'CONFIRMED'
          AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis
        ORDER BY confirmedAt DESC, saleId DESC
    """)
    suspend fun confirmedSalesRowsByConfirmationDate(
        fromMillis: Long,
        toMillis: Long
    ): List<TodaySalesReportRowV9>

    /**
     * Monthly confirmed sales by item. Allocations are counted in a correlated subquery
     * so splitting one sale line across several batches never multiplies its quantity or value.
     */
    @Query("""
        SELECT i.itemId AS itemId, i.tradeName AS tradeName, i.strength AS strength,
            i.company AS company,
            SUM(sl.qty) AS quantity,
            SUM(sl.lineTotal) AS sales,
            COALESCE((
                SELECT COUNT(DISTINCT sa.batchId)
                FROM sale_allocations sa
                INNER JOIN sales_lines allocationLine ON allocationLine.lineId = sa.lineId
                INNER JOIN sales_invoices allocationInvoice ON allocationInvoice.saleId = allocationLine.saleId
                WHERE allocationLine.itemId = i.itemId
                  AND allocationInvoice.status = 'CONFIRMED'
                  AND allocationInvoice.confirmedAt >= :fromMillis
                  AND allocationInvoice.confirmedAt < :toMillis
            ), 0) AS batchCount
        FROM sales_invoices si
        INNER JOIN sales_lines sl ON sl.saleId = si.saleId
        INNER JOIN items i ON i.itemId = sl.itemId
        WHERE si.status = 'CONFIRMED'
          AND si.confirmedAt >= :fromMillis AND si.confirmedAt < :toMillis
        GROUP BY i.itemId, i.tradeName, i.strength, i.company
        ORDER BY quantity DESC, sales DESC, i.tradeName COLLATE NOCASE, i.itemId
    """)
    suspend fun itemMovementRows(
        fromMillis: Long,
        toMillis: Long
    ): List<ItemMovementReportRowV9>

    /**
     * Monthly operational totals. Purchase corrections are counted by their own confirmation
     * timestamp and signed supplier delta; expenses come only from expenses, never cash_entries.
     */
    @Query("""
        SELECT
            COALESCE((SELECT SUM(netTotal) FROM sales_invoices
                WHERE confirmedAt IS NOT NULL
                  AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis), 0)
                AS salesTotal,
            (SELECT COUNT(*) FROM sales_invoices
                WHERE confirmedAt IS NOT NULL
                  AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis)
                AS salesCount,
            COALESCE((SELECT SUM(netTotal) FROM purchase_invoices
                WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis), 0)
                AS purchasesTotal,
            (SELECT COUNT(*) FROM purchase_invoices
                WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis)
                AS purchasesCount,
            COALESCE((SELECT SUM(supplierAmountDelta) FROM purchase_corrections
                WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis), 0)
                AS correctionDelta,
            (SELECT COUNT(*) FROM purchase_corrections
                WHERE status = 'CONFIRMED' AND confirmedAt >= :fromMillis AND confirmedAt < :toMillis)
                AS correctionCount,
            COALESCE((SELECT SUM(amount) FROM expenses
                WHERE status = 'ACTIVE' AND expenseDate >= :fromMillis AND expenseDate < :toMillis), 0)
                AS expensesTotal,
            (SELECT COUNT(*) FROM expenses
                WHERE status = 'ACTIVE' AND expenseDate >= :fromMillis AND expenseDate < :toMillis)
                AS expensesCount
    """)
    suspend fun monthlySummary(fromMillis: Long, toMillis: Long): MonthlySummaryReportV9


    /** Sales stay in confirmed month; cancellation reversals use their own ledger month. */
    @Query("""
        SELECT
          COALESCE((SELECT SUM(netTotal) FROM sales_invoices WHERE confirmedAt>=:fromMillis AND confirmedAt<:toMillis),0) AS salesTotal,
          (SELECT COUNT(*) FROM sales_invoices WHERE confirmedAt>=:fromMillis AND confirmedAt<:toMillis) AS salesCount,
          COALESCE((SELECT SUM(netTotal) FROM sales_invoices WHERE status='CANCELLED' AND cancelledAt>=:fromMillis AND cancelledAt<:toMillis),0) AS cancellationsTotal,
          (SELECT COUNT(*) FROM sales_invoices WHERE status='CANCELLED' AND cancelledAt>=:fromMillis AND cancelledAt<:toMillis) AS cancellationCount,
          COALESCE((SELECT SUM(CASE WHEN m.type='SALE' THEN a.referenceCostFrozen ELSE -a.referenceCostFrozen END)
            FROM stock_movements m
            INNER JOIN stock_movements originalSale ON originalSale.movementId=
              CASE WHEN m.type='SALE' THEN m.movementId ELSE m.reversesMovementId END
            INNER JOIN sale_allocations a ON a.allocId=originalSale.allocId
            WHERE m.type IN ('SALE','SALE_CANCEL') AND m.movementDate>=:fromMillis AND m.movementDate<:toMillis),0)
            AS referenceCostOfSales,
          COALESCE((SELECT SUM(CASE WHEN m.type='SALE' THEN a.basicPurchasePriceFrozen ELSE -a.basicPurchasePriceFrozen END)
            FROM stock_movements m
            INNER JOIN stock_movements originalSale ON originalSale.movementId=
              CASE WHEN m.type='SALE' THEN m.movementId ELSE m.reversesMovementId END
            INNER JOIN sale_allocations a ON a.allocId=originalSale.allocId
            WHERE m.type IN ('SALE','SALE_CANCEL') AND m.movementDate>=:fromMillis AND m.movementDate<:toMillis),0)
            AS basicPurchasePriceOfSales,
          (SELECT COUNT(DISTINCT a.allocId)
            FROM stock_movements m
            INNER JOIN stock_movements originalSale ON originalSale.movementId=
              CASE WHEN m.type='SALE' THEN m.movementId ELSE m.reversesMovementId END
            INNER JOIN sale_allocations a ON a.allocId=originalSale.allocId
            WHERE m.type IN ('SALE','SALE_CANCEL') AND m.movementDate>=:fromMillis AND m.movementDate<:toMillis
              AND a.basicPurchasePriceFrozen IS NULL)
            AS basicPurchasePriceMissingAllocationCount,
          COALESCE((SELECT SUM(-costDelta) FROM stock_movements WHERE type IN ('SALE','SALE_CANCEL')
            AND movementDate>=:fromMillis AND movementDate<:toMillis),0) AS actualCostOfSales,
          COALESCE((SELECT SUM(-costDelta) FROM stock_movements WHERE type='STOCK_OUT'
            AND reason IN ('EXPIRED','DAMAGED') AND movementDate>=:fromMillis AND movementDate<:toMillis),0) AS writeOffLoss,
          COALESCE((SELECT SUM(amount) FROM expenses WHERE status='ACTIVE'
            AND expenseDate>=:fromMillis AND expenseDate<:toMillis),0) AS expensesTotal
    """)
    suspend fun monthlyProfitSummary(fromMillis: Long, toMillis: Long): MonthlyProfitReportV9

    @Query("""
        SELECT COUNT(*) FROM items i
        WHERE i.isActive = 1 AND COALESCE(NULLIF(i.reorderLevel, 0), :defaultThreshold) > 0
          AND COALESCE((SELECT SUM(b.qtyRemaining) FROM batches b WHERE b.itemId = i.itemId), 0)
              <= COALESCE(NULLIF(i.reorderLevel, 0), :defaultThreshold)
    """)
    suspend fun lowStockCount(defaultThreshold: Long): Int

    @Query("""
        SELECT COUNT(*) FROM batches
        WHERE qtyRemaining > 0 AND expiryDate IS NOT NULL
          AND expiryDate >= :todayEpochDay AND expiryDate <= :cutoffEpochDay
    """)
    suspend fun expiringBatchCount(todayEpochDay: Long, cutoffEpochDay: Long): Int
}
