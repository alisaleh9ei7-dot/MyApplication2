package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Query
import com.example.myapplication.data.v9.entity.BatchEntity

@Dao
interface BatchDaoV9 {
    @Query("SELECT * FROM batches WHERE batchId = :batchId LIMIT 1")
    suspend fun getById(batchId: Long): BatchEntity?

    @Query("""SELECT * FROM batches WHERE itemId = :itemId AND isSellable = 1 AND qtyRemaining > 0
        AND (expiryDate IS NULL OR expiryDate >= :todayEpochDay)
        ORDER BY (expiryDate IS NULL) ASC, expiryDate ASC, receivedAt ASC, batchId ASC""")
    suspend fun sellableFefo(itemId: Long, todayEpochDay: Long): List<BatchEntity>

    @Query("""UPDATE batches SET qtyRemaining = qtyRemaining - :qty,
        costRemaining = costRemaining - :costOut
        WHERE batchId = :batchId AND :qty > 0 AND :costOut >= 0
        AND qtyRemaining >= :qty AND costRemaining >= :costOut""")
    suspend fun deductIfAvailable(batchId: Long, qty: Long, costOut: Long): Int

    /** The service must reject cancellation if the sale predates a confirmed correction. */
    @Query("""UPDATE batches SET qtyRemaining = qtyRemaining + :qty,
        costRemaining = costRemaining + :costBack
        WHERE batchId = :batchId AND :qty > 0 AND :costBack >= 0
        AND qtyRemaining <= qtyReceived - :qty
        AND qtyRemaining <= 9223372036854775807 - :qty
        AND costRemaining <= 9223372036854775807 - :costBack""")
    suspend fun restoreSale(batchId: Long, qty: Long, costBack: Long): Int
}
