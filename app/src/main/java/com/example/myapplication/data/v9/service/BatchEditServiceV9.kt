package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.domain.BatchCostAllocatorV9
import com.example.myapplication.data.v9.entity.ItemChangeEntity
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.StockMovementEntity

sealed interface BatchEditResultV9 {
    data class Saved(val movementId: Long?) : BatchEditResultV9
    data object BatchNotFound : BatchEditResultV9
    data object ItemNotFound : BatchEditResultV9
    data object ExpiryRequired : BatchEditResultV9
    data object InvalidUnitCost : BatchEditResultV9
    data object InvalidBasicPurchasePrice : BatchEditResultV9
    data object InvalidSalePrice : BatchEditResultV9
    data object InvalidQuantity : BatchEditResultV9
    data object InvalidBalance : BatchEditResultV9
    data object InvalidClock : BatchEditResultV9
    data object StaleBatch : BatchEditResultV9
}

class BatchEditServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun update(
        batchId: Long,
        expiryDate: Long?,
        unitCost: Long,
        salePrice: Long?,
        qtyRemaining: Long,
        basicPurchasePrice: Long?
    ): BatchEditResultV9 = database.withReadyTransaction {
        if (unitCost < 0L) return@withReadyTransaction BatchEditResultV9.InvalidUnitCost
        if (basicPurchasePrice != null && basicPurchasePrice < 0L) {
            return@withReadyTransaction BatchEditResultV9.InvalidBasicPurchasePrice
        }
        if (salePrice != null && salePrice <= 0L) return@withReadyTransaction BatchEditResultV9.InvalidSalePrice
        if (qtyRemaining < 0L) return@withReadyTransaction BatchEditResultV9.InvalidQuantity

        val batch = database.batchDao().getById(batchId)
            ?: return@withReadyTransaction BatchEditResultV9.BatchNotFound
        val item = database.itemDao().getById(batch.itemId)
            ?: return@withReadyTransaction BatchEditResultV9.ItemNotFound
        if (item.requiresExpiry && expiryDate == null) {
            return@withReadyTransaction BatchEditResultV9.ExpiryRequired
        }

        val now = clock.nowMillis()
        if (now < 0L) return@withReadyTransaction BatchEditResultV9.InvalidClock

        val qtyDelta = try {
            Math.subtractExact(qtyRemaining, batch.qtyRemaining)
        } catch (_: ArithmeticException) {
            return@withReadyTransaction BatchEditResultV9.InvalidQuantity
        }
        val costDelta = when {
            qtyDelta == 0L -> 0L
            qtyDelta < 0L -> {
                val costOut = BatchCostAllocatorV9.allocate(
                    costRemaining = batch.costRemaining,
                    qtyRemaining = batch.qtyRemaining,
                    qtyOut = -qtyDelta
                ) ?: return@withReadyTransaction BatchEditResultV9.InvalidBalance
                -costOut
            }
            else -> try {
                Math.multiplyExact(qtyDelta, unitCost)
            } catch (_: ArithmeticException) {
                return@withReadyTransaction BatchEditResultV9.InvalidBalance
            }
        }
        val newCostRemaining = try {
            Math.addExact(batch.costRemaining, costDelta)
        } catch (_: ArithmeticException) {
            return@withReadyTransaction BatchEditResultV9.InvalidBalance
        }
        if (newCostRemaining < 0L || (qtyRemaining == 0L && newCostRemaining != 0L)) {
            return@withReadyTransaction BatchEditResultV9.InvalidBalance
        }

        val changed = batch.expiryDate != expiryDate ||
            batch.unitCost != unitCost || batch.salePrice != salePrice ||
            batch.qtyRemaining != qtyRemaining ||
            batch.basicPurchasePrice != basicPurchasePrice
        if (!changed) return@withReadyTransaction BatchEditResultV9.Saved(null)

        if (database.batchDao().updateForManualEdit(
                batchId = batchId,
                oldQtyRemaining = batch.qtyRemaining,
                oldCostRemaining = batch.costRemaining,
                oldBasicPurchasePrice = batch.basicPurchasePrice,
                newQtyRemaining = qtyRemaining,
                newCostRemaining = newCostRemaining,
                newUnitCost = unitCost,
                newSalePrice = salePrice,
                newExpiryDate = expiryDate,
                newBasicPurchasePrice = basicPurchasePrice
            ) != 1
        ) return@withReadyTransaction BatchEditResultV9.StaleBatch

        val movementId = if (qtyDelta != 0L) {
            database.stockMovementDao().insert(
                StockMovementEntity(
                    movementDate = now,
                    type = MovementType.BATCH_ADJUSTMENT,
                    batchId = batchId,
                    itemId = batch.itemId,
                    qtyDelta = qtyDelta,
                    costDelta = costDelta,
                    reason = "MANUAL_BATCH_EDIT",
                    note = "الكمية المتبقية: ${batch.qtyRemaining} ← $qtyRemaining"
                )
            )
        } else null

        suspend fun audit(field: String, oldValue: Any?, newValue: Any?) {
            if (oldValue == newValue) return
            database.itemDao().insertChange(
                ItemChangeEntity(
                    itemId = batch.itemId,
                    changedAt = now,
                    fieldName = "batch.$field",
                    oldValue = oldValue?.toString(),
                    newValue = newValue?.toString(),
                    reason = "batchId=$batchId"
                )
            )
        }
        audit("expiryDate", batch.expiryDate, expiryDate)
        audit("unitCost", batch.unitCost, unitCost)
        audit("salePrice", batch.salePrice, salePrice)
        audit("qtyRemaining", batch.qtyRemaining, qtyRemaining)
        audit("basicPurchasePrice", batch.basicPurchasePrice, basicPurchasePrice)

        BatchEditResultV9.Saved(movementId)
    }
}
