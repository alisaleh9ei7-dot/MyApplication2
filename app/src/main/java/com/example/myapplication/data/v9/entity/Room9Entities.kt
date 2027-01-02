package com.example.myapplication.data.v9.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** V9 entities: independent copies of the V8 baseline with Room 9 spec changes applied.
 * This file intentionally does not import or reference V8 entity classes.
 */

// Legacy Room enum: retained for Schema 11 compatibility; Pilot V1 persists BOX only.
enum class UnitType { BOX, STRIP }
enum class BatchSource { PURCHASE, OPENING, CUSTOMER_RETURN }
enum class MovementType {
    OPENING, PURCHASE, SALE, SALE_CANCEL, CUSTOMER_RETURN, STOCK_OUT, PURCHASE_CORRECTION, BATCH_ADJUSTMENT
}
enum class PurchaseStatus { DRAFT, CONFIRMED, CANCELLED }
enum class SaleStatus { PENDING, CONFIRMED, CANCELLED }
enum class RecordStatus { ACTIVE, CANCELLED }
enum class SupplierEntryType { OPENING, PAYMENT, RECEIPT }
enum class CashEntryType { OPENING, OWNER_DEPOSIT, OWNER_WITHDRAWAL, CASH_IN, CASH_OUT }

@Entity(
    tableName = "items",
    indices = [
        Index(value = ["barcode"], unique = true),
        Index(value = ["tradeName"]),
        Index(value = ["tradeName", "activeIngredient", "strength", "dosageForm", "company"], unique = true)
    ]
)
data class ItemEntity(
    @PrimaryKey(autoGenerate = true) val itemId: Long = 0,
    val tradeName: String,
    val activeIngredient: String = "",
    val strength: String = "",
    val dosageForm: String = "",
    val company: String = "",
    val category: String = "",
    val location: String? = null,
    val barcode: String? = null,
    val requiresPrescription: Boolean = false,
    // Legacy compatibility column: must remain NULL; never used for quantity conversion.
    val stripsPerBox: Int? = null,
    val boxSalePrice: Long? = null,
    val reorderLevel: Long = 0,
    val isActive: Boolean = true,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val requiresExpiry: Boolean = false
)

@Entity(
    tableName = "item_changes",
    foreignKeys = [ForeignKey(
        entity = ItemEntity::class, parentColumns = ["itemId"], childColumns = ["itemId"],
        onDelete = ForeignKey.RESTRICT
    )],
    indices = [Index(value = ["itemId"])]
)
data class ItemChangeEntity(
    @PrimaryKey(autoGenerate = true) val changeId: Long = 0,
    val itemId: Long,
    val changedAt: Long,
    val fieldName: String,
    val oldValue: String?,
    val newValue: String?,
    val reason: String? = null
)

@Entity(tableName = "suppliers", indices = [Index(value = ["name"], unique = true)])
data class SupplierEntity(
    @PrimaryKey(autoGenerate = true) val supplierId: Long = 0,
    val name: String,
    val phone: String? = null,
    val notes: String? = null,
    val isActive: Boolean = true,
    val createdAt: Long
)

@Entity(
    tableName = "supplier_entries",
    foreignKeys = [ForeignKey(
        entity = SupplierEntity::class, parentColumns = ["supplierId"], childColumns = ["supplierId"],
        onDelete = ForeignKey.RESTRICT
    )],
    indices = [
        Index(value = ["supplierId"]), Index(value = ["entryDate"]),
        Index(value = ["requestUuid"], unique = true)
    ]
)
data class SupplierEntryEntity(
    @PrimaryKey(autoGenerate = true) val entryId: Long = 0,
    val supplierId: Long,
    val type: SupplierEntryType,
    val amount: Long,
    val entryDate: Long,
    val status: RecordStatus = RecordStatus.ACTIVE,
    val reference: String? = null,
    val note: String? = null,
    val cancelReason: String? = null,
    val cancelledAt: Long? = null,
    @ColumnInfo(defaultValue = "NULL") val requestUuid: String? = null
)

@Entity(
    tableName = "purchase_invoices",
    foreignKeys = [ForeignKey(
        entity = SupplierEntity::class, parentColumns = ["supplierId"], childColumns = ["supplierId"],
        onDelete = ForeignKey.RESTRICT
    )],
    indices = [
        Index(value = ["supplierId"]), Index(value = ["requestUuid"], unique = true),
        Index(value = ["invoiceDate"])
    ]
)
data class PurchaseInvoiceEntity(
    @PrimaryKey(autoGenerate = true) val purchaseId: Long = 0,
    val supplierId: Long,
    val supplierInvoiceNo: String? = null,
    val status: PurchaseStatus = PurchaseStatus.DRAFT,
    val invoiceDate: Long,
    val generalDiscount: Long = 0,
    val netTotal: Long = 0,
    val requestUuid: String,
    val createdAt: Long,
    val confirmedAt: Long? = null
)

@Entity(
    tableName = "purchase_lines",
    foreignKeys = [
        ForeignKey(
            entity = PurchaseInvoiceEntity::class, parentColumns = ["purchaseId"], childColumns = ["purchaseId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = ItemEntity::class, parentColumns = ["itemId"], childColumns = ["itemId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [Index(value = ["purchaseId"]), Index(value = ["itemId"])]
)
data class PurchaseLineEntity(
    @PrimaryKey(autoGenerate = true) val lineId: Long = 0,
    val purchaseId: Long,
    val itemId: Long,
    // Legacy compatibility column: fixed to 1; purchase quantities are already boxes.
    val baseUnitsPerBox: Long = 1L,
    val paidQty: Long,
    val freeQty: Long = 0,
    val lineTotal: Long,
    val lineDiscount: Long = 0,
    /** Expiry calendar date stored as days since 1970-01-01 (epochDay). */
    val expiryDate: Long? = null,
    val costIsEstimated: Boolean = false,
    @ColumnInfo(defaultValue = "0") val paidBoxes: Long = 0,
    @ColumnInfo(defaultValue = "0") val freeBoxes: Long = 0,
    @ColumnInfo(defaultValue = "0") val unitPurchasePrice: Long = 0,
    @ColumnInfo(defaultValue = "0") val unitCost: Long = 0,
    @ColumnInfo(defaultValue = "0") val initialRoundingDelta: Long = 0,
    val proposedBoxSalePrice: Long? = null
)

@Entity(
    tableName = "batches",
    foreignKeys = [
        ForeignKey(entity = ItemEntity::class, parentColumns = ["itemId"], childColumns = ["itemId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = PurchaseLineEntity::class, parentColumns = ["lineId"], childColumns = ["purchaseLineId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = BatchEntity::class, parentColumns = ["batchId"], childColumns = ["parentBatchId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index(value = ["itemId", "isSellable", "expiryDate"]),
        Index(value = ["purchaseLineId"], unique = true),
        Index(value = ["parentBatchId"])
    ]
)
data class BatchEntity(
    @PrimaryKey(autoGenerate = true) val batchId: Long = 0,
    val itemId: Long,
    // Legacy compatibility column: fixed to 1; all batch quantities are boxes.
    val baseUnitsPerBox: Long = 1L,
    val source: BatchSource,
    val purchaseLineId: Long? = null,
    val parentBatchId: Long? = null,
    val qtyReceived: Long,
    val qtyRemaining: Long,
    val qtySupplierReturned: Long = 0,
    val costRemaining: Long,
    val unitCost: Long = 0,
    val costIsEstimated: Boolean = false,
    val salePrice: Long? = null,
    /** Expiry calendar date stored as days since 1970-01-01 (epochDay). */
    val expiryDate: Long? = null,
    val receivedAt: Long,
    val isSellable: Boolean = true,
    /** Basic purchase price per box, independent from actual allocated cost. */
    val basicPurchasePrice: Long? = null
)

@Entity(
    tableName = "sales_invoices",
    indices = [
        Index(value = ["displayNo"], unique = true), Index(value = ["cartUuid"], unique = true),
        Index(value = ["confirmedAt"])
    ]
)
data class SalesInvoiceEntity(
    @PrimaryKey(autoGenerate = true) val saleId: Long = 0,
    val displayNo: String,
    val status: SaleStatus = SaleStatus.PENDING,
    val confirmedAt: Long? = null,
    val cancelledAt: Long? = null,
    val cancelReason: String? = null,
    val customerName: String? = null,
    val prescriptionImageName: String? = null,
    val grossTotal: Long,
    val discountTotal: Long = 0,
    val netTotal: Long,
    val cartUuid: String
)

@Entity(
    tableName = "sales_lines",
    foreignKeys = [
        ForeignKey(entity = SalesInvoiceEntity::class, parentColumns = ["saleId"], childColumns = ["saleId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = ItemEntity::class, parentColumns = ["itemId"], childColumns = ["itemId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index(value = ["saleId"]), Index(value = ["itemId"])]
)
data class SalesLineEntity(
    @PrimaryKey(autoGenerate = true) val lineId: Long = 0,
    val saleId: Long,
    val itemId: Long,
    // Legacy compatibility columns: only BOX / 1 / qty are valid; qty is the sole box quantity.
    val unitType: UnitType,
    val qty: Long,
    val stripsPerBoxFrozen: Int,
    val baseQty: Long,
    val unitPrice: Long,
    val lineDiscount: Long = 0,
    val lineTotal: Long
)

@Entity(
    tableName = "sale_allocations",
    foreignKeys = [
        ForeignKey(entity = SalesLineEntity::class, parentColumns = ["lineId"], childColumns = ["lineId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = BatchEntity::class, parentColumns = ["batchId"], childColumns = ["batchId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index(value = ["lineId"]), Index(value = ["batchId"])]
)
data class SaleAllocationEntity(
    @PrimaryKey(autoGenerate = true) val allocId: Long = 0,
    val lineId: Long,
    val batchId: Long,
    val qtyBase: Long,
    val revenueFrozen: Long,
    val costFrozen: Long,
    @ColumnInfo(defaultValue = "0") val referenceCostFrozen: Long = costFrozen,
    /** Frozen basic purchase amount for this allocation (unit price × allocated boxes). */
    val basicPurchasePriceFrozen: Long? = null
)

@Entity(tableName = "invoice_counters")
data class InvoiceCounterEntity(
    @PrimaryKey val yearMonth: Int,
    val lastNumber: Long
)

@Entity(tableName = "expenses", indices = [Index(value = ["expenseDate"])])
data class ExpenseEntity(
    @PrimaryKey(autoGenerate = true) val expenseId: Long = 0,
    val expenseDate: Long,
    val category: String,
    val description: String? = null,
    val amount: Long,
    val status: RecordStatus = RecordStatus.ACTIVE
)

@Entity(tableName = "cash_entries", indices = [Index(value = ["entryDate"]), Index(value = ["expenseId"], unique = true)])
data class CashEntryEntity(
    @PrimaryKey(autoGenerate = true) val entryId: Long = 0,
    val entryDate: Long,
    val type: CashEntryType,
    val amount: Long,
    val note: String? = null,
    val status: RecordStatus = RecordStatus.ACTIVE,
    val expenseId: Long? = null
)

@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String?,
    val description: String?
)

@Entity(
    tableName = "customer_returns",
    foreignKeys = [
        ForeignKey(entity = SaleAllocationEntity::class, parentColumns = ["allocId"], childColumns = ["allocId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = BatchEntity::class, parentColumns = ["batchId"], childColumns = ["quarantineBatchId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index(value = ["allocId"]), Index(value = ["quarantineBatchId"]), Index(value = ["returnedAt"])]
)
data class CustomerReturnEntity(
    @PrimaryKey(autoGenerate = true) val returnId: Long = 0,
    val allocId: Long,
    val qtyBase: Long,
    val refundAmount: Long,
    val costAmount: Long,
    val quarantineBatchId: Long,
    val returnedAt: Long,
    val reason: String
)

@Entity(
    tableName = "purchase_corrections",
    foreignKeys = [ForeignKey(entity = PurchaseInvoiceEntity::class, parentColumns = ["purchaseId"], childColumns = ["purchaseId"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index(value = ["requestUuid"], unique = true), Index(value = ["purchaseId"]), Index(value = ["correctionDate"])]
)
data class PurchaseCorrectionEntity(
    @PrimaryKey(autoGenerate = true) val correctionId: Long = 0,
    val purchaseId: Long,
    val requestUuid: String,
    val correctionDate: Long,
    val reason: String,
    val status: String,
    val supplierAmountDelta: Long,
    val createdAt: Long,
    val confirmedAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val ledgerMark: Long = 0,
    val previewedAt: Long? = null
)

@Entity(
    tableName = "purchase_correction_lines",
    foreignKeys = [
        ForeignKey(entity = PurchaseCorrectionEntity::class, parentColumns = ["correctionId"], childColumns = ["correctionId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = PurchaseLineEntity::class, parentColumns = ["lineId"], childColumns = ["purchaseLineId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = BatchEntity::class, parentColumns = ["batchId"], childColumns = ["batchId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index(value = ["correctionId"]), Index(value = ["purchaseLineId"]), Index(value = ["batchId"]),
        Index(value = ["correctionId", "purchaseLineId"], unique = true)
    ]
)
data class PurchaseCorrectionLineEntity(
    @PrimaryKey(autoGenerate = true) val correctionLineId: Long = 0,
    val correctionId: Long,
    val purchaseLineId: Long,
    val batchId: Long,
    // Deferred purchase-correction snapshot; retained unchanged outside Pilot V1.
    val baseUnitsPerBox: Long,
    val previousPaidBoxes: Long,
    val correctedPaidBoxes: Long,
    val previousFreeBoxes: Long,
    val correctedFreeBoxes: Long,
    val previousUnitPurchasePrice: Long,
    val correctedUnitPurchasePrice: Long,
    val previousLineTotal: Long,
    val correctedLineTotal: Long,
    val previousUnitCost: Long,
    val correctedUnitCost: Long,
    val qtyDeltaBase: Long,
    val remainingCostDelta: Long,
    val soldCostAdjustment: Long,
    val roundingDelta: Long,
    val previewQtyReceived: Long? = null,
    val previewQtyRemaining: Long? = null,
    val previewCostRemaining: Long? = null,
    val previewUnitCost: Long? = null,
    val previewLastMovementId: Long? = null,
    val previewBasicPurchasePrice: Long? = null,
    @ColumnInfo(defaultValue = "0") val previewBasicPurchasePriceCaptured: Boolean = false
)

@Entity(
    tableName = "stock_movements",
    foreignKeys = [
        ForeignKey(entity = ItemEntity::class, parentColumns = ["itemId"], childColumns = ["itemId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = BatchEntity::class, parentColumns = ["batchId"], childColumns = ["batchId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = SalesInvoiceEntity::class, parentColumns = ["saleId"], childColumns = ["saleId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = SaleAllocationEntity::class, parentColumns = ["allocId"], childColumns = ["allocId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = StockMovementEntity::class, parentColumns = ["movementId"], childColumns = ["reversesMovementId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = CustomerReturnEntity::class, parentColumns = ["returnId"], childColumns = ["customerReturnId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = PurchaseCorrectionLineEntity::class, parentColumns = ["correctionLineId"], childColumns = ["purchaseCorrectionLineId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [
        Index(value = ["itemId"]), Index(value = ["batchId", "qtyDelta", "costDelta"]),
        Index(value = ["movementDate"]), Index(value = ["type", "movementDate"]),
        Index(value = ["invoiceRef"]), Index(value = ["saleId"]),
        Index(value = ["allocId"], unique = true), Index(value = ["reversesMovementId"], unique = true),
        Index(value = ["customerReturnId"], unique = true), Index(value = ["purchaseCorrectionLineId"], unique = true)
    ]
)
data class StockMovementEntity(
    @PrimaryKey(autoGenerate = true) val movementId: Long = 0,
    val movementDate: Long,
    val type: MovementType,
    val batchId: Long? = null,
    val itemId: Long,
    val qtyDelta: Long,
    val costDelta: Long = 0,
    val invoiceRef: String? = null,
    val saleId: Long? = null,
    val allocId: Long? = null,
    val reversesMovementId: Long? = null,
    val reason: String? = null,
    val note: String? = null,
    val customerReturnId: Long? = null,
    val purchaseCorrectionLineId: Long? = null
)
