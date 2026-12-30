package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.entity.ItemEntity

data class ItemDraftV9(
    val tradeName: String,
    val activeIngredient: String = "",
    val strength: String = "",
    val dosageForm: String = "",
    val company: String = "",
    val category: String = "",
    val location: String? = null,
    val barcode: String? = null,
    val requiresPrescription: Boolean = false,
    val boxSalePrice: Long? = null,
    val reorderLevel: Long = 0,
    val requiresExpiry: Boolean = false
)

sealed interface ItemSaveResultV9 {
    data class Saved(val itemId: Long) : ItemSaveResultV9
    data object ItemNotFound : ItemSaveResultV9
    data object InvalidName : ItemSaveResultV9
    data object InvalidReorderLevel : ItemSaveResultV9
    data object InvalidSalePrice : ItemSaveResultV9
    data object DuplicateNaturalKey : ItemSaveResultV9
    data object DuplicateBarcode : ItemSaveResultV9
    data object InvalidClock : ItemSaveResultV9
}

sealed interface ItemActiveResultV9 {
    data object Updated : ItemActiveResultV9
    data object Unchanged : ItemActiveResultV9
    data object ItemNotFound : ItemActiveResultV9
}

/**
 * Catalog writes are kept here so uniqueness checks and row writes share one
 * transaction. Historical stock and invoice rows are never deleted or rewritten.
 */
class ItemServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun create(draft: ItemDraftV9): ItemSaveResultV9 = database.withReadyTransaction {
        val normalized = normalize(draft) ?: return@withReadyTransaction ItemSaveResultV9.InvalidName
        validate(normalized)?.let { return@withReadyTransaction it }

        val dao = database.itemDao()
        if (dao.hasDuplicateNaturalKey(
                normalized.tradeName, normalized.activeIngredient, normalized.strength,
                normalized.dosageForm, normalized.company, 0L
            )
        ) return@withReadyTransaction ItemSaveResultV9.DuplicateNaturalKey

        val barcode = normalized.barcode
        if (barcode != null && dao.hasDuplicateBarcode(barcode, 0L)) {
            return@withReadyTransaction ItemSaveResultV9.DuplicateBarcode
        }

        val now = clock.nowMillis()
        if (now < 0L) return@withReadyTransaction ItemSaveResultV9.InvalidClock

        val id = dao.insert(
            ItemEntity(
                tradeName = normalized.tradeName,
                activeIngredient = normalized.activeIngredient,
                strength = normalized.strength,
                dosageForm = normalized.dosageForm,
                company = normalized.company,
                category = normalized.category,
                location = normalized.location,
                barcode = normalized.barcode,
                requiresPrescription = normalized.requiresPrescription,
                // The V9 catalog no longer exposes a box-to-strip setting.
                // Legacy schema cleanup is handled by the dedicated schema migration.
                stripsPerBox = null,
                boxSalePrice = normalized.boxSalePrice,
                reorderLevel = normalized.reorderLevel,
                isActive = true,
                createdAt = now,
                requiresExpiry = normalized.requiresExpiry
            )
        )
        ItemSaveResultV9.Saved(id)
    }

    suspend fun update(itemId: Long, draft: ItemDraftV9): ItemSaveResultV9 = database.withReadyTransaction {
        val dao = database.itemDao()
        if (dao.getById(itemId) == null) return@withReadyTransaction ItemSaveResultV9.ItemNotFound

        val normalized = normalize(draft) ?: return@withReadyTransaction ItemSaveResultV9.InvalidName
        validate(normalized)?.let { return@withReadyTransaction it }

        if (dao.hasDuplicateNaturalKey(
                normalized.tradeName, normalized.activeIngredient, normalized.strength,
                normalized.dosageForm, normalized.company, itemId
            )
        ) return@withReadyTransaction ItemSaveResultV9.DuplicateNaturalKey

        val barcode = normalized.barcode
        if (barcode != null && dao.hasDuplicateBarcode(barcode, itemId)) {
            return@withReadyTransaction ItemSaveResultV9.DuplicateBarcode
        }

        val changed = dao.updateCatalog(
            itemId = itemId,
            tradeName = normalized.tradeName,
            activeIngredient = normalized.activeIngredient,
            strength = normalized.strength,
            dosageForm = normalized.dosageForm,
            company = normalized.company,
            category = normalized.category,
            location = normalized.location,
            barcode = normalized.barcode,
            requiresPrescription = normalized.requiresPrescription,
            boxSalePrice = normalized.boxSalePrice,
            reorderLevel = normalized.reorderLevel,
            requiresExpiry = normalized.requiresExpiry
        )
        if (changed == 1) ItemSaveResultV9.Saved(itemId) else ItemSaveResultV9.ItemNotFound
    }

    suspend fun setActive(itemId: Long, active: Boolean): ItemActiveResultV9 = database.withReadyTransaction {
        val current = database.itemDao().getById(itemId)
            ?: return@withReadyTransaction ItemActiveResultV9.ItemNotFound
        if (current.isActive == active) return@withReadyTransaction ItemActiveResultV9.Unchanged
        if (database.itemDao().setActive(itemId, active) == 1) {
            ItemActiveResultV9.Updated
        } else {
            ItemActiveResultV9.ItemNotFound
        }
    }

    private fun normalize(draft: ItemDraftV9): ItemDraftV9? {
        val tradeName = draft.tradeName.trim()
        if (tradeName.isEmpty()) return null
        return draft.copy(
            tradeName = tradeName,
            activeIngredient = draft.activeIngredient.trim(),
            strength = draft.strength.trim(),
            dosageForm = draft.dosageForm.trim(),
            company = draft.company.trim(),
            category = draft.category.trim(),
            location = draft.location?.trim()?.takeIf { it.isNotEmpty() },
            barcode = draft.barcode?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    private fun validate(draft: ItemDraftV9): ItemSaveResultV9? = when {
        draft.reorderLevel < 0L -> ItemSaveResultV9.InvalidReorderLevel
        draft.boxSalePrice != null && draft.boxSalePrice <= 0L -> ItemSaveResultV9.InvalidSalePrice
        else -> null
    }
}
