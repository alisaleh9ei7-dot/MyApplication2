package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.domain.BatchCostAllocatorV9
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.StockMovementEntity
import java.time.Instant

enum class StockOutReasonV9 { EXPIRED, DAMAGED, ENTRY_ERROR }

sealed interface StockOutResultV9 {
    data class Recorded(val movementId: Long, val costOut: Long) : StockOutResultV9
    data object BatchNotFound : StockOutResultV9
    data object InvalidQuantity : StockOutResultV9
    data object ExpiryNotConfirmed : StockOutResultV9
    data object InsufficientStock : StockOutResultV9
    data object InvalidBatchBalance : StockOutResultV9
    data object InvalidClock : StockOutResultV9
}

class StockOutServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun record(
        batchId: Long,
        qtyBoxes: Long,
        reason: StockOutReasonV9,
        note: String? = null
    ): StockOutResultV9 = database.withReadyTransaction {
        if (qtyBoxes <= 0L) return@withReadyTransaction StockOutResultV9.InvalidQuantity
        val batch = database.batchDao().getById(batchId)
            ?: return@withReadyTransaction StockOutResultV9.BatchNotFound
        if (batch.qtyRemaining <= 0L || batch.costRemaining < 0L ||
            batch.unitCost < 0L || qtyBoxes > batch.qtyRemaining
        ) return@withReadyTransaction StockOutResultV9.InsufficientStock

        val now = clock.nowMillis()
        if (now < 0L) return@withReadyTransaction StockOutResultV9.InvalidClock
        if (reason == StockOutReasonV9.EXPIRED) {
            val expiry = batch.expiryDate ?: return@withReadyTransaction StockOutResultV9.ExpiryNotConfirmed
            val today = Instant.ofEpochMilli(now).atZone(clock.timeZone().toZoneId()).toLocalDate().toEpochDay()
            if (expiry >= today) return@withReadyTransaction StockOutResultV9.ExpiryNotConfirmed
        }

        val costOut = BatchCostAllocatorV9.allocate(
            costRemaining = batch.costRemaining,
            qtyRemaining = batch.qtyRemaining,
            qtyOut = qtyBoxes
        ) ?: return@withReadyTransaction StockOutResultV9.InvalidBatchBalance

        if (database.batchDao().deductIfAvailable(batchId, qtyBoxes, costOut) != 1) {
            return@withReadyTransaction StockOutResultV9.InsufficientStock
        }
        val movementId = database.stockMovementDao().insert(
            StockMovementEntity(
                movementDate = now,
                type = MovementType.STOCK_OUT,
                batchId = batchId,
                itemId = batch.itemId,
                qtyDelta = -qtyBoxes,
                costDelta = -costOut,
                reason = reason.name,
                note = note?.trim()?.takeIf { it.isNotEmpty() }
            )
        )
        StockOutResultV9.Recorded(movementId, costOut)
    }
}
