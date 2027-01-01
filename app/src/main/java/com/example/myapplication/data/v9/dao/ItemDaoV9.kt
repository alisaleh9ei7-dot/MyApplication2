package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.ItemChangeEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDaoV9 {
    @Insert
    suspend fun insertChange(change: ItemChangeEntity): Long

    @Insert
    suspend fun insert(item: ItemEntity): Long

    @Query(
        """UPDATE items SET tradeName = :tradeName, activeIngredient = :activeIngredient,
           strength = :strength, dosageForm = :dosageForm, company = :company,
           category = :category, location = :location, barcode = :barcode,
           requiresPrescription = :requiresPrescription, boxSalePrice = :boxSalePrice,
           reorderLevel = :reorderLevel, requiresExpiry = :requiresExpiry
           WHERE itemId = :itemId"""
    )
    suspend fun updateCatalog(
        itemId: Long,
        tradeName: String,
        activeIngredient: String,
        strength: String,
        dosageForm: String,
        company: String,
        category: String,
        location: String?,
        barcode: String?,
        requiresPrescription: Boolean,
        boxSalePrice: Long?,
        reorderLevel: Long,
        requiresExpiry: Boolean
    ): Int

    @Query("UPDATE items SET boxSalePrice = :boxSalePrice WHERE itemId = :itemId")
    suspend fun updateBoxSalePrice(itemId: Long, boxSalePrice: Long?): Int

    @Query("SELECT * FROM items WHERE itemId = :itemId LIMIT 1")
    suspend fun getById(itemId: Long): ItemEntity?

    @Query("SELECT * FROM items WHERE barcode = :barcode AND isActive = 1 LIMIT 1")
    suspend fun getActiveByBarcode(barcode: String): ItemEntity?

    @Query("SELECT * FROM items ORDER BY isActive DESC, tradeName COLLATE NOCASE, itemId")
    fun observeAll(): Flow<List<ItemEntity>>

    @Query(
        """SELECT * FROM items
           WHERE (:includeInactive = 1 OR isActive = 1)
             AND (tradeName LIKE '%' || :query || '%'
               OR activeIngredient LIKE '%' || :query || '%'
               OR strength LIKE '%' || :query || '%'
               OR dosageForm LIKE '%' || :query || '%'
               OR company LIKE '%' || :query || '%'
               OR barcode LIKE '%' || :query || '%')
           ORDER BY isActive DESC, tradeName COLLATE NOCASE, itemId
           LIMIT :limit"""
    )
    suspend fun search(query: String, includeInactive: Boolean, limit: Int): List<ItemEntity>

    @Query(
        """SELECT EXISTS(SELECT 1 FROM items
           WHERE tradeName = :tradeName AND activeIngredient = :activeIngredient
             AND strength = :strength AND dosageForm = :dosageForm
             AND company = :company AND itemId != :exceptItemId)"""
    )
    suspend fun hasDuplicateNaturalKey(
        tradeName: String,
        activeIngredient: String,
        strength: String,
        dosageForm: String,
        company: String,
        exceptItemId: Long
    ): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM items WHERE barcode = :barcode AND itemId != :exceptItemId)")
    suspend fun hasDuplicateBarcode(barcode: String, exceptItemId: Long): Boolean

    @Query("UPDATE items SET isActive = :active WHERE itemId = :itemId")
    suspend fun setActive(itemId: Long, active: Boolean): Int
}
