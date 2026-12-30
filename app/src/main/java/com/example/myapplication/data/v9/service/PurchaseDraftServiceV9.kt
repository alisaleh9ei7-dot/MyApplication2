package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.entity.PurchaseInvoiceEntity
import com.example.myapplication.data.v9.entity.PurchaseLineEntity
import com.example.myapplication.data.v9.entity.PurchaseStatus
import java.math.BigInteger
import java.util.UUID

data class PurchaseLineDraftV9(
    val itemId: Long,
    val paidBoxes: Long,
    val freeBoxes: Long = 0L,
    val unitPurchasePrice: Long,
    /** Expiry calendar date in epochDay units. */
    val expiryDate: Long? = null,
    val boxSalePrice: Long? = null
)

sealed interface PurchaseDraftResultV9 {
    data class Created(val purchaseId: Long) : PurchaseDraftResultV9
    data class Updated(val purchaseId: Long) : PurchaseDraftResultV9
    data object InvoiceNotFound : PurchaseDraftResultV9
    data object SupplierUnavailable : PurchaseDraftResultV9
    data object NotDraft : PurchaseDraftResultV9
    data object InvalidLine : PurchaseDraftResultV9
    data object InvalidSalePrice : PurchaseDraftResultV9
    data object DuplicateItem : PurchaseDraftResultV9
    data object ItemUnavailable : PurchaseDraftResultV9
    data object ExpiryRequired : PurchaseDraftResultV9
    data object ArithmeticOverflow : PurchaseDraftResultV9
    data object InvalidClock : PurchaseDraftResultV9
}

class PurchaseDraftServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun createDraft(
        supplierId: Long,
        invoiceDate: Long,
        supplierInvoiceNo: String? = null
    ): PurchaseDraftResultV9 = database.withReadyTransaction {
        val supplier = database.supplierDao().getSupplier(supplierId)
        if (supplier == null || !supplier.isActive) {
            return@withReadyTransaction PurchaseDraftResultV9.SupplierUnavailable
        }
        if (invoiceDate < 0L) return@withReadyTransaction PurchaseDraftResultV9.InvalidClock
        val now = clock.nowMillis()
        if (now < 0L) return@withReadyTransaction PurchaseDraftResultV9.InvalidClock
        val id = database.purchaseDao().insertInvoice(
            PurchaseInvoiceEntity(
                supplierId = supplierId,
                supplierInvoiceNo = supplierInvoiceNo?.trim()?.takeIf { it.isNotEmpty() },
                status = PurchaseStatus.DRAFT,
                invoiceDate = invoiceDate,
                generalDiscount = 0L,
                netTotal = 0L,
                requestUuid = UUID.randomUUID().toString(),
                createdAt = now
            )
        )
        PurchaseDraftResultV9.Created(id)
    }

    suspend fun updateSupplierInvoiceNo(purchaseId: Long, invoiceNo: String): PurchaseDraftResultV9 =
        database.withReadyTransaction {
            val invoice = database.purchaseDao().getInvoice(purchaseId)
                ?: return@withReadyTransaction PurchaseDraftResultV9.InvoiceNotFound
            if (invoice.status != PurchaseStatus.DRAFT || invoice.confirmedAt != null) {
                return@withReadyTransaction PurchaseDraftResultV9.NotDraft
            }
            val normalized = invoiceNo.trim().takeIf { it.isNotEmpty() }
            if (database.purchaseDao().updateDraftSupplierInvoiceNo(purchaseId, normalized) == 1) {
                PurchaseDraftResultV9.Updated(purchaseId)
            } else PurchaseDraftResultV9.NotDraft
        }

    suspend fun addLine(purchaseId: Long, draft: PurchaseLineDraftV9): PurchaseDraftResultV9 =
        database.withReadyTransaction {
            val dao = database.purchaseDao()
            val invoice = dao.getInvoice(purchaseId)
                ?: return@withReadyTransaction PurchaseDraftResultV9.InvoiceNotFound
            if (invoice.status != PurchaseStatus.DRAFT || invoice.confirmedAt != null) {
                return@withReadyTransaction PurchaseDraftResultV9.NotDraft
            }
            validate(draft)?.let { return@withReadyTransaction it }
            val item = database.itemDao().getById(draft.itemId)
                ?: return@withReadyTransaction PurchaseDraftResultV9.ItemUnavailable
            if (!item.isActive) return@withReadyTransaction PurchaseDraftResultV9.ItemUnavailable
            if (item.requiresExpiry && draft.expiryDate == null) {
                return@withReadyTransaction PurchaseDraftResultV9.ExpiryRequired
            }
            if (dao.linesFor(purchaseId).any { it.itemId == draft.itemId }) {
                return@withReadyTransaction PurchaseDraftResultV9.DuplicateItem
            }
            val total = multiply(draft.paidBoxes, draft.unitPurchasePrice)
                ?: return@withReadyTransaction PurchaseDraftResultV9.ArithmeticOverflow
            dao.insertLine(
                PurchaseLineEntity(
                    purchaseId = purchaseId,
                    itemId = draft.itemId,
                    baseUnitsPerBox = 1L,
                    paidQty = draft.paidBoxes,
                    freeQty = draft.freeBoxes,
                    lineTotal = total,
                    lineDiscount = 0L,
                    expiryDate = draft.expiryDate,
                    paidBoxes = draft.paidBoxes,
                    freeBoxes = draft.freeBoxes,
                    unitPurchasePrice = draft.unitPurchasePrice,
                    proposedBoxSalePrice = draft.boxSalePrice
                )
            )
            PurchaseDraftResultV9.Updated(purchaseId)
        }

    suspend fun updateLine(
        purchaseId: Long,
        lineId: Long,
        draft: PurchaseLineDraftV9
    ): PurchaseDraftResultV9 = database.withReadyTransaction {
        val dao = database.purchaseDao()
        val invoice = dao.getInvoice(purchaseId)
            ?: return@withReadyTransaction PurchaseDraftResultV9.InvoiceNotFound
        if (invoice.status != PurchaseStatus.DRAFT || invoice.confirmedAt != null) {
            return@withReadyTransaction PurchaseDraftResultV9.NotDraft
        }
        validate(draft)?.let { return@withReadyTransaction it }
        val item = database.itemDao().getById(draft.itemId)
            ?: return@withReadyTransaction PurchaseDraftResultV9.ItemUnavailable
        if (!item.isActive) return@withReadyTransaction PurchaseDraftResultV9.ItemUnavailable
        if (item.requiresExpiry && draft.expiryDate == null) {
            return@withReadyTransaction PurchaseDraftResultV9.ExpiryRequired
        }
        val lines = dao.linesFor(purchaseId)
        if (lines.none { it.lineId == lineId }) return@withReadyTransaction PurchaseDraftResultV9.InvoiceNotFound
        if (lines.any { it.itemId == draft.itemId && it.lineId != lineId }) {
            return@withReadyTransaction PurchaseDraftResultV9.DuplicateItem
        }
        val total = multiply(draft.paidBoxes, draft.unitPurchasePrice)
            ?: return@withReadyTransaction PurchaseDraftResultV9.ArithmeticOverflow
        if (dao.updateDraftLine(
                lineId, purchaseId, draft.paidBoxes, draft.freeBoxes,
                draft.unitPurchasePrice, total, draft.expiryDate, draft.boxSalePrice
            ) == 1
        ) {
            PurchaseDraftResultV9.Updated(purchaseId)
        } else PurchaseDraftResultV9.NotDraft
    }

    suspend fun removeLine(purchaseId: Long, lineId: Long): PurchaseDraftResultV9 =
        database.withReadyTransaction {
            val invoice = database.purchaseDao().getInvoice(purchaseId)
                ?: return@withReadyTransaction PurchaseDraftResultV9.InvoiceNotFound
            if (invoice.status != PurchaseStatus.DRAFT) return@withReadyTransaction PurchaseDraftResultV9.NotDraft
            if (database.purchaseDao().deleteDraftLine(lineId, purchaseId) == 1) {
                PurchaseDraftResultV9.Updated(purchaseId)
            } else PurchaseDraftResultV9.InvoiceNotFound
        }

    suspend fun deleteDraft(purchaseId: Long): PurchaseDraftResultV9 = database.withReadyTransaction {
        val dao = database.purchaseDao()
        val invoice = dao.getInvoice(purchaseId)
            ?: return@withReadyTransaction PurchaseDraftResultV9.InvoiceNotFound
        if (invoice.status != PurchaseStatus.DRAFT) return@withReadyTransaction PurchaseDraftResultV9.NotDraft
        if (dao.hasPurchaseBatches(purchaseId) || dao.hasPurchaseMovements("PUR-$purchaseId")) {
            return@withReadyTransaction PurchaseDraftResultV9.NotDraft
        }
        dao.linesFor(purchaseId).forEach { dao.deleteDraftLine(it.lineId, purchaseId) }
        if (dao.deleteDraftInvoice(purchaseId) == 1) PurchaseDraftResultV9.Updated(purchaseId)
        else PurchaseDraftResultV9.NotDraft
    }

    private fun validate(draft: PurchaseLineDraftV9): PurchaseDraftResultV9? = when {
        draft.itemId <= 0L || draft.paidBoxes < 0L || draft.freeBoxes < 0L ||
            (draft.paidBoxes == 0L && draft.freeBoxes == 0L) || draft.unitPurchasePrice < 0L ||
            (draft.freeBoxes > 0L && draft.unitPurchasePrice == 0L) ->
            PurchaseDraftResultV9.InvalidLine
        draft.boxSalePrice != null && draft.boxSalePrice <= 0L ->
            PurchaseDraftResultV9.InvalidSalePrice
        else -> null
    }

    private fun multiply(a: Long, b: Long): Long? {
        val value = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b))
        return if (value.signum() < 0 || value > BigInteger.valueOf(Long.MAX_VALUE)) null
        else value.longValueExact()
    }
}
