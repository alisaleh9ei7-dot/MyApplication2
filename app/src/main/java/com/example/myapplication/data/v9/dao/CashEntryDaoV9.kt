package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.myapplication.data.v9.entity.CashEntryEntity

@Dao
interface CashEntryDaoV9 {
    @Insert
    suspend fun insert(entry: CashEntryEntity): Long

    @Query("SELECT entryId FROM cash_entries WHERE expenseId = :expenseId LIMIT 1")
    suspend fun findEntryIdForExpense(expenseId: Long): Long?

    @Query("UPDATE cash_entries SET status = 'CANCELLED' WHERE expenseId = :expenseId AND status = 'ACTIVE'")
    suspend fun cancelActiveForExpense(expenseId: Long): Int
}
