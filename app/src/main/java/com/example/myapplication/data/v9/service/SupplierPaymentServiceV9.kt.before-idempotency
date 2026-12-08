package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.domain.SupplierBalanceCalculatorV9
import com.example.myapplication.data.v9.domain.SupplierBalanceV9
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.SupplierEntryEntity
import com.example.myapplication.data.v9.entity.SupplierEntryType
import java.math.BigInteger

sealed interface SupplierPaymentResultV9 {
    data class Recorded(val entryId: Long, val balanceAfter: SupplierBalanceV9) : SupplierPaymentResultV9
    data class Cancelled(val entryId: Long, val balanceAfter: SupplierBalanceV9) : SupplierPaymentResultV9
    data class Balance(val value: SupplierBalanceV9) : SupplierPaymentResultV9
    data object SupplierNotFound : SupplierPaymentResultV9
    data object EntryNotFound : SupplierPaymentResultV9
    data object NotActivePayment : SupplierPaymentResultV9
    data object InvalidAmount : SupplierPaymentResultV9
    data object InvalidDate : SupplierPaymentResultV9
    data object InvalidReason : SupplierPaymentResultV9
    data object ArithmeticOverflow : SupplierPaymentResultV9
}

/**
 * V1 supplier account posting:
 * balance = opening + confirmed purchases + confirmed correction deltas - active payments.
 * Payments are account-level and may be partial, full, zero, or exceed the current debt.
 * An inactive supplier may still receive a payment against an old balance.
 */
class SupplierPaymentServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun getBalance(supplierId: Long): SupplierPaymentResultV9 =
        database.withTransaction {
            if (database.supplierDao().getSupplier(supplierId) == null) {
                return@withTransaction SupplierPaymentResultV9.SupplierNotFound
            }
            val balance = readBalance(supplierId)
                ?: return@withTransaction SupplierPaymentResultV9.ArithmeticOverflow
            SupplierPaymentResultV9.Balance(balance)
        }

    suspend fun recordPayment(
        supplierId: Long,
        amount: Long,
        entryDate: Long,
        reference: String? = null,
        note: String? = null
    ): SupplierPaymentResultV9 = database.withTransaction {
        val dao = database.supplierDao()
        if (dao.getSupplier(supplierId) == null) {
            return@withTransaction SupplierPaymentResultV9.SupplierNotFound
        }
        if (amount < 0L) return@withTransaction SupplierPaymentResultV9.InvalidAmount
        if (entryDate < 0L) return@withTransaction SupplierPaymentResultV9.InvalidDate

        val before = readBalance(supplierId)
            ?: return@withTransaction SupplierPaymentResultV9.ArithmeticOverflow
        val afterBalance = BigInteger.valueOf(before.balance)
            .subtract(BigInteger.valueOf(amount))
        val afterPayments = BigInteger.valueOf(before.activePayments)
            .add(BigInteger.valueOf(amount))
        val after = try {
            before.copy(
                activePayments = afterPayments.longValueExact(),
                balance = afterBalance.longValueExact()
            )
        } catch (_: ArithmeticException) {
            return@withTransaction SupplierPaymentResultV9.ArithmeticOverflow
        }

        val entryId = dao.insertEntry(
            SupplierEntryEntity(
                supplierId = supplierId,
                type = SupplierEntryType.PAYMENT,
                amount = amount,
                entryDate = entryDate,
                status = RecordStatus.ACTIVE,
                reference = reference?.trim()?.takeIf { it.isNotEmpty() },
                note = note?.trim()?.takeIf { it.isNotEmpty() }
            )
        )
        SupplierPaymentResultV9.Recorded(entryId, after)
    }

    suspend fun cancelPayment(
        entryId: Long,
        reason: String,
        cancelledAt: Long = clock.nowMillis()
    ): SupplierPaymentResultV9 = database.withTransaction {
        val dao = database.supplierDao()
        val entry = dao.getEntry(entryId)
            ?: return@withTransaction SupplierPaymentResultV9.EntryNotFound
        if (entry.type != SupplierEntryType.PAYMENT || entry.status != RecordStatus.ACTIVE ||
            entry.cancelReason != null || entry.cancelledAt != null
        ) return@withTransaction SupplierPaymentResultV9.NotActivePayment

        val cleanReason = reason.trim()
        if (cleanReason.isEmpty()) return@withTransaction SupplierPaymentResultV9.InvalidReason
        if (cancelledAt < 0L) return@withTransaction SupplierPaymentResultV9.InvalidDate

        val before = readBalance(entry.supplierId)
            ?: return@withTransaction SupplierPaymentResultV9.ArithmeticOverflow
        val afterBalance = BigInteger.valueOf(before.balance)
            .add(BigInteger.valueOf(entry.amount))
        val afterPayments = BigInteger.valueOf(before.activePayments)
            .subtract(BigInteger.valueOf(entry.amount))
        val after = try {
            before.copy(
                activePayments = afterPayments.longValueExact(),
                balance = afterBalance.longValueExact()
            )
        } catch (_: ArithmeticException) {
            return@withTransaction SupplierPaymentResultV9.ArithmeticOverflow
        }

        if (dao.cancelActivePayment(entryId, cleanReason, cancelledAt) != 1) {
            return@withTransaction SupplierPaymentResultV9.NotActivePayment
        }
        SupplierPaymentResultV9.Cancelled(entryId, after)
    }

    private suspend fun readBalance(supplierId: Long): SupplierBalanceV9? {
        val dao = database.supplierDao()
        return try {
            SupplierBalanceCalculatorV9.calculate(
                openingAmounts = dao.activeOpeningAmounts(supplierId),
                confirmedPurchaseTotals = dao.confirmedPurchaseTotals(supplierId),
                confirmedCorrectionDeltas = dao.confirmedCorrectionDeltas(supplierId),
                activePaymentAmounts = dao.activePaymentAmounts(supplierId)
            )
        } catch (_: ArithmeticException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
