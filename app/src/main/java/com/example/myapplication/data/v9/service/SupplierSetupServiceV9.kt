package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.SupplierEntity
import com.example.myapplication.data.v9.entity.SupplierEntryEntity
import com.example.myapplication.data.v9.entity.SupplierEntryType
import java.util.UUID

data class SupplierSetupDraftV9(
    val name: String,
    val phone: String? = null,
    val notes: String? = null,
    /** Positive = pharmacy owes supplier; negative = supplier credit. */
    val openingBalance: Long = 0L
)

sealed interface SupplierSetupResultV9 {
    data class Created(val supplierId: Long, val openingEntryId: Long?) : SupplierSetupResultV9
    data object InvalidName : SupplierSetupResultV9
    data object DuplicateName : SupplierSetupResultV9
    data object InvalidClock : SupplierSetupResultV9
}

class SupplierSetupServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun create(draft: SupplierSetupDraftV9): SupplierSetupResultV9 = database.withTransaction {
        val name = draft.name.trim()
        if (name.isEmpty()) return@withTransaction SupplierSetupResultV9.InvalidName
        val now = clock.nowMillis()
        if (now < 0L) return@withTransaction SupplierSetupResultV9.InvalidClock
        val dao = database.supplierDao()
        if (dao.getSupplierByName(name) != null) {
            return@withTransaction SupplierSetupResultV9.DuplicateName
        }
        val supplierId = dao.insertSupplier(
            SupplierEntity(
                name = name,
                phone = draft.phone?.trim()?.takeIf { it.isNotEmpty() },
                notes = draft.notes?.trim()?.takeIf { it.isNotEmpty() },
                isActive = true,
                createdAt = now
            )
        )
        if (supplierId <= 0L) return@withTransaction SupplierSetupResultV9.DuplicateName

        val openingId = if (draft.openingBalance == 0L) null else {
            val inserted = dao.insertEntry(
                SupplierEntryEntity(
                    supplierId = supplierId,
                    type = SupplierEntryType.OPENING,
                    amount = draft.openingBalance,
                    entryDate = now,
                    reference = "OPENING",
                    note = "الرصيد الافتتاحي",
                    requestUuid = UUID.randomUUID().toString()
                )
            )
            check(inserted > 0L) { "Supplier opening balance insert failed" }
            inserted
        }
        SupplierSetupResultV9.Created(supplierId, openingId)
    }
}
