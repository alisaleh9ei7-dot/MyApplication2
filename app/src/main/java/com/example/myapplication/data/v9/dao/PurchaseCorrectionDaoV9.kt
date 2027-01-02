package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.PurchaseCorrectionEntity
import com.example.myapplication.data.v9.entity.PurchaseCorrectionLineEntity
import com.example.myapplication.data.v9.entity.PurchaseLineEntity
import com.example.myapplication.data.v9.entity.StockMovementEntity

/**
 * Persistence surface for V9 purchase corrections.
 * Business calculations and confirmation orchestration belong to the service.
 * Draft mutations invalidate the preview in the same Room transaction.
 */
@Dao
interface PurchaseCorrectionDaoV9 {

    @Insert
    suspend fun insertCorrection(correction: PurchaseCorrectionEntity): Long

    @Insert
    suspend fun insertCorrectionLineData(line: PurchaseCorrectionLineEntity): Long

    @Transaction
    suspend fun insertCorrectionLine(line: PurchaseCorrectionLineEntity): Long {
        val parent = getCorrection(line.correctionId)
            ?: throw IllegalArgumentException("Correction ${line.correctionId} does not exist")

        check(
            parent.status == "DRAFT" &&
                    parent.confirmedAt == null &&
                    parent.ledgerMark == 0L
        ) { "Correction is not editable" }

        return insertCorrectionLineData(line)
    }

    @Query("SELECT * FROM purchase_corrections WHERE correctionId = :correctionId LIMIT 1")
    suspend fun getCorrection(correctionId: Long): PurchaseCorrectionEntity?

    @Query("SELECT * FROM purchase_corrections WHERE requestUuid = :requestUuid LIMIT 1")
    suspend fun getCorrectionByRequestUuid(requestUuid: String): PurchaseCorrectionEntity?

    @Query("SELECT * FROM purchase_corrections WHERE purchaseId = :purchaseId ORDER BY correctionId")
    suspend fun correctionsForPurchase(purchaseId: Long): List<PurchaseCorrectionEntity>

    @Query("SELECT * FROM purchase_correction_lines WHERE correctionId = :correctionId ORDER BY correctionLineId")
    suspend fun linesForCorrection(correctionId: Long): List<PurchaseCorrectionLineEntity>

    @Query("""
        SELECT pcl.* FROM purchase_correction_lines AS pcl
        INNER JOIN purchase_corrections AS pc ON pc.correctionId = pcl.correctionId
        WHERE pcl.purchaseLineId = :purchaseLineId AND pc.status = 'CONFIRMED'
        ORDER BY pc.correctionId DESC, pcl.correctionLineId DESC
        LIMIT 1
    """)
    suspend fun latestConfirmedLineCorrection(purchaseLineId: Long): PurchaseCorrectionLineEntity?

    @Query("SELECT * FROM purchase_lines WHERE lineId = :purchaseLineId LIMIT 1")
    suspend fun getPurchaseLine(purchaseLineId: Long): PurchaseLineEntity?

    @Query("SELECT * FROM batches WHERE batchId = :batchId LIMIT 1")
    suspend fun getBatch(batchId: Long): BatchEntity?

    @Query("SELECT * FROM stock_movements WHERE batchId = :batchId ORDER BY movementId")
    suspend fun movementsForBatch(batchId: Long): List<StockMovementEntity>

    @Query("SELECT COALESCE(MAX(movementId), 0) FROM stock_movements")
    suspend fun maxMovementId(): Long

    @Query("""
        UPDATE purchase_correction_lines
        SET previewQtyReceived = :qtyReceived,
            previewQtyRemaining = :qtyRemaining,
            previewCostRemaining = :costRemaining,
            previewUnitCost = :unitCost,
            previewLastMovementId = :lastMovementId,
            previewBasicPurchasePrice = :basicPurchasePrice,
            previewBasicPurchasePriceCaptured = 1
        WHERE correctionLineId = :correctionLineId
          AND correctionId = :correctionId
          AND EXISTS (
              SELECT 1 FROM purchase_corrections
              WHERE correctionId = :correctionId
                AND status = 'DRAFT'
                AND confirmedAt IS NULL
                AND ledgerMark = 0
          )
    """)
    suspend fun saveLinePreviewSnapshot(
        correctionId: Long,
        correctionLineId: Long,
        qtyReceived: Long,
        qtyRemaining: Long,
        costRemaining: Long,
        unitCost: Long,
        lastMovementId: Long,
        basicPurchasePrice: Long?
    ): Int

    @Query("""
        UPDATE purchase_corrections
        SET supplierAmountDelta = :supplierAmountDelta,
            previewedAt = :previewedAt
        WHERE correctionId = :correctionId
          AND status = 'DRAFT'
          AND confirmedAt IS NULL
          AND ledgerMark = 0
          AND EXISTS (
              SELECT 1 FROM purchase_correction_lines
              WHERE correctionId = :correctionId
          )
          AND NOT EXISTS (
              SELECT 1 FROM purchase_correction_lines
              WHERE correctionId = :correctionId
                AND (
                    previewQtyReceived IS NULL
                    OR previewQtyRemaining IS NULL
                    OR previewCostRemaining IS NULL
                    OR previewUnitCost IS NULL
                    OR previewLastMovementId IS NULL
                    OR previewBasicPurchasePriceCaptured = 0
                )
          )
    """)
    suspend fun markPreviewed(
        correctionId: Long,
        supplierAmountDelta: Long,
        previewedAt: Long
    ): Int

    @Query("""
        UPDATE purchase_correction_lines
        SET correctedPaidBoxes = :paidBoxes,
            correctedFreeBoxes = :freeBoxes,
            correctedUnitPurchasePrice = :unitPurchasePrice,
            correctedLineTotal = :lineTotal,
            correctedUnitCost = :unitCost,
            qtyDeltaBase = :qtyDeltaBase,
            remainingCostDelta = :remainingCostDelta,
            soldCostAdjustment = :soldCostAdjustment,
            roundingDelta = :roundingDelta,
            previewQtyReceived = NULL,
            previewQtyRemaining = NULL,
            previewCostRemaining = NULL,
            previewUnitCost = NULL,
            previewLastMovementId = NULL,
            previewBasicPurchasePrice = NULL,
            previewBasicPurchasePriceCaptured = 0
        WHERE correctionLineId = :correctionLineId
          AND correctionId = :correctionId
          AND EXISTS (
              SELECT 1 FROM purchase_corrections
              WHERE correctionId = :correctionId
                AND status = 'DRAFT'
                AND confirmedAt IS NULL
                AND ledgerMark = 0
          )
    """)
    suspend fun updateDraftLineData(
        correctionId: Long,
        correctionLineId: Long,
        paidBoxes: Long,
        freeBoxes: Long,
        unitPurchasePrice: Long,
        lineTotal: Long,
        unitCost: Long,
        qtyDeltaBase: Long,
        remainingCostDelta: Long,
        soldCostAdjustment: Long,
        roundingDelta: Long
    ): Int

    @Query("""
        UPDATE purchase_corrections
        SET previewedAt = NULL
        WHERE correctionId = :correctionId
          AND status = 'DRAFT'
          AND confirmedAt IS NULL
          AND ledgerMark = 0
    """)
    suspend fun invalidateCorrectionPreview(correctionId: Long): Int

    @Transaction
    suspend fun updateDraftLine(
        correctionId: Long,
        correctionLineId: Long,
        paidBoxes: Long,
        freeBoxes: Long,
        unitPurchasePrice: Long,
        lineTotal: Long,
        unitCost: Long,
        qtyDeltaBase: Long,
        remainingCostDelta: Long,
        soldCostAdjustment: Long,
        roundingDelta: Long
    ): Int {
        val changed = updateDraftLineData(
            correctionId = correctionId,
            correctionLineId = correctionLineId,
            paidBoxes = paidBoxes,
            freeBoxes = freeBoxes,
            unitPurchasePrice = unitPurchasePrice,
            lineTotal = lineTotal,
            unitCost = unitCost,
            qtyDeltaBase = qtyDeltaBase,
            remainingCostDelta = remainingCostDelta,
            soldCostAdjustment = soldCostAdjustment,
            roundingDelta = roundingDelta
        )

        if (changed == 1) invalidateCorrectionPreview(correctionId)
        return changed
    }

    @Query("""
        DELETE FROM purchase_correction_lines
        WHERE correctionId = :correctionId
          AND EXISTS (
              SELECT 1 FROM purchase_corrections
              WHERE correctionId = :correctionId
                AND status = 'DRAFT'
                AND confirmedAt IS NULL
                AND ledgerMark = 0
          )
    """)
    suspend fun deleteDraftLinesData(correctionId: Long): Int

    @Transaction
    suspend fun deleteDraftLines(correctionId: Long): Int {
        val deleted = deleteDraftLinesData(correctionId)
        if (deleted > 0) invalidateCorrectionPreview(correctionId)
        return deleted
    }

    @Query("""
        DELETE FROM purchase_corrections
        WHERE correctionId = :correctionId
          AND status = 'DRAFT'
          AND confirmedAt IS NULL
          AND ledgerMark = 0
    """)
    suspend fun deleteDraftCorrectionData(correctionId: Long): Int

    @Transaction
    suspend fun deleteDraftCorrection(correctionId: Long): Int {
        val correction = getCorrection(correctionId) ?: return 0

        check(
            correction.status == "DRAFT" &&
                    correction.confirmedAt == null &&
                    correction.ledgerMark == 0L
        ) { "Only an unconfirmed draft correction can be deleted" }

        deleteDraftLinesData(correctionId)
        return deleteDraftCorrectionData(correctionId)
    }

    /** Compare-and-set batch update; caller must already be in the confirmation transaction. */
    @Query("""
        UPDATE batches
        SET qtyReceived = :newQtyReceived,
            qtyRemaining = :newQtyRemaining,
            costRemaining = :newCostRemaining,
            unitCost = :newUnitCost,
            basicPurchasePrice = :newBasicPurchasePrice
        WHERE batchId = :batchId
          AND qtyReceived = :expectedQtyReceived
          AND qtyRemaining = :expectedQtyRemaining
          AND costRemaining = :expectedCostRemaining
          AND unitCost = :expectedUnitCost
          AND basicPurchasePrice IS :expectedBasicPurchasePrice
    """)
    suspend fun updateBatchAfterCorrection(
        batchId: Long,
        expectedQtyReceived: Long,
        expectedQtyRemaining: Long,
        expectedCostRemaining: Long,
        expectedUnitCost: Long,
        expectedBasicPurchasePrice: Long?,
        newQtyReceived: Long,
        newQtyRemaining: Long,
        newCostRemaining: Long,
        newUnitCost: Long,
        newBasicPurchasePrice: Long
    ): Int

    /** Final header transition; ledgerMark is captured by the service immediately beforehand. */
    @Query("""
        UPDATE purchase_corrections
        SET status = 'CONFIRMED',
            supplierAmountDelta = :supplierAmountDelta,
            confirmedAt = :confirmedAt,
            ledgerMark = :ledgerMark
        WHERE correctionId = :correctionId
          AND status = 'DRAFT'
          AND previewedAt IS NOT NULL
          AND confirmedAt IS NULL
          AND ledgerMark = 0
    """)
    suspend fun confirmDraftCorrection(
        correctionId: Long,
        supplierAmountDelta: Long,
        confirmedAt: Long,
        ledgerMark: Long
    ): Int
}
