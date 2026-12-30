package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.entity.CashEntryEntity
import com.example.myapplication.data.v9.entity.CashEntryType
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
    ): ExpenseResultV9 = database.withReadyTransaction {
        val cleanCategory = category.trim()
        if (cleanCategory.isEmpty()) return@withReadyTransaction ExpenseResultV9.InvalidCategory
        if (amount <= 0L) return@withReadyTransaction ExpenseResultV9.InvalidAmount
        if (expenseDate < 0L) return@withReadyTransaction ExpenseResultV9.InvalidDate

        val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
        val expenseId = database.expenseDao().insert(
            ExpenseEntity(
                expenseDate = expenseDate,
                category = cleanCategory,
                description = cleanDescription,
                amount = amount,
                status = RecordStatus.ACTIVE
            )
        )
        database.cashEntryDao().insert(
            CashEntryEntity(
                entryDate = expenseDate,
                type = CashEntryType.CASH_OUT,
                amount = amount,
                note = buildString {
                    append(cleanCategory)
                    cleanDescription?.let { append(": ").append(it) }
                },
                status = RecordStatus.ACTIVE,
                expenseId = expenseId
            )
        )
        ExpenseResultV9.Saved(expenseId)
    }

    suspend fun cancel(expenseId: Long): ExpenseResultV9 = database.withReadyTransaction {
        val linkedCashEntryId = database.cashEntryDao().findEntryIdForExpense(expenseId)
        val changed = database.expenseDao().cancelActive(expenseId)
        if (changed != 1) return@withReadyTransaction ExpenseResultV9.AlreadyCancelled

        // Legacy expenses have no linked cash entry and remain cancellable on their own.
        if (linkedCashEntryId != null) {
            val cashChanged = database.cashEntryDao().cancelActiveForExpense(expenseId)
            check(cashChanged == 1) {
                "Linked cash entry $linkedCashEntryId was not active while its expense was active"
            }
        }
        ExpenseResultV9.Cancelled
    }
}
