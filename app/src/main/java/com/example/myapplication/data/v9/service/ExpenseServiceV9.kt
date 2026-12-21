package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ExpenseEntity
import com.example.myapplication.data.v9.entity.RecordStatus

sealed interface ExpenseResultV9 {
    data class Saved(val expenseId: Long) : ExpenseResultV9
    data object NotFound : ExpenseResultV9
    data object InvalidCategory : ExpenseResultV9
    data object InvalidAmount : ExpenseResultV9
    data object InvalidDate : ExpenseResultV9
    data object Cancelled : ExpenseResultV9
    data object AlreadyCancelled : ExpenseResultV9
}

class ExpenseServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun add(
        amount: Long,
        category: String,
        description: String? = null,
        expenseDate: Long = clock.nowMillis()
    ): ExpenseResultV9 = database.withTransaction {
        val cleanCategory = category.trim()
        if (cleanCategory.isEmpty()) return@withTransaction ExpenseResultV9.InvalidCategory
        if (amount <= 0L) return@withTransaction ExpenseResultV9.InvalidAmount
        if (expenseDate < 0L) return@withTransaction ExpenseResultV9.InvalidDate
        val id = database.expenseDao().insert(
            ExpenseEntity(
                expenseDate = expenseDate,
                category = cleanCategory,
                description = description?.trim()?.takeIf { it.isNotEmpty() },
                amount = amount,
                status = RecordStatus.ACTIVE
            )
        )
        ExpenseResultV9.Saved(id)
    }

    suspend fun cancel(expenseId: Long): ExpenseResultV9 = database.withTransaction {
        when (database.expenseDao().cancelActive(expenseId)) {
            1 -> ExpenseResultV9.Cancelled
            else -> ExpenseResultV9.AlreadyCancelled
        }
    }
}
