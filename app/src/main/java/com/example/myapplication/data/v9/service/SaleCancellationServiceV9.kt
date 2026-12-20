package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.StockMovementEntity
import java.math.BigInteger

sealed interface SaleCancellationResultV9 {
    data class Cancelled(val saleId: Long, val reversalCount: Int) : SaleCancellationResultV9
    data object InvoiceNotFound : SaleCancellationResultV9
    data object NotConfirmed : SaleCancellationResultV9
    data object AlreadyCancelled : SaleCancellationResultV9
    data object HasCustomerReturn : SaleCancellationResultV9
    data object InvalidSaleLedger : SaleCancellationResultV9
    data object InvalidCancellationTime : SaleCancellationResultV9
    data object PurchaseCorrectionBlocksCancellation : SaleCancellationResultV9
}

class SaleCancellationServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    companion object {
        const val PURCHASE_CORRECTION_BLOCK_MESSAGE =
            "لا يمكن إلغاء هذه الفاتورة لأن إحدى دفعاتها خضعت لتصحيح مشتريات مؤكد. راجع سجل التصحيح قبل إجراء أي معالجة."
    }

    suspend fun cancelConfirmedSale(
        saleId: Long,
        cancelReason: String? = null
    ): SaleCancellationResultV9 = database.withTransaction {
        val salesDao = database.salesDao()
        val batchDao = database.batchDao()
        val movementDao = database.stockMovementDao()

        val invoice = salesDao.getInvoice(saleId)
            ?: return@withTransaction SaleCancellationResultV9.InvoiceNotFound
        when (invoice.status) {
            SaleStatus.PENDING -> return@withTransaction SaleCancellationResultV9.NotConfirmed
            SaleStatus.CANCELLED -> return@withTransaction SaleCancellationResultV9.AlreadyCancelled
            SaleStatus.CONFIRMED -> Unit
        }

        val now = clock.nowMillis()
        val confirmedAt = invoice.confirmedAt
        if (now < 0L || confirmedAt == null || now < confirmedAt ||
            invoice.cancelledAt != null || invoice.cancelReason != null
        ) return@withTransaction SaleCancellationResultV9.InvalidCancellationTime

        if (salesDao.hasCustomerReturn(saleId)) {
            return@withTransaction SaleCancellationResultV9.HasCustomerReturn
        }

        val allSaleMovements = movementDao.forSaleId(saleId)
        val saleMovements = allSaleMovements.filter { it.type == MovementType.SALE }
        val reversals = allSaleMovements.filter { it.type == MovementType.SALE_CANCEL }
        val allocations = salesDao.allocationsFor(saleId)
        val lines = salesDao.linesFor(saleId)

        if (saleMovements.isEmpty() || reversals.isNotEmpty() ||
            saleMovements.size != allocations.size || lines.isEmpty()
        ) return@withTransaction SaleCancellationResultV9.InvalidSaleLedger

        val allocationsById = allocations.associateBy { it.allocId }
        val linesById = lines.associateBy { it.lineId }
        if (allocationsById.size != allocations.size || linesById.size != lines.size) {
            return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
        }

        // Validate frozen line totals against the full allocation ledger.
        for (line in lines) {
            if (line.qty <= 0L || line.qty != line.baseQty ||
                line.stripsPerBoxFrozen != 1 || line.unitType.name != "BOX"
            ) return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            val lineAllocations = allocations.filter { it.lineId == line.lineId }
            if (lineAllocations.isEmpty()) return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            val qty = sumNonNegative(lineAllocations.map { it.qtyBase })
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            val revenue = sumNonNegative(lineAllocations.map { it.revenueFrozen })
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            if (qty != line.baseQty || revenue != line.lineTotal) {
                return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            }
        }

        val restorePlan = mutableListOf<RestoreEntry>()
        for (movement in saleMovements) {
            val allocId = movement.allocId
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            val allocation = allocationsById[allocId]
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            val line = linesById[allocation.lineId]
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            val batchId = movement.batchId
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger

            if (movement.saleId != invoice.saleId || movement.invoiceRef != invoice.displayNo ||
                movement.reversesMovementId != null || movement.customerReturnId != null ||
                movement.purchaseCorrectionLineId != null || movement.qtyDelta >= 0L ||
                movement.qtyDelta == Long.MIN_VALUE || movement.costDelta > 0L ||
                movement.costDelta == Long.MIN_VALUE || allocation.batchId != batchId ||
                allocation.lineId != line.lineId || allocation.qtyBase <= 0L ||
                allocation.qtyBase != -movement.qtyDelta || allocation.revenueFrozen < 0L ||
                allocation.costFrozen < 0L || allocation.costFrozen != -movement.costDelta ||
                movement.itemId != line.itemId
            ) return@withTransaction SaleCancellationResultV9.InvalidSaleLedger

            val batch = batchDao.getById(batchId)
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            if (batch.itemId != movement.itemId || batch.unitCost < 0L) {
                return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            }
            if (movementDao.isSaleBlockedByPurchaseCorrection(batchId, movement.movementId)) {
                return@withTransaction SaleCancellationResultV9.PurchaseCorrectionBlocksCancellation
            }
            val expectedFrozenCost = BigInteger.valueOf(allocation.qtyBase)
                .multiply(BigInteger.valueOf(batch.unitCost))
            if (expectedFrozenCost != BigInteger.valueOf(allocation.costFrozen) ||
                expectedFrozenCost > BigInteger.valueOf(Long.MAX_VALUE)
            ) return@withTransaction SaleCancellationResultV9.InvalidSaleLedger


            val expectedCurrentCost = BigInteger.valueOf(batch.qtyRemaining)
                .multiply(BigInteger.valueOf(batch.unitCost))
            if (batch.qtyRemaining < 0L || batch.costRemaining < 0L ||
                expectedCurrentCost != BigInteger.valueOf(batch.costRemaining)
            ) return@withTransaction SaleCancellationResultV9.InvalidSaleLedger

            restorePlan += RestoreEntry(movement, allocation.qtyBase, allocation.costFrozen)
        }

        if (restorePlan.mapNotNull { it.movement.allocId }.toSet() != allocationsById.keys) {
            return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
        }

        for (entry in restorePlan) {
            val original = entry.movement
            val batchId = original.batchId
                ?: return@withTransaction SaleCancellationResultV9.InvalidSaleLedger
            if (batchDao.restoreSale(batchId, entry.qty, entry.cost) != 1) {
                error("PHARMACY_V9:E_SALE_CANCEL_BATCH_RESTORE_FAILED")
            }
            movementDao.insert(
                StockMovementEntity(
                    movementDate = now,
                    type = MovementType.SALE_CANCEL,
                    batchId = batchId,
                    itemId = original.itemId,
                    qtyDelta = entry.qty,
                    costDelta = entry.cost,
                    invoiceRef = invoice.displayNo,
                    saleId = invoice.saleId,
                    allocId = null,
                    reversesMovementId = original.movementId,
                    reason = cancelReason
                )
            )
        }

        // Final write. Triggers must confirm complete one-to-one reversals.
        if (salesDao.markCancelled(saleId, now, cancelReason) != 1) {
            error("PHARMACY_V9:E_SALE_CANCEL_STATE_UPDATE_FAILED")
        }
        SaleCancellationResultV9.Cancelled(saleId, restorePlan.size)
    }

    private fun sumNonNegative(values: List<Long>): Long? {
        if (values.any { it < 0L }) return null
        val sum = values.fold(BigInteger.ZERO) { acc, value -> acc.add(BigInteger.valueOf(value)) }
        return if (sum > BigInteger.valueOf(Long.MAX_VALUE)) null else sum.longValueExact()
    }

    private data class RestoreEntry(
        val movement: StockMovementEntity,
        val qty: Long,
        val cost: Long
    )
}
