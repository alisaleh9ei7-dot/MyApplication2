package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.domain.SupplierBalanceCalculatorV9
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.PurchaseStatus
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.StockMovementEntity
import com.example.myapplication.data.v9.entity.SupplierEntryEntity
import com.example.myapplication.data.v9.entity.SupplierEntryType
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

sealed interface PurchaseConfirmationResultV9 {
    data class Confirmed(val purchaseId: Long, val batchCount: Int, val netTotal: Long) : PurchaseConfirmationResultV9
    data object InvoiceNotFound : PurchaseConfirmationResultV9
    data object AlreadyConfirmed : PurchaseConfirmationResultV9
    data object NotDraft : PurchaseConfirmationResultV9
    data object EmptyInvoice : PurchaseConfirmationResultV9
    data object InvalidInvoice : PurchaseConfirmationResultV9
    data object DuplicateItem : PurchaseConfirmationResultV9
    data object InvalidPurchaseLine : PurchaseConfirmationResultV9
    data object ArithmeticOverflow : PurchaseConfirmationResultV9
    data class ItemUnavailable(val itemId: Long) : PurchaseConfirmationResultV9
    data class ItemFactorMismatch(val itemId: Long) : PurchaseConfirmationResultV9
    data class ExpiryRequired(val itemId: Long) : PurchaseConfirmationResultV9
    data class ExpiryExpired(val itemId: Long, val expiryDate: Long) : PurchaseConfirmationResultV9
    data object ExistingPurchaseArtifacts : PurchaseConfirmationResultV9
    data object InvalidPaidAmount : PurchaseConfirmationResultV9
    data object ExistingPaymentArtifact : PurchaseConfirmationResultV9
}

/**
 * V9 purchase posting. Drafts have no stock/supplier-balance effect.
 * Batch creation, PURCHASE movements, line snapshots and invoice confirmation
 * are committed atomically; invoice status is the final write.
 */
class PurchaseServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun confirmDraftPurchase(
        purchaseId: Long,
        paidAmount: Long = 0L
    ): PurchaseConfirmationResultV9 {
        DatabaseReadinessGate.requireReady()
        if (paidAmount < 0L) return PurchaseConfirmationResultV9.InvalidPaidAmount
        return try {
            database.withReadyTransaction {
                val purchaseDao = database.purchaseDao()
                val itemDao = database.itemDao()
                val movementDao = database.stockMovementDao()
                val supplierDao = database.supplierDao()

                val invoice = purchaseDao.getInvoice(purchaseId)
                    ?: return@withReadyTransaction PurchaseConfirmationResultV9.InvoiceNotFound
                when (invoice.status) {
                    PurchaseStatus.CONFIRMED -> return@withReadyTransaction PurchaseConfirmationResultV9.AlreadyConfirmed
                    PurchaseStatus.CANCELLED -> return@withReadyTransaction PurchaseConfirmationResultV9.NotDraft
                    PurchaseStatus.DRAFT -> Unit
                }
                if (invoice.confirmedAt != null || invoice.generalDiscount != 0L) {
                    return@withReadyTransaction PurchaseConfirmationResultV9.InvalidInvoice
                }
                val paymentRequestUuid = purchasePaymentRequestUuid(invoice.requestUuid)
                if (supplierDao.getEntryByRequestUuid(paymentRequestUuid) != null) {
                    return@withReadyTransaction PurchaseConfirmationResultV9.ExistingPaymentArtifact
                }

                val lines = purchaseDao.linesFor(purchaseId).sortedBy { it.lineId }
                if (lines.isEmpty()) return@withReadyTransaction PurchaseConfirmationResultV9.EmptyInvoice
                if (lines.map { it.itemId }.toSet().size != lines.size) {
                    return@withReadyTransaction PurchaseConfirmationResultV9.DuplicateItem
                }

                val purchaseRef = purchaseReference(purchaseId)
                if (purchaseDao.hasPurchaseBatches(purchaseId) ||
                    purchaseDao.hasPurchaseMovements(purchaseRef)
                ) return@withReadyTransaction PurchaseConfirmationResultV9.ExistingPurchaseArtifacts

                val now = clock.nowMillis()
                if (now < 0L) return@withReadyTransaction PurchaseConfirmationResultV9.InvalidInvoice
                val todayEpochDay = Instant.ofEpochMilli(now)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
                    .toEpochDay()

                // Calculate and validate every line before the first stock write.
                val planned = ArrayList<PlannedPurchaseLine>(lines.size)
                var invoiceTotal = BigInteger.ZERO
                for (line in lines) {
                    if (line.paidBoxes < 0L || line.freeBoxes < 0L ||
                        line.paidBoxes == 0L && line.freeBoxes == 0L ||
                        line.unitPurchasePrice < 0L || line.lineDiscount != 0L ||
                        line.freeBoxes > 0L && line.unitPurchasePrice == 0L ||
                        line.proposedBoxSalePrice != null && line.proposedBoxSalePrice <= 0L
                    ) return@withReadyTransaction PurchaseConfirmationResultV9.InvalidPurchaseLine

                    val item = itemDao.getById(line.itemId)
                        ?: return@withReadyTransaction PurchaseConfirmationResultV9.ItemUnavailable(line.itemId)
                    if (!item.isActive) {
                        return@withReadyTransaction PurchaseConfirmationResultV9.ItemUnavailable(line.itemId)
                    }
                    // The legacy conversion column is retained for schema compatibility only.
                    // Confirmed stock is always posted as boxes, so its stored value is fixed to 1.
                    if (item.requiresExpiry) {
                        val expiryDate = line.expiryDate
                            ?: return@withReadyTransaction PurchaseConfirmationResultV9.ExpiryRequired(line.itemId)
                        if (expiryDate < todayEpochDay) {
                            return@withReadyTransaction PurchaseConfirmationResultV9.ExpiryExpired(line.itemId, expiryDate)
                        }
                    }

                    val paidQty = line.paidBoxes
                    val freeQty = line.freeBoxes
                    val totalQty = add(paidQty, freeQty)
                        ?: return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    if (totalQty <= 0L) return@withReadyTransaction PurchaseConfirmationResultV9.InvalidPurchaseLine

                    val lineTotal = multiply(line.paidBoxes, line.unitPurchasePrice)
                        ?: return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    val unitCost = roundHalfUp(lineTotal, totalQty)
                        ?: return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    // costRemaining is the accounting source of truth. Do not replace
                    // the actual paid purchase amount with rounded unitCost × quantity.
                    val totalCost = lineTotal
                    val displayedExtendedCost = multiply(totalQty, unitCost)
                        ?: return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    val roundingDelta = try {
                        Math.subtractExact(lineTotal, displayedExtendedCost)
                    } catch (_: ArithmeticException) {
                        return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    }
                    invoiceTotal = invoiceTotal.add(BigInteger.valueOf(lineTotal))
                    if (invoiceTotal > LONG_MAX) {
                        return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    }
                    planned += PlannedPurchaseLine(
                        line = line,
                        paidQty = paidQty,
                        freeQty = freeQty,
                        totalQty = totalQty,
                        lineTotal = lineTotal,
                        unitCost = unitCost,
                        totalCost = totalCost,
                        roundingDelta = roundingDelta
                    )
                }

                val netTotal = invoiceTotal.longValueExact()
                if (paidAmount > 0L) {
                    try {
                        SupplierBalanceCalculatorV9.calculate(
                            openingAmounts = supplierDao.activeOpeningAmounts(invoice.supplierId),
                            confirmedPurchaseTotals = supplierDao.confirmedPurchaseTotals(invoice.supplierId) + netTotal,
                            confirmedCorrectionDeltas = supplierDao.confirmedCorrectionDeltas(invoice.supplierId),
                            activePaymentAmounts = supplierDao.activePaymentAmounts(invoice.supplierId) + paidAmount
                        )
                    } catch (_: ArithmeticException) {
                        return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    } catch (_: IllegalArgumentException) {
                        return@withReadyTransaction PurchaseConfirmationResultV9.ArithmeticOverflow
                    }
                }
                for (plan in planned) {
                    plan.line.proposedBoxSalePrice?.let { proposedPrice ->
                        if (itemDao.updateBoxSalePrice(plan.line.itemId, proposedPrice) != 1) {
                            throw PurchaseConfirmationAbortV9(PurchaseConfirmationResultV9.InvalidPurchaseLine)
                        }
                    }
                    if (purchaseDao.updateCalculatedLine(
                            lineId = plan.line.lineId,
                            purchaseId = purchaseId,
                            paidQty = plan.paidQty,
                            freeQty = plan.freeQty,
                            lineTotal = plan.lineTotal,
                            unitCost = plan.unitCost,
                            roundingDelta = plan.roundingDelta
                        ) != 1
                    ) throw PurchaseConfirmationAbortV9(PurchaseConfirmationResultV9.InvalidPurchaseLine)

                    val batchId = purchaseDao.insertBatch(
                        BatchEntity(
                            itemId = plan.line.itemId,
                            baseUnitsPerBox = 1L,
                            source = BatchSource.PURCHASE,
                            purchaseLineId = plan.line.lineId,
                            parentBatchId = null,
                            qtyReceived = plan.totalQty,
                            qtyRemaining = plan.totalQty,
                            qtySupplierReturned = 0L,
                            costRemaining = plan.totalCost,
                            unitCost = plan.unitCost,
                            costIsEstimated = plan.line.costIsEstimated,
                            salePrice = null,
                            expiryDate = plan.line.expiryDate,
                            receivedAt = now,
                            isSellable = true,
                            basicPurchasePrice = plan.line.unitPurchasePrice
                        )
                    )

                    movementDao.insert(
                        StockMovementEntity(
                            movementDate = now,
                            type = MovementType.PURCHASE,
                            batchId = batchId,
                            itemId = plan.line.itemId,
                            qtyDelta = plan.totalQty,
                            costDelta = plan.totalCost,
                            invoiceRef = purchaseRef
                        )
                    )
                }

                // Record any amount paid now in the same transaction as stock posting.
                // A stable request key prevents a duplicate payment for this purchase.
                if (paidAmount > 0L) {
                    val paymentId = supplierDao.insertEntry(
                        SupplierEntryEntity(
                            supplierId = invoice.supplierId,
                            type = SupplierEntryType.PAYMENT,
                            amount = paidAmount,
                            entryDate = now,
                            status = RecordStatus.ACTIVE,
                            reference = purchaseRef,
                            note = "دفعة عند تأكيد فاتورة الشراء",
                            requestUuid = paymentRequestUuid
                        )
                    )
                    if (paymentId == -1L) {
                        throw PurchaseConfirmationAbortV9(PurchaseConfirmationResultV9.ExistingPaymentArtifact)
                    }
                }

                // Invoice confirmation remains the final state transition in this transaction.
                if (purchaseDao.confirmDraft(purchaseId, now, netTotal) != 1) {
                    throw PurchaseConfirmationAbortV9(PurchaseConfirmationResultV9.NotDraft)
                }
                PurchaseConfirmationResultV9.Confirmed(purchaseId, planned.size, netTotal)
            }
        } catch (abort: PurchaseConfirmationAbortV9) {
            abort.result
        }
    }

    /** Stable payment key derived from the invoice request key; safe across UI retries. */
    private fun purchasePaymentRequestUuid(invoiceRequestUuid: String): String =
        UUID.nameUUIDFromBytes("purchase-payment:$invoiceRequestUuid".toByteArray(Charsets.UTF_8)).toString()

    /** Stable internal reference; supplier's own invoice number is not guaranteed unique. */
    private fun purchaseReference(purchaseId: Long): String = "PUR-$purchaseId"

    private fun multiply(a: Long, b: Long): Long? {
        if (a < 0L || b < 0L) return null
        val result = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b))
        return if (result > LONG_MAX) null else result.longValueExact()
    }

    private fun add(a: Long, b: Long): Long? {
        return try {
            Math.addExact(a, b)
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Integer HALF_UP rounding, with no floating-point intermediate. */
    private fun roundHalfUp(numerator: Long, denominator: Long): Long? {
        if (numerator < 0L || denominator <= 0L) return null
        val n = BigInteger.valueOf(numerator)
        val d = BigInteger.valueOf(denominator)
        val division = n.divideAndRemainder(d)
        val rounded = if (division[1].shiftLeft(1) >= d) division[0].add(BigInteger.ONE) else division[0]
        return if (rounded > LONG_MAX) null else rounded.longValueExact()
    }

    private data class PlannedPurchaseLine(
        val line: com.example.myapplication.data.v9.entity.PurchaseLineEntity,
        val paidQty: Long,
        val freeQty: Long,
        val totalQty: Long,
        val lineTotal: Long,
        val unitCost: Long,
        val totalCost: Long,
        val roundingDelta: Long
    )

    private class PurchaseConfirmationAbortV9(val result: PurchaseConfirmationResultV9) :
        RuntimeException(null, null, false, false)

    private companion object {
        val LONG_MAX: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
    }
}
