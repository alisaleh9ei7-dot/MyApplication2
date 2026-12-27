package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.PurchaseInvoiceEntity
import com.example.myapplication.data.v9.entity.PurchaseLineEntity

@Dao
interface PurchaseDaoV9 {
    @Insert
    suspend fun insertInvoice(invoice: PurchaseInvoiceEntity): Long

    @Insert
    suspend fun insertLine(line: PurchaseLineEntity): Long

    @Insert
    suspend fun insertBatch(batch: BatchEntity): Long

    @Query("SELECT * FROM purchase_invoices WHERE purchaseId = :purchaseId LIMIT 1")
    suspend fun getInvoice(purchaseId: Long): PurchaseInvoiceEntity?

    @Query("SELECT * FROM purchase_invoices WHERE status = 'DRAFT' ORDER BY invoiceDate DESC, purchaseId DESC")
    fun observeDrafts(): kotlinx.coroutines.flow.Flow<List<PurchaseInvoiceEntity>>

    @Query("UPDATE purchase_invoices SET supplierInvoiceNo = :invoiceNo WHERE purchaseId = :purchaseId AND status = 'DRAFT'")
    suspend fun updateDraftSupplierInvoiceNo(purchaseId: Long, invoiceNo: String?): Int

    @Query("""SELECT EXISTS(
        SELECT 1 FROM purchase_invoices
        WHERE supplierId = :supplierId
          AND purchaseId != :excludePurchaseId
          AND supplierInvoiceNo IS NOT NULL
          AND TRIM(supplierInvoiceNo) != ''
          AND LOWER(TRIM(supplierInvoiceNo)) = LOWER(TRIM(:invoiceNo))
    )""")
    suspend fun hasSupplierInvoiceNumber(
        supplierId: Long,
        invoiceNo: String,
        excludePurchaseId: Long
    ): Boolean

    @Query("""
        SELECT pl.unitPurchasePrice
        FROM purchase_lines pl
        INNER JOIN purchase_invoices pi ON pi.purchaseId = pl.purchaseId
        WHERE pl.itemId = :itemId AND pi.status = 'CONFIRMED'
        ORDER BY pi.invoiceDate DESC, pi.purchaseId DESC, pl.lineId DESC
        LIMIT 1
    """)
    suspend fun lastConfirmedUnitPurchasePrice(itemId: Long): Long?

    @Query("SELECT * FROM purchase_lines WHERE purchaseId = :purchaseId ORDER BY lineId")
    suspend fun linesFor(purchaseId: Long): List<PurchaseLineEntity>

    @Query("""SELECT pl.unitPurchasePrice FROM batches b
        INNER JOIN purchase_lines pl ON pl.lineId = b.purchaseLineId
        INNER JOIN purchase_invoices pi ON pi.purchaseId = pl.purchaseId
        WHERE b.batchId = :batchId AND b.source = 'PURCHASE' AND pi.status = 'CONFIRMED'
        LIMIT 1""")
    suspend fun unitPurchasePriceForBatch(batchId: Long): Long?

    @Query("""UPDATE purchase_lines SET paidQty = :paidBoxes, freeQty = :freeBoxes,
        paidBoxes = :paidBoxes, freeBoxes = :freeBoxes,
        unitPurchasePrice = :unitPurchasePrice, lineTotal = :lineTotal,
        expiryDate = :expiryDate, proposedBoxSalePrice = :proposedBoxSalePrice
        WHERE lineId = :lineId AND purchaseId = :purchaseId
          AND EXISTS(SELECT 1 FROM purchase_invoices i
                     WHERE i.purchaseId = :purchaseId AND i.status = 'DRAFT')""")
    suspend fun updateDraftLine(
        lineId: Long, purchaseId: Long, paidBoxes: Long, freeBoxes: Long,
        unitPurchasePrice: Long, lineTotal: Long, expiryDate: Long?,
        proposedBoxSalePrice: Long?
    ): Int

    @Query("""DELETE FROM purchase_lines WHERE lineId = :lineId AND purchaseId = :purchaseId
        AND EXISTS(SELECT 1 FROM purchase_invoices i
                   WHERE i.purchaseId = :purchaseId AND i.status = 'DRAFT')""")
    suspend fun deleteDraftLine(lineId: Long, purchaseId: Long): Int

    @Query("DELETE FROM purchase_invoices WHERE purchaseId = :purchaseId AND status = 'DRAFT'")
    suspend fun deleteDraftInvoice(purchaseId: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM batches WHERE purchaseLineId IN (SELECT lineId FROM purchase_lines WHERE purchaseId = :purchaseId))")
    suspend fun hasPurchaseBatches(purchaseId: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM stock_movements WHERE type = 'PURCHASE' AND invoiceRef = :purchaseRef)")
    suspend fun hasPurchaseMovements(purchaseRef: String): Boolean

    @Query("""UPDATE purchase_lines SET paidQty = :paidQty, freeQty = :freeQty,
        lineTotal = :lineTotal, unitCost = :unitCost,
        initialRoundingDelta = :roundingDelta
        WHERE lineId = :lineId AND purchaseId = :purchaseId""")
    suspend fun updateCalculatedLine(
        lineId: Long,
        purchaseId: Long,
        paidQty: Long,
        freeQty: Long,
        lineTotal: Long,
        unitCost: Long,
        roundingDelta: Long
    ): Int

    /** Must be the final state transition in the purchase-confirmation transaction. */
    @Query("""UPDATE purchase_invoices SET status = 'CONFIRMED', confirmedAt = :confirmedAt,
        netTotal = :netTotal WHERE purchaseId = :purchaseId AND status = 'DRAFT'
        AND confirmedAt IS NULL""")
    suspend fun confirmDraft(purchaseId: Long, confirmedAt: Long, netTotal: Long): Int
}
