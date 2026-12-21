package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.myapplication.data.v9.entity.ExpenseEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ExpenseDaoV9 {
    @Insert
    suspend fun insert(expense: ExpenseEntity): Long

    @Query("SELECT * FROM expenses ORDER BY expenseDate DESC, expenseId DESC")
    fun observeAll(): Flow<List<ExpenseEntity>>

    @Query("UPDATE expenses SET status = 'CANCELLED' WHERE expenseId = :expenseId AND status = 'ACTIVE'")
    suspend fun cancelActive(expenseId: Long): Int
}
