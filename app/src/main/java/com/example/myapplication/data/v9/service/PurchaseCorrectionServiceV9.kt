package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.domain.PurchaseCorrectionCalculation
import com.example.myapplication.data.v9.domain.PurchaseCorrectionCalculator
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.PurchaseCorrectionEntity
import com.example.myapplication.data.v9.entity.PurchaseCorrectionLineEntity
import com.example.myapplication.data.v9.entity.PurchaseStatus
import com.example.myapplication.data.v9.entity.StockMovementEntity
import java.math.BigInteger

/** Why a correction line was rejected during preview. */
enum class PurchaseCorrectionIssueV9 {
    PURCHASE_LINE_NOT_FOUND,
    PURCHASE_NOT_CONFIRMED,
    BATCH_NOT_FOUND,
    BATCH_MISMATCH,
    UNSUPPORTED_BATCH_HISTORY,
    /** The draft line's "previous" values no longer match the current purchase/batch state. */
    DRAFT_BASE_CHANGED,
    INVALID_BATCH_LEDGER,
    CALCULATION_REJECTED
}

data class PurchaseCorrectionLinePreviewV9(
    val correctionLineId: Long,
    val purchaseLineId: Long,
    val batchId: Long,
    val correctedUnitCost: Long,
    val newQtyRemaining: Long,
    val qtyDeltaBase: Long,
    val lineSupplierAmountDelta: Long,
    val remainingCostDelta: Long,
    val soldCostAdjustment: Long,
    val roundingDelta: Long
)

sealed interface PurchaseCorrectionPreviewResultV9 {
    data class Ready(
        val correctionId: Long,
        val supplierAmountDelta: Long,
        val lines: List<PurchaseCorrectionLinePreviewV9>
    ) : PurchaseCorrectionPreviewResultV9

    data object CorrectionNotFound : PurchaseCorrectionPreviewResultV9
    /** Not an editable DRAFT (already confirmed, or otherwise closed). */
    data object NotDraft : PurchaseCorrectionPreviewResultV9
    data object EmptyCorrection : PurchaseCorrectionPreviewResultV9
    data object InvalidTime : PurchaseCorrectionPreviewResultV9
    data object ArithmeticOverflow : PurchaseCorrectionPreviewResultV9
    data class InvalidLine(
        val correctionLineId: Long,
        val issue: PurchaseCorrectionIssueV9,
        val detail: String? = null
    ) : PurchaseCorrectionPreviewResultV9
}

sealed interface PurchaseCorrectionConfirmResultV9 {
    data class Confirmed(
        val correctionId: Long,
        val supplierAmountDelta: Long,
        val ledgerMark: Long,
        val lineCount: Int
    ) : PurchaseCorrectionConfirmResultV9

    data object CorrectionNotFound : PurchaseCorrectionConfirmResultV9
    data object AlreadyConfirmed : PurchaseCorrectionConfirmResultV9
    data object NotDraft : PurchaseCorrectionConfirmResultV9
    data object EmptyCorrection : PurchaseCorrectionConfirmResultV9
    /** No valid preview exists (never previewed, or invalidated by a draft edit). */
    data object NotPreviewed : PurchaseCorrectionConfirmResultV9
    /**
     * Data changed after the preview. The preview is invalidated (committed) so the
     * caller must run [PurchaseCorrectionServiceV9.previewCorrection] again.
     */
    data object StalePreview : PurchaseCorrectionConfirmResultV9
    data object InvalidTime : PurchaseCorrectionConfirmResultV9
}

/**
 * V9 purchase correction: preview, then confirm.
 *
 * - preview: calculates every line from the current batch state, stores the results and a
 *   snapshot of the batch state on the draft, and marks the draft as previewed.
 * - confirm: inside ONE transaction, re-reads the batch state, recalculates, and compares with
 *   the stored preview. Any difference invalidates the preview and nothing is applied.
 *
 * Only the remaining batch row is updated. Purchase lines, sale allocations (frozen cost),
 * sales lines and sale prices are never touched. The effect is recorded as one
 * PURCHASE_CORRECTION stock movement per line and by the confirmed correction header.
 */
class PurchaseCorrectionServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {

    suspend fun previewCorrection(correctionId: Long): PurchaseCorrectionPreviewResultV9 =
        database.withReadyTransaction {
            val dao = database.purchaseCorrectionDao()

            val correction = dao.getCorrection(correctionId)
                ?: return@withReadyTransaction PurchaseCorrectionPreviewResultV9.CorrectionNotFound
            if (!isEditableDraft(correction)) {
                return@withReadyTransaction PurchaseCorrectionPreviewResultV9.NotDraft
            }

            val lines = dao.linesForCorrection(correctionId)
            if (lines.isEmpty()) return@withReadyTransaction PurchaseCorrectionPreviewResultV9.EmptyCorrection

            val now = clock.nowMillis()
            if (now < 0L) return@withReadyTransaction PurchaseCorrectionPreviewResultV9.InvalidTime

            // Calculate and validate every line before the first write.
            val plans = ArrayList<PlannedLine>(lines.size)
            for (line in lines) {
                when (val result = computeLine(correction, line)) {
                    is LineResult.Rejected -> return@withReadyTransaction PurchaseCorrectionPreviewResultV9.InvalidLine(
                        line.correctionLineId, result.issue, result.detail
                    )
                    is LineResult.Ok -> plans += result.plan
                }
            }

            val supplierAmountDelta = sumSupplierDelta(plans)
                ?: return@withReadyTransaction PurchaseCorrectionPreviewResultV9.ArithmeticOverflow

            for (plan in plans) {
                val line = plan.line
                val calc = plan.calc
                if (dao.updateDraftLine(
                        correctionId = correctionId,
                        correctionLineId = line.correctionLineId,
                        paidBoxes = line.correctedPaidBoxes,
                        freeBoxes = line.correctedFreeBoxes,
                        unitPurchasePrice = line.correctedUnitPurchasePrice,
                        lineTotal = plan.correctedLineTotal,
                        unitCost = calc.correctedUnitCost,
                        qtyDeltaBase = calc.qtyDeltaBase,
                        remainingCostDelta = calc.remainingCostDelta,
                        soldCostAdjustment = calc.soldCostAdjustment,
                        roundingDelta = calc.roundingDelta
                    ) != 1
                ) error("PHARMACY_V9:E_PURCHASE_CORRECTION_PREVIEW_LINE_WRITE_FAILED")

                if (dao.saveLinePreviewSnapshot(
                        correctionId = correctionId,
                        correctionLineId = line.correctionLineId,
                        qtyReceived = plan.batch.qtyReceived,
                        qtyRemaining = plan.batch.qtyRemaining,
                        costRemaining = plan.batch.costRemaining,
                        unitCost = plan.batch.unitCost,
                        lastMovementId = plan.lastMovementId,
                        basicPurchasePrice = plan.batch.basicPurchasePrice
                    ) != 1
                ) error("PHARMACY_V9:E_PURCHASE_CORRECTION_PREVIEW_SNAPSHOT_FAILED")
            }

            if (dao.markPreviewed(correctionId, supplierAmountDelta, now) != 1) {
                error("PHARMACY_V9:E_PURCHASE_CORRECTION_MARK_PREVIEWED_FAILED")
            }

            PurchaseCorrectionPreviewResultV9.Ready(
                correctionId = correctionId,
                supplierAmountDelta = supplierAmountDelta,
                lines = plans.map { it.toPreview() }
            )
        }

    suspend fun confirmCorrection(correctionId: Long): PurchaseCorrectionConfirmResultV9 =
        database.withReadyTransaction {
            val dao = database.purchaseCorrectionDao()
            val movementDao = database.stockMovementDao()

            val correction = dao.getCorrection(correctionId)
                ?: return@withReadyTransaction PurchaseCorrectionConfirmResultV9.CorrectionNotFound
            if (correction.status == STATUS_CONFIRMED) {
                return@withReadyTransaction PurchaseCorrectionConfirmResultV9.AlreadyConfirmed
            }
            if (!isEditableDraft(correction)) {
                return@withReadyTransaction PurchaseCorrectionConfirmResultV9.NotDraft
            }
            val previewedAt = correction.previewedAt
                ?: return@withReadyTransaction PurchaseCorrectionConfirmResultV9.NotPreviewed

            val lines = dao.linesForCorrection(correctionId)
            if (lines.isEmpty()) return@withReadyTransaction PurchaseCorrectionConfirmResultV9.EmptyCorrection
            if (lines.any { !it.hasFullPreviewSnapshot() }) {
                return@withReadyTransaction PurchaseCorrectionConfirmResultV9.NotPreviewed
            }

            val now = clock.nowMillis()
            if (now < 0L || now < previewedAt) {
                return@withReadyTransaction PurchaseCorrectionConfirmResultV9.InvalidTime
            }

            // Re-validate against the CURRENT data, inside this transaction.
            val plans = ArrayList<PlannedLine>(lines.size)
            for (line in lines) {
                val result = computeLine(correction, line)
                if (result !is LineResult.Ok || !matchesStoredPreview(line, result.plan)) {
                    return@withReadyTransaction invalidateAsStale(correctionId)
                }
                plans += result.plan
            }
            val supplierAmountDelta = sumSupplierDelta(plans)
            if (supplierAmountDelta == null || supplierAmountDelta != correction.supplierAmountDelta) {
                return@withReadyTransaction invalidateAsStale(correctionId)
            }

            // Apply: remaining batch data only (compare-and-set against the validated state).
            for (plan in plans) {
                val batch = plan.batch
                val calc = plan.calc
                val newQtyReceived = Math.addExact(batch.qtyReceived, calc.qtyDeltaBase)
                val newCostRemaining = Math.multiplyExact(calc.newQtyRemaining, calc.correctedUnitCost)

                if (dao.updateBatchAfterCorrection(
                        batchId = batch.batchId,
                        expectedQtyReceived = batch.qtyReceived,
                        expectedQtyRemaining = batch.qtyRemaining,
                        expectedCostRemaining = batch.costRemaining,
                        expectedUnitCost = batch.unitCost,
                        expectedBasicPurchasePrice = batch.basicPurchasePrice,
                        newQtyReceived = newQtyReceived,
                        newQtyRemaining = calc.newQtyRemaining,
                        newCostRemaining = newCostRemaining,
                        newUnitCost = calc.correctedUnitCost,
                        newBasicPurchasePrice = plan.line.correctedUnitPurchasePrice
                    ) != 1
                ) error("PHARMACY_V9:E_PURCHASE_CORRECTION_BATCH_UPDATE_FAILED")

                movementDao.insert(
                    StockMovementEntity(
                        movementDate = now,
                        type = MovementType.PURCHASE_CORRECTION,
                        batchId = batch.batchId,
                        itemId = batch.itemId,
                        qtyDelta = calc.qtyDeltaBase,
                        costDelta = calc.remainingCostDelta,
                        invoiceRef = purchaseReference(correction.purchaseId),
                        reason = correction.reason,
                        note = "CORR-$correctionId",
                        purchaseCorrectionLineId = plan.line.correctionLineId
                    )
                )
            }

            // Captured after the last movement and immediately before the header transition.
            val ledgerMark = movementDao.maxMovementId()
            if (ledgerMark <= 0L) error("PHARMACY_V9:E_PURCHASE_CORRECTION_LEDGER_MARK_INVALID")

            if (dao.confirmDraftCorrection(correctionId, supplierAmountDelta, now, ledgerMark) != 1) {
                error("PHARMACY_V9:E_PURCHASE_CORRECTION_CONFIRM_FAILED")
            }

            PurchaseCorrectionConfirmResultV9.Confirmed(
                correctionId = correctionId,
                supplierAmountDelta = supplierAmountDelta,
                ledgerMark = ledgerMark,
                lineCount = plans.size
            )
        }

    // ---------------------------------------------------------------------------------------

    /** Returning normally commits the invalidation, forcing a fresh preview. */
    private suspend fun invalidateAsStale(correctionId: Long): PurchaseCorrectionConfirmResultV9 {
        database.purchaseCorrectionDao().invalidateCorrectionPreview(correctionId)
        return PurchaseCorrectionConfirmResultV9.StalePreview
    }

    private fun isEditableDraft(correction: PurchaseCorrectionEntity): Boolean =
        correction.status == STATUS_DRAFT &&
            correction.confirmedAt == null &&
            correction.ledgerMark == 0L

    private fun PurchaseCorrectionLineEntity.hasFullPreviewSnapshot(): Boolean =
        previewQtyReceived != null && previewQtyRemaining != null &&
            previewCostRemaining != null && previewUnitCost != null &&
            previewLastMovementId != null && previewBasicPurchasePriceCaptured

    private fun matchesStoredPreview(line: PurchaseCorrectionLineEntity, plan: PlannedLine): Boolean {
        val batch = plan.batch
        val calc = plan.calc
        return line.previewQtyReceived == batch.qtyReceived &&
            line.previewQtyRemaining == batch.qtyRemaining &&
            line.previewCostRemaining == batch.costRemaining &&
            line.previewUnitCost == batch.unitCost &&
            line.previewLastMovementId == plan.lastMovementId &&
            line.previewBasicPurchasePriceCaptured &&
            line.previewBasicPurchasePrice == batch.basicPurchasePrice &&
            line.correctedLineTotal == plan.correctedLineTotal &&
            line.correctedUnitCost == calc.correctedUnitCost &&
            line.qtyDeltaBase == calc.qtyDeltaBase &&
            line.remainingCostDelta == calc.remainingCostDelta &&
            line.soldCostAdjustment == calc.soldCostAdjustment &&
            line.roundingDelta == calc.roundingDelta
    }

    private fun sumSupplierDelta(plans: List<PlannedLine>): Long? {
        var total = BigInteger.ZERO
        for (plan in plans) total = total.add(BigInteger.valueOf(plan.calc.lineSupplierAmountDelta))
        return try {
            total.longValueExact()
        } catch (_: ArithmeticException) {
            null
        }
    }

    /**
     * Pure read + calculation for one correction line, from the current database state.
     * Used by both preview and confirm so both always apply the same rules.
     */
    private suspend fun computeLine(
        correction: PurchaseCorrectionEntity,
        line: PurchaseCorrectionLineEntity
    ): LineResult {
        val dao = database.purchaseCorrectionDao()

        val purchaseLine = dao.getPurchaseLine(line.purchaseLineId)
            ?: return reject(PurchaseCorrectionIssueV9.PURCHASE_LINE_NOT_FOUND)
        if (purchaseLine.purchaseId != correction.purchaseId) {
            return reject(
                PurchaseCorrectionIssueV9.PURCHASE_LINE_NOT_FOUND,
                "Purchase line belongs to another purchase invoice"
            )
        }

        val invoice = database.purchaseDao().getInvoice(correction.purchaseId)
        if (invoice == null || invoice.status != PurchaseStatus.CONFIRMED) {
            return reject(PurchaseCorrectionIssueV9.PURCHASE_NOT_CONFIRMED)
        }

        val batch = dao.getBatch(line.batchId)
            ?: return reject(PurchaseCorrectionIssueV9.BATCH_NOT_FOUND)
        if (batch.purchaseLineId != purchaseLine.lineId ||
            batch.itemId != purchaseLine.itemId ||
            batch.source != BatchSource.PURCHASE ||
            batch.parentBatchId != null ||
            batch.baseUnitsPerBox != purchaseLine.baseUnitsPerBox ||
            line.baseUnitsPerBox != purchaseLine.baseUnitsPerBox
        ) return reject(PurchaseCorrectionIssueV9.BATCH_MISMATCH)

        // Supplier returns are not handled by this correction path.
        if (batch.qtySupplierReturned != 0L) {
            return reject(
                PurchaseCorrectionIssueV9.UNSUPPORTED_BATCH_HISTORY,
                "Batch has supplier returns"
            )
        }

        // "Previous" values = latest confirmed correction of this line, else the original line.
        val latest = dao.latestConfirmedLineCorrection(line.purchaseLineId)
        val prevPaidBoxes = latest?.correctedPaidBoxes ?: purchaseLine.paidBoxes
        val prevFreeBoxes = latest?.correctedFreeBoxes ?: purchaseLine.freeBoxes
        val prevUnitPrice = latest?.correctedUnitPurchasePrice ?: purchaseLine.unitPurchasePrice
        val prevLineTotal = latest?.correctedLineTotal ?: purchaseLine.lineTotal
        val prevUnitCost = latest?.correctedUnitCost ?: purchaseLine.unitCost

        if (line.previousPaidBoxes != prevPaidBoxes ||
            line.previousFreeBoxes != prevFreeBoxes ||
            line.previousUnitPurchasePrice != prevUnitPrice ||
            line.previousLineTotal != prevLineTotal ||
            line.previousUnitCost != prevUnitCost
        ) return reject(PurchaseCorrectionIssueV9.DRAFT_BASE_CHANGED)

        // The batch must agree with those previous values.
        val expectedQtyReceived = BigInteger.valueOf(prevPaidBoxes)
            .add(BigInteger.valueOf(prevFreeBoxes))
            .multiply(BigInteger.valueOf(batch.baseUnitsPerBox))
        if (expectedQtyReceived != BigInteger.valueOf(batch.qtyReceived) ||
            batch.unitCost != prevUnitCost
        ) return reject(
            PurchaseCorrectionIssueV9.INVALID_BATCH_LEDGER,
            "Batch quantity or unit cost does not match the previous purchase values"
        )

        // Ledger check: only known movement types, and movements must add up to the batch balance.
        val movements = dao.movementsForBatch(batch.batchId)
        if (movements.isEmpty() || movements.any { it.type !in SUPPORTED_MOVEMENT_TYPES }) {
            return reject(
                PurchaseCorrectionIssueV9.UNSUPPORTED_BATCH_HISTORY,
                "Batch has no movements or has unsupported movement types"
            )
        }
        var qtySum = BigInteger.ZERO
        var costSum = BigInteger.ZERO
        for (movement in movements) {
            qtySum = qtySum.add(BigInteger.valueOf(movement.qtyDelta))
            costSum = costSum.add(BigInteger.valueOf(movement.costDelta))
        }
        if (qtySum != BigInteger.valueOf(batch.qtyRemaining) ||
            costSum != BigInteger.valueOf(batch.costRemaining)
        ) return reject(
            PurchaseCorrectionIssueV9.INVALID_BATCH_LEDGER,
            "Batch movements do not add up to the batch balance"
        )
        val lastMovementId = movements.maxOf { it.movementId }

        val calc: PurchaseCorrectionCalculation = try {
            PurchaseCorrectionCalculator.calc(
                currentLineCost = prevLineTotal,
                currentQty = batch.qtyReceived,
                costRemaining = batch.costRemaining,
                qtyRemaining = batch.qtyRemaining,
                previousUnitCost = batch.unitCost,
                correctedPaidBoxes = line.correctedPaidBoxes,
                correctedFreeBoxes = line.correctedFreeBoxes,
                correctedUnitPurchasePrice = line.correctedUnitPurchasePrice,
                baseUnitsPerBox = batch.baseUnitsPerBox
            )
        } catch (e: IllegalArgumentException) {
            return reject(PurchaseCorrectionIssueV9.CALCULATION_REJECTED, e.message)
        } catch (e: IllegalStateException) {
            return reject(PurchaseCorrectionIssueV9.CALCULATION_REJECTED, e.message)
        } catch (e: ArithmeticException) {
            return reject(PurchaseCorrectionIssueV9.CALCULATION_REJECTED, e.message)
        }

        val correctedLineTotal = try {
            val total = Math.multiplyExact(line.correctedPaidBoxes, line.correctedUnitPurchasePrice)
            if (Math.subtractExact(total, prevLineTotal) != calc.lineSupplierAmountDelta) {
                return reject(
                    PurchaseCorrectionIssueV9.CALCULATION_REJECTED,
                    "Line supplier delta mismatch"
                )
            }
            total
        } catch (e: ArithmeticException) {
            return reject(PurchaseCorrectionIssueV9.CALCULATION_REJECTED, e.message)
        }

        return LineResult.Ok(
            PlannedLine(
                line = line,
                batch = batch,
                calc = calc,
                correctedLineTotal = correctedLineTotal,
                lastMovementId = lastMovementId
            )
        )
    }

    private fun reject(issue: PurchaseCorrectionIssueV9, detail: String? = null) =
        LineResult.Rejected(issue, detail)

    /** Stable internal reference, same format as the purchase posting movements. */
    private fun purchaseReference(purchaseId: Long): String = "PUR-$purchaseId"

    private class PlannedLine(
        val line: PurchaseCorrectionLineEntity,
        val batch: BatchEntity,
        val calc: PurchaseCorrectionCalculation,
        val correctedLineTotal: Long,
        val lastMovementId: Long
    ) {
        fun toPreview() = PurchaseCorrectionLinePreviewV9(
            correctionLineId = line.correctionLineId,
            purchaseLineId = line.purchaseLineId,
            batchId = batch.batchId,
            correctedUnitCost = calc.correctedUnitCost,
            newQtyRemaining = calc.newQtyRemaining,
            qtyDeltaBase = calc.qtyDeltaBase,
            lineSupplierAmountDelta = calc.lineSupplierAmountDelta,
            remainingCostDelta = calc.remainingCostDelta,
            soldCostAdjustment = calc.soldCostAdjustment,
            roundingDelta = calc.roundingDelta
        )
    }

    private sealed interface LineResult {
        class Ok(val plan: PlannedLine) : LineResult
        class Rejected(val issue: PurchaseCorrectionIssueV9, val detail: String?) : LineResult
    }

    private companion object {
        const val STATUS_DRAFT = "DRAFT"
        const val STATUS_CONFIRMED = "CONFIRMED"

        val SUPPORTED_MOVEMENT_TYPES = setOf(
            MovementType.PURCHASE,
            MovementType.SALE,
            MovementType.SALE_CANCEL,
            MovementType.PURCHASE_CORRECTION
        )
    }
}
