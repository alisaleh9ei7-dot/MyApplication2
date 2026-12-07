package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Query
import com.example.myapplication.data.v9.entity.ItemEntity

@Dao
interface ItemDaoV9 {
    @Query("SELECT * FROM items WHERE itemId = :itemId LIMIT 1")
    suspend fun getById(itemId: Long): ItemEntity?
}
