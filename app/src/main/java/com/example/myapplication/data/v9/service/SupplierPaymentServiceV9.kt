package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.domain.SupplierBalanceCalculatorV9
import com.example.myapplication.data.v9.domain.SupplierBalanceV9
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.SupplierEntryEntity
import com.example.myapplication.data.v9.entity.SupplierEntryType
import java.math.BigInteger
import java.util.UUID
import java.util.Locale

sealed interface SupplierPaymentResultV9 {
    data class Recorded(val entryId: Long, val balanceAfter: SupplierBalanceV9) : SupplierPaymentResultV9
    data class AlreadyProcessed(
        val entryId: Long,
        val status: RecordStatus,
        val currentBalance: SupplierBalanceV9
    ) : SupplierPaymentResultV9
    data class Cancelled(val entryId: Long, val balanceAfter: SupplierBalanceV9) : SupplierPaymentResultV9
    data class Balance(val value: SupplierBalanceV9) : SupplierPaymentResultV9
    data object SupplierNotFound : SupplierPaymentResultV9
    data object EntryNotFound : SupplierPaymentResultV9
    data object NotActivePayment : SupplierPaymentResultV9
    data object InvalidAmount : SupplierPaymentResultV9
    data object InvalidDate : SupplierPaymentResultV9
    data object InvalidReason : SupplierPaymentResultV9
    data object InvalidRequestUuid : SupplierPaymentResultV9
    data object RequestKeyConflict : SupplierPaymentResultV9
    data object ArithmeticOverflow : SupplierPaymentResultV9
}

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

    /**
     * requestUuid must be generated once by the caller when starting a payment attempt
     * and reused unchanged for every retry of that attempt.
     */
    suspend fun recordPayment(
        supplierId: Long,
        requestUuid: String,
        amount: Long,
        entryDate: Long,
        reference: String? = null,
        note: String? = null
    ): SupplierPaymentResultV9 = database.withReadyTransaction {
        val dao = database.supplierDao()
        if (dao.getSupplier(supplierId) == null) {
            return@withReadyTransaction SupplierPaymentResultV9.SupplierNotFound
        }
        if (amount < 0L) return@withReadyTransaction SupplierPaymentResultV9.InvalidAmount
        if (entryDate < 0L) return@withReadyTransaction SupplierPaymentResultV9.InvalidDate

        val cleanUuid = requestUuid.trim().lowercase(Locale.ROOT)
        if (!isCanonicalUuid(cleanUuid)) return@withReadyTransaction SupplierPaymentResultV9.InvalidRequestUuid
        val cleanReference = reference?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }

        val existing = dao.getEntryByRequestUuid(cleanUuid)
        if (existing != null) {
            return@withReadyTransaction resolveExisting(
                existing, supplierId, amount, entryDate, cleanReference, cleanNote
            )
        }

        val before = readBalance(supplierId)
            ?: return@withReadyTransaction SupplierPaymentResultV9.ArithmeticOverflow
        val afterBalance = BigInteger.valueOf(before.balance).subtract(BigInteger.valueOf(amount))
        val afterPayments = BigInteger.valueOf(before.activePayments).add(BigInteger.valueOf(amount))
        val after = try {
            before.copy(
                activePayments = afterPayments.longValueExact(),
                balance = afterBalance.longValueExact()
            )
        } catch (_: ArithmeticException) {
            return@withReadyTransaction SupplierPaymentResultV9.ArithmeticOverflow
        }

        val entryId = dao.insertEntry(
            SupplierEntryEntity(
                supplierId = supplierId,
                type = SupplierEntryType.PAYMENT,
                amount = amount,
                entryDate = entryDate,
                status = RecordStatus.ACTIVE,
                reference = cleanReference,
                note = cleanNote,
                requestUuid = cleanUuid
            )
        )
        if (entryId == -1L) {
            val raced = dao.getEntryByRequestUuid(cleanUuid)
                ?: return@withReadyTransaction SupplierPaymentResultV9.ArithmeticOverflow
            return@withReadyTransaction resolveExisting(
                raced, supplierId, amount, entryDate, cleanReference, cleanNote
            )
        }
        SupplierPaymentResultV9.Recorded(entryId, after)
    }

    private suspend fun resolveExisting(
        existing: SupplierEntryEntity,
        supplierId: Long,
        amount: Long,
        entryDate: Long,
        reference: String?,
        note: String?
    ): SupplierPaymentResultV9 {
        val samePayload = existing.type == SupplierEntryType.PAYMENT &&
            existing.supplierId == supplierId &&
            existing.amount == amount &&
            existing.entryDate == entryDate &&
            existing.reference == reference &&
            existing.note == note
        if (!samePayload) return SupplierPaymentResultV9.RequestKeyConflict
        val balance = readBalance(supplierId)
            ?: return SupplierPaymentResultV9.ArithmeticOverflow
        return SupplierPaymentResultV9.AlreadyProcessed(existing.entryId, existing.status, balance)
    }

    suspend fun cancelPayment(
        entryId: Long,
        reason: String,
        cancelledAt: Long = clock.nowMillis()
    ): SupplierPaymentResultV9 = database.withReadyTransaction {
        val dao = database.supplierDao()
        val entry = dao.getEntry(entryId)
            ?: return@withReadyTransaction SupplierPaymentResultV9.EntryNotFound
        if (entry.type != SupplierEntryType.PAYMENT || entry.status != RecordStatus.ACTIVE ||
            entry.cancelReason != null || entry.cancelledAt != null
        ) return@withReadyTransaction SupplierPaymentResultV9.NotActivePayment

        val cleanReason = reason.trim()
        if (cleanReason.isEmpty()) return@withReadyTransaction SupplierPaymentResultV9.InvalidReason
        if (cancelledAt < 0L) return@withReadyTransaction SupplierPaymentResultV9.InvalidDate

        val before = readBalance(entry.supplierId)
            ?: return@withReadyTransaction SupplierPaymentResultV9.ArithmeticOverflow
        val afterBalance = BigInteger.valueOf(before.balance).add(BigInteger.valueOf(entry.amount))
        val afterPayments = BigInteger.valueOf(before.activePayments).subtract(BigInteger.valueOf(entry.amount))
        val after = try {
            before.copy(
                activePayments = afterPayments.longValueExact(),
                balance = afterBalance.longValueExact()
            )
        } catch (_: ArithmeticException) {
            return@withReadyTransaction SupplierPaymentResultV9.ArithmeticOverflow
        }

        if (dao.cancelActivePayment(entryId, cleanReason, cancelledAt) != 1) {
            return@withReadyTransaction SupplierPaymentResultV9.NotActivePayment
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

    private fun isCanonicalUuid(value: String): Boolean {
        if (value.isBlank()) return false
        return try {
            UUID.fromString(value).toString().equals(value, ignoreCase = true)
        } catch (_: IllegalArgumentException) {
            false
        }
    }
}