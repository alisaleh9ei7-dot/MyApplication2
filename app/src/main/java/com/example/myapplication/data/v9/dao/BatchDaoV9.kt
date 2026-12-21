package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import com.example.myapplication.data.v9.entity.BatchEntity

data class InventoryStockRowV9(
    val itemId: Long,
    val tradeName: String,
    val strength: String,
    val company: String,
    val location: String?,
    val reorderLevel: Long,
    val qtyRemaining: Long,
    val earliestExpiryDate: Long?,
    val batchCount: Int
)

@Dao
interface BatchDaoV9 {
    @Insert
    suspend fun insert(batch: BatchEntity): Long

    @Query("SELECT * FROM batches WHERE qtyRemaining > 0 ORDER BY receivedAt DESC, batchId DESC")
    fun observeRemainingBatches(): Flow<List<BatchEntity>>

    @Query("""
        SELECT i.itemId AS itemId, i.tradeName AS tradeName, i.strength AS strength,
            i.company AS company, i.location AS location, i.reorderLevel AS reorderLevel,
            COALESCE(SUM(CASE WHEN b.qtyRemaining > 0 THEN b.qtyRemaining ELSE 0 END), 0) AS qtyRemaining,
            MIN(CASE WHEN b.qtyRemaining > 0 THEN b.expiryDate ELSE NULL END) AS earliestExpiryDate,
            COUNT(CASE WHEN b.qtyRemaining > 0 THEN 1 ELSE NULL END) AS batchCount
        FROM items i
        LEFT JOIN batches b ON b.itemId = i.itemId
        WHERE i.isActive = 1 OR EXISTS (SELECT 1 FROM batches bx WHERE bx.itemId = i.itemId AND bx.qtyRemaining > 0)
        GROUP BY i.itemId, i.tradeName, i.strength, i.company, i.location, i.reorderLevel
        ORDER BY i.tradeName COLLATE NOCASE, i.itemId
    """)
    fun observeInventory(): Flow<List<InventoryStockRowV9>>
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
