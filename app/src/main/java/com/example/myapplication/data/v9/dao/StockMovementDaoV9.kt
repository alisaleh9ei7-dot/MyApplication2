package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.myapplication.data.v9.entity.StockMovementEntity
import com.example.myapplication.data.v9.entity.MovementType
import kotlinx.coroutines.flow.Flow

/** Read model for the inventory movement history. */
data class StockMovementHistoryRowV9(
    val movementId: Long,
    val movementDate: Long,
    val type: MovementType,
    val itemId: Long,
    val itemName: String,
    val qtyDelta: Long,
    val reason: String?,
    val note: String?
)

/** Append/read-only DAO surface: deliberately no UPDATE or DELETE methods. */
@Dao
interface StockMovementDaoV9 {
    @Insert
    suspend fun insert(movement: StockMovementEntity): Long

    @Query("""
        SELECT sm.movementId, sm.movementDate, sm.type, sm.itemId,
               i.tradeName AS itemName, sm.qtyDelta, sm.reason, sm.note
        FROM stock_movements sm
        INNER JOIN items i ON i.itemId = sm.itemId
        ORDER BY sm.movementDate DESC, sm.movementId DESC
    """)
    fun observeHistory(): Flow<List<StockMovementHistoryRowV9>>

    @Query("SELECT * FROM stock_movements WHERE batchId = :batchId ORDER BY movementId")
    suspend fun forBatch(batchId: Long): List<StockMovementEntity>

    @Query("SELECT * FROM stock_movements WHERE saleId = :saleId ORDER BY movementId")
    suspend fun forSaleId(saleId: Long): List<StockMovementEntity>

    @Query("SELECT * FROM stock_movements WHERE movementId = :movementId LIMIT 1")
    suspend fun getById(movementId: Long): StockMovementEntity?

    @Query("SELECT COALESCE(MAX(movementId), 0) FROM stock_movements")
    suspend fun maxMovementId(): Long

    /** True when a confirmed purchase correction's ledgerMark includes this sale movement. */
    @Query("""SELECT EXISTS(
        SELECT 1 FROM purchase_correction_lines pcl
        INNER JOIN purchase_corrections pc ON pc.correctionId = pcl.correctionId
        WHERE pcl.batchId = :batchId AND pc.status = 'CONFIRMED'
        AND :saleMovementId <= pc.ledgerMark
    )""")
    suspend fun isSaleBlockedByPurchaseCorrection(batchId: Long, saleMovementId: Long): Boolean
}
