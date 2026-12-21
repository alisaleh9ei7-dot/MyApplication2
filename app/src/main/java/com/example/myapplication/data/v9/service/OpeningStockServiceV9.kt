package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.domain.BatchCostAllocatorV9
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.StockMovementEntity
import java.math.BigInteger
import java.time.Instant

sealed interface OpeningStockResultV9 {
    data class Added(val batchId: Long, val movementId: Long) : OpeningStockResultV9
    data object ItemNotFound : OpeningStockResultV9
    data object ItemInactive : OpeningStockResultV9
    data object InvalidQuantity : OpeningStockResultV9
    data object InvalidCost : OpeningStockResultV9
    data object ExpiryRequired : OpeningStockResultV9
    data object InvalidExpiry : OpeningStockResultV9
    data object InvalidClock : OpeningStockResultV9
}

class OpeningStockServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun addOpeningStock(
        itemId: Long,
        qtyBoxes: Long,
        remainingCost: Long,
        expiryDate: Long? = null,
        note: String? = null
    ): OpeningStockResultV9 = database.withTransaction {
        val item = database.itemDao().getById(itemId)
            ?: return@withTransaction OpeningStockResultV9.ItemNotFound
        if (!item.isActive) return@withTransaction OpeningStockResultV9.ItemInactive
        if (qtyBoxes <= 0L) return@withTransaction OpeningStockResultV9.InvalidQuantity
        if (remainingCost < 0L) return@withTransaction OpeningStockResultV9.InvalidCost
        if (item.requiresExpiry && expiryDate == null) {
            return@withTransaction OpeningStockResultV9.ExpiryRequired
        }

        val now = clock.nowMillis()
        if (now < 0L) return@withTransaction OpeningStockResultV9.InvalidClock
        val today = Instant.ofEpochMilli(now).atZone(clock.timeZone().toZoneId()).toLocalDate().toEpochDay()
        if (expiryDate != null && expiryDate < today) {
            return@withTransaction OpeningStockResultV9.InvalidExpiry
        }

        val displayUnitCost = BigInteger.valueOf(remainingCost)
            .divide(BigInteger.valueOf(qtyBoxes))
            .longValueExact()
        val batchId = database.batchDao().insert(
            BatchEntity(
                itemId = itemId,
                baseUnitsPerBox = 1L,
                source = BatchSource.OPENING,
                qtyReceived = qtyBoxes,
                qtyRemaining = qtyBoxes,
                costRemaining = remainingCost,
                unitCost = displayUnitCost,
                costIsEstimated = false,
                salePrice = item.boxSalePrice,
                expiryDate = expiryDate,
                receivedAt = now,
                isSellable = true
            )
        )
        val movementId = database.stockMovementDao().insert(
            StockMovementEntity(
                movementDate = now,
                type = MovementType.OPENING,
                batchId = batchId,
                itemId = itemId,
                qtyDelta = qtyBoxes,
                costDelta = remainingCost,
                reason = "OPENING",
                note = note?.trim()?.takeIf { it.isNotEmpty() }
            )
        )
        OpeningStockResultV9.Added(batchId, movementId)
    }
}
