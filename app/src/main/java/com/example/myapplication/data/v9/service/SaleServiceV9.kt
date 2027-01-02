package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.SaleAllocationEntity
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import com.example.myapplication.data.v9.entity.SalesLineEntity
import com.example.myapplication.data.v9.entity.StockMovementEntity
import com.example.myapplication.data.v9.domain.BatchCostAllocatorV9
import java.math.BigInteger
import java.time.Instant

sealed interface SaleConfirmationResultV9 {
    data class Confirmed(val saleId: Long, val allocationCount: Int) : SaleConfirmationResultV9
    data object InvoiceNotFound : SaleConfirmationResultV9
    data object AlreadyConfirmed : SaleConfirmationResultV9
    data object AlreadyCancelled : SaleConfirmationResultV9
    data object EmptyInvoice : SaleConfirmationResultV9
    data object InvalidInvoiceTotals : SaleConfirmationResultV9
    data object InvalidSaleLine : SaleConfirmationResultV9
    data object InvalidBatchCostBalance : SaleConfirmationResultV9
    data class ItemUnavailable(val itemId: Long) : SaleConfirmationResultV9
    data class ItemFactorMismatch(val itemId: Long) : SaleConfirmationResultV9
    data class BatchFactorMismatch(val itemId: Long, val batchId: Long) : SaleConfirmationResultV9
    data class InsufficientStock(
        val itemId: Long,
        val requestedBaseQty: Long,
        val availableBaseQty: Long
    ) : SaleConfirmationResultV9
}

/** V9 sale posting: allocation, batch balance and immutable SALE movement are atomic. */
class SaleServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun confirmPendingSale(saleId: Long): SaleConfirmationResultV9 {
        return try {
            database.withReadyTransaction {
                val salesDao = database.salesDao()
                val batchDao = database.batchDao()
                val itemDao = database.itemDao()
                val movementDao = database.stockMovementDao()

                val invoice = salesDao.getInvoice(saleId)
                    ?: return@withReadyTransaction SaleConfirmationResultV9.InvoiceNotFound
                when (invoice.status) {
                    SaleStatus.CONFIRMED -> return@withReadyTransaction SaleConfirmationResultV9.AlreadyConfirmed
                    SaleStatus.CANCELLED -> return@withReadyTransaction SaleConfirmationResultV9.AlreadyCancelled
                    SaleStatus.PENDING -> Unit
                }

                val lines = salesDao.linesFor(saleId).sortedBy { it.lineId }
                if (lines.isEmpty()) return@withReadyTransaction SaleConfirmationResultV9.EmptyInvoice
                // A PENDING invoice must not already have posted stock or allocation rows.
                if (salesDao.allocationsFor(saleId).isNotEmpty() ||
                    movementDao.forSaleId(saleId).isNotEmpty()
                ) return@withReadyTransaction SaleConfirmationResultV9.InvalidSaleLine
                if (invoice.confirmedAt != null || invoice.cancelledAt != null ||
                    invoice.cancelReason != null
                ) return@withReadyTransaction SaleConfirmationResultV9.InvalidSaleLine
                if (lines.any { !isValidLine(it) }) {
                    return@withReadyTransaction SaleConfirmationResultV9.InvalidSaleLine
                }
                if (!validateInvoiceTotals(invoice, lines)) {
                    return@withReadyTransaction SaleConfirmationResultV9.InvalidInvoiceTotals
                }

                val now = clock.nowMillis()
                if (now < 0L) return@withReadyTransaction SaleConfirmationResultV9.InvalidSaleLine
                val todayEpochDay = Instant.ofEpochMilli(now)
                    .atZone(clock.timeZone().toZoneId())
                    .toLocalDate()
                    .toEpochDay()

                // Plan the entire invoice first. Virtual balances handle multiple lines using one batch.
                val virtualBalances = mutableMapOf<Long, VirtualBatchBalance>()
                val planned = mutableListOf<PlannedAllocation>()

                for (line in lines) {
                    val item = itemDao.getById(line.itemId)
                        ?: return@withReadyTransaction SaleConfirmationResultV9.ItemUnavailable(line.itemId)
                    if (!item.isActive) {
                        return@withReadyTransaction SaleConfirmationResultV9.ItemUnavailable(line.itemId)
                    }
                    val eligible = batchDao.sellableFefo(line.itemId, todayEpochDay)
                    val available = sumAvailable(eligible, virtualBalances)
                    if (available < line.qty) {
                        return@withReadyTransaction SaleConfirmationResultV9.InsufficientStock(
                            line.itemId, line.qty, available
                        )
                    }

                    // qty is the only operational sale quantity and is always counted in boxes.
                    var remaining = line.qty
                    val takes = mutableListOf<LineTake>()
                    for (batch in eligible) {
                        if (remaining == 0L) break
                        val balance = virtualBalances.getOrPut(batch.batchId) {
                            if (batch.qtyRemaining <= 0L || batch.costRemaining < 0L ||
                                batch.unitCost < 0L
                            ) return@withReadyTransaction SaleConfirmationResultV9.InvalidBatchCostBalance
                            VirtualBatchBalance(batch.qtyRemaining, batch.costRemaining)
                        }
                        if (balance.qtyRemaining <= 0L) continue
                        val takeQty = minOf(remaining, balance.qtyRemaining)
                        val costOut = BatchCostAllocatorV9.allocate(
                            costRemaining = balance.costRemaining,
                            qtyRemaining = balance.qtyRemaining,
                            qtyOut = takeQty
                        ) ?: return@withReadyTransaction SaleConfirmationResultV9.InvalidBatchCostBalance
                        takes += LineTake(batch, takeQty, costOut)
                        balance.qtyRemaining -= takeQty
                        balance.costRemaining -= costOut
                        remaining -= takeQty
                    }
                    if (remaining != 0L) {
                        return@withReadyTransaction SaleConfirmationResultV9.InsufficientStock(
                            line.itemId, line.qty, line.qty - remaining
                        )
                    }

                    val revenueShares = allocateRevenue(line.lineTotal, line.qty, takes)
                    takes.forEachIndexed { index, take ->
                        val referenceCost = when (take.batch.source) {
                            BatchSource.PURCHASE -> {
                                val unitPrice = database.purchaseDao().unitPurchasePriceForBatch(take.batch.batchId)
                                    ?: return@withReadyTransaction SaleConfirmationResultV9.InvalidBatchCostBalance
                                multiplyExactNonNegative(unitPrice, take.qty)
                                    ?: return@withReadyTransaction SaleConfirmationResultV9.InvalidBatchCostBalance
                            }
                            BatchSource.OPENING -> take.cost
                            else -> return@withReadyTransaction SaleConfirmationResultV9.InvalidBatchCostBalance
                        }
                        val basicPurchasePriceFrozen = take.batch.basicPurchasePrice?.let { price ->
                            multiplyExactNonNegative(price, take.qty)
                                ?: return@withReadyTransaction SaleConfirmationResultV9.InvalidBatchCostBalance
                        }
                        planned += PlannedAllocation(
                            lineId = line.lineId, itemId = line.itemId, batch = take.batch,
                            qtyBase = take.qty, revenueFrozen = revenueShares[index],
                            costFrozen = take.cost, referenceCostFrozen = referenceCost,
                            basicPurchasePriceFrozen = basicPurchasePriceFrozen
                        )
                    }
                }

                planned.forEach { allocation ->
                    if (batchDao.deductIfAvailable(
                            allocation.batch.batchId, allocation.qtyBase, allocation.costFrozen
                        ) != 1
                    ) {
                        throw SaleConfirmationAbortV9(
                            SaleConfirmationResultV9.InsufficientStock(
                                allocation.itemId, allocation.qtyBase, 0L
                            )
                        )
                    }
                    val allocId = salesDao.insertAllocation(
                        SaleAllocationEntity(
                            lineId = allocation.lineId,
                            batchId = allocation.batch.batchId,
                            qtyBase = allocation.qtyBase,
                            revenueFrozen = allocation.revenueFrozen,
                            costFrozen = allocation.costFrozen,
                            referenceCostFrozen = allocation.referenceCostFrozen,
                            basicPurchasePriceFrozen = allocation.basicPurchasePriceFrozen
                        )
                    )
                    movementDao.insert(
                        StockMovementEntity(
                            movementDate = now,
                            type = MovementType.SALE,
                            batchId = allocation.batch.batchId,
                            itemId = allocation.itemId,
                            qtyDelta = -allocation.qtyBase,
                            costDelta = -allocation.costFrozen,
                            invoiceRef = invoice.displayNo,
                            saleId = invoice.saleId,
                            allocId = allocId
                        )
                    )
                }

                // The status transition is deliberately the final write in this transaction.
                if (salesDao.confirmPending(saleId, now) != 1) {
                    throw SaleConfirmationAbortV9(SaleConfirmationResultV9.AlreadyConfirmed)
                }
                SaleConfirmationResultV9.Confirmed(saleId, planned.size)
            }
        } catch (abort: SaleConfirmationAbortV9) {
            abort.result
        }
    }

    private fun validateInvoiceTotals(invoice: SalesInvoiceEntity, lines: List<SalesLineEntity>): Boolean {
        if (invoice.grossTotal < 0L || invoice.discountTotal < 0L || invoice.netTotal < 0L) return false
        var gross = BigInteger.ZERO
        var discount = BigInteger.ZERO
        var net = BigInteger.ZERO
        for (line in lines) {
            // Invoice totals are checked independently from line validity. A malformed
            // unit (for example STRIP in the box-only pilot) must be reported as InvalidSaleLine.
            gross = gross.add(BigInteger.valueOf(line.unitPrice).multiply(BigInteger.valueOf(line.qty)))
            discount = discount.add(BigInteger.valueOf(line.lineDiscount))
            net = net.add(BigInteger.valueOf(line.lineTotal))
        }
        return gross == BigInteger.valueOf(invoice.grossTotal) &&
            discount == BigInteger.valueOf(invoice.discountTotal) &&
            net == BigInteger.valueOf(invoice.netTotal)
    }

    private fun isValidLine(line: SalesLineEntity): Boolean {
        // Legacy schema columns are checked only as fixed compatibility values.
        // They never determine or convert the operational quantity: line.qty is boxes.
        if (line.qty <= 0L || line.baseQty != line.qty ||
            line.unitPrice < 0L || line.lineDiscount < 0L || line.lineTotal < 0L ||
            line.stripsPerBoxFrozen != 1 || line.unitType.name != "BOX"
        ) return false
        val gross = BigInteger.valueOf(line.unitPrice).multiply(BigInteger.valueOf(line.qty))
        val net = gross.subtract(BigInteger.valueOf(line.lineDiscount))
        return net.signum() >= 0 && net == BigInteger.valueOf(line.lineTotal)
    }

    private fun sumAvailable(
        batches: List<BatchEntity>,
        balances: Map<Long, VirtualBatchBalance>
    ): Long {
        val total = batches.fold(BigInteger.ZERO) { acc, batch ->
            val qty = balances[batch.batchId]?.qtyRemaining ?: batch.qtyRemaining
            acc.add(BigInteger.valueOf(qty.coerceAtLeast(0L)))
        }
        return total.min(BigInteger.valueOf(Long.MAX_VALUE)).longValueExact()
    }

    private fun multiplyExactNonNegative(a: Long, b: Long): Long? {
        if (a < 0L || b < 0L) return null
        val result = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b))
        return if (result > BigInteger.valueOf(Long.MAX_VALUE)) null else result.longValueExact()
    }

    /** Largest remainder; equal remainders retain FEFO allocation order. */
    private fun allocateRevenue(total: Long, totalQty: Long, takes: List<LineTake>): List<Long> {
        require(total >= 0L && totalQty > 0L && takes.isNotEmpty())
        data class Share(val index: Int, val floor: Long, val remainder: BigInteger)
        val denominator = BigInteger.valueOf(totalQty)
        val shares = takes.mapIndexed { index, take ->
            val division = BigInteger.valueOf(total)
                .multiply(BigInteger.valueOf(take.qty)).divideAndRemainder(denominator)
            Share(index, division[0].longValueExact(), division[1])
        }
        val result = shares.map { it.floor }.toMutableList()
        val assigned = result.fold(BigInteger.ZERO) { acc, value -> acc.add(BigInteger.valueOf(value)) }
        val remaining = BigInteger.valueOf(total).subtract(assigned).intValueExact()
        shares.sortedWith(compareByDescending<Share> { it.remainder }.thenBy { it.index })
            .take(remaining).forEach { result[it.index] = Math.addExact(result[it.index], 1L) }
        return result
    }

    private data class VirtualBatchBalance(var qtyRemaining: Long, var costRemaining: Long)
    private data class LineTake(val batch: BatchEntity, val qty: Long, val cost: Long)
    private data class PlannedAllocation(
        val lineId: Long,
        val itemId: Long,
        val batch: BatchEntity,
        val qtyBase: Long,
        val revenueFrozen: Long,
        val costFrozen: Long,
        val referenceCostFrozen: Long,
        val basicPurchasePriceFrozen: Long?
    )

    private class SaleConfirmationAbortV9(val result: SaleConfirmationResultV9) :
        RuntimeException(null, null, false, false)
}
