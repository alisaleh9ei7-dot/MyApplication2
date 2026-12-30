package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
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
    suspend fun update(supplierId: Long, draft: SupplierUpdateDraftV9): SupplierUpdateResultV9 =
        database.withReadyTransaction {
            if (supplierId <= 0L) return@withReadyTransaction SupplierUpdateResultV9.SupplierNotFound
            val dao = database.supplierDao()
            if (dao.getSupplier(supplierId) == null) {
                return@withReadyTransaction SupplierUpdateResultV9.SupplierNotFound
            }
            val name = draft.name.trim()
            if (name.isEmpty()) return@withReadyTransaction SupplierUpdateResultV9.InvalidName
            if (dao.getSupplierByNameExcluding(name, supplierId) != null) {
                return@withReadyTransaction SupplierUpdateResultV9.DuplicateName
            }
            val updated = dao.updateSupplierDetails(
                supplierId = supplierId,
                name = name,
                phone = draft.phone?.trim()?.takeIf { it.isNotEmpty() },
                notes = draft.notes?.trim()?.takeIf { it.isNotEmpty() }
            )
            if (updated != 1) return@withReadyTransaction SupplierUpdateResultV9.SupplierNotFound
            SupplierUpdateResultV9.Updated(supplierId)
        }

    suspend fun create(draft: SupplierSetupDraftV9): SupplierSetupResultV9 = database.withReadyTransaction {
        val name = draft.name.trim()
        if (name.isEmpty()) return@withReadyTransaction SupplierSetupResultV9.InvalidName
        val now = clock.nowMillis()
        if (now < 0L) return@withReadyTransaction SupplierSetupResultV9.InvalidClock
        val dao = database.supplierDao()
        if (dao.getSupplierByName(name) != null) {
            return@withReadyTransaction SupplierSetupResultV9.DuplicateName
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
        if (supplierId <= 0L) return@withReadyTransaction SupplierSetupResultV9.DuplicateName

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


data class SupplierUpdateDraftV9(
    val name: String,
    val phone: String? = null,
    val notes: String? = null
)

sealed interface SupplierUpdateResultV9 {
    data class Updated(val supplierId: Long) : SupplierUpdateResultV9
    data object InvalidName : SupplierUpdateResultV9
    data object DuplicateName : SupplierUpdateResultV9
    data object SupplierNotFound : SupplierUpdateResultV9
}

