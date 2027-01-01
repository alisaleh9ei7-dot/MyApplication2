package com.example.myapplication.data.v9.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.myapplication.data.v9.entity.PurchaseCorrectionEntity
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.PurchaseInvoiceEntity
import com.example.myapplication.data.v9.entity.SupplierEntity
import com.example.myapplication.data.v9.entity.SupplierEntryEntity
import com.example.myapplication.data.v9.entity.SupplierEntryType

@Dao
interface SupplierDaoV9 {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSupplier(supplier: SupplierEntity): Long

    @Query("SELECT * FROM suppliers WHERE supplierId = :supplierId LIMIT 1")
    suspend fun getSupplier(supplierId: Long): SupplierEntity?

    @Query("SELECT * FROM suppliers WHERE name = :name LIMIT 1")
    suspend fun getSupplierByName(name: String): SupplierEntity?

    @Query("SELECT * FROM suppliers WHERE name = :name AND supplierId != :supplierId LIMIT 1")
    suspend fun getSupplierByNameExcluding(name: String, supplierId: Long): SupplierEntity?

    @Query("""UPDATE suppliers SET name = :name, phone = :phone, notes = :notes
        WHERE supplierId = :supplierId""")
    suspend fun updateSupplierDetails(supplierId: Long, name: String, phone: String?, notes: String?): Int

    @Query("SELECT * FROM suppliers WHERE isActive = 1 ORDER BY name COLLATE NOCASE, supplierId")
    fun observeActiveSuppliers(): kotlinx.coroutines.flow.Flow<List<SupplierEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntry(entry: SupplierEntryEntity): Long

    @Query("SELECT * FROM supplier_entries WHERE entryId = :entryId LIMIT 1")
    suspend fun getEntry(entryId: Long): SupplierEntryEntity?

    @Query("SELECT * FROM supplier_entries WHERE requestUuid = :requestUuid LIMIT 1")
    suspend fun getEntryByRequestUuid(requestUuid: String): SupplierEntryEntity?

    /** Opening balance is represented as a signed amount: positive = debt to supplier,
     * negative = supplier credit owed to the pharmacy. */
    @Query("""SELECT amount FROM supplier_entries
        WHERE supplierId = :supplierId AND type = 'OPENING' AND status = 'ACTIVE'
        ORDER BY entryId""")
    suspend fun activeOpeningAmounts(supplierId: Long): List<Long>

    @Query("""SELECT netTotal FROM purchase_invoices
        WHERE supplierId = :supplierId AND status = 'CONFIRMED'
        ORDER BY purchaseId""")
    suspend fun confirmedPurchaseTotals(supplierId: Long): List<Long>

    @Query("""SELECT c.supplierAmountDelta FROM purchase_corrections c
        INNER JOIN purchase_invoices p ON p.purchaseId = c.purchaseId
        WHERE p.supplierId = :supplierId AND c.status = 'CONFIRMED'
        ORDER BY c.correctionId""")
    suspend fun confirmedCorrectionDeltas(supplierId: Long): List<Long>

    @Query("""SELECT amount FROM supplier_entries
        WHERE supplierId = :supplierId AND type = 'PAYMENT' AND status = 'ACTIVE'
        ORDER BY entryId""")
    suspend fun activePaymentAmounts(supplierId: Long): List<Long>

    @Query("""SELECT purchaseId, supplierInvoiceNo, invoiceDate, netTotal
        FROM purchase_invoices
        WHERE supplierId = :supplierId AND status = 'CONFIRMED'
        ORDER BY invoiceDate DESC, purchaseId DESC""")
    suspend fun confirmedPurchaseHistory(supplierId: Long): List<SupplierPurchaseHistoryV9>

    @Query("""SELECT supplierId, COUNT(*) AS invoiceCount, MAX(invoiceDate) AS latestInvoiceDate
        FROM purchase_invoices
        WHERE status = 'CONFIRMED'
        GROUP BY supplierId""")
    suspend fun confirmedInvoiceSummaries(): List<SupplierInvoiceSummaryV9>

    @Query("""SELECT entryId, type, amount, entryDate, status, reference, note, cancelReason, cancelledAt
        FROM supplier_entries
        WHERE supplierId = :supplierId
        ORDER BY entryDate DESC, entryId DESC""")
    suspend fun entriesHistory(supplierId: Long): List<SupplierEntryHistoryV9>

    @Query("""SELECT c.correctionId, c.purchaseId, c.correctionDate, c.reason,
        c.supplierAmountDelta, c.confirmedAt
        FROM purchase_corrections c
        INNER JOIN purchase_invoices p ON p.purchaseId = c.purchaseId
        WHERE p.supplierId = :supplierId AND c.status = 'CONFIRMED'
        ORDER BY c.correctionDate DESC, c.correctionId DESC""")
    suspend fun confirmedCorrectionHistory(supplierId: Long): List<SupplierCorrectionHistoryV9>

    /** Only an active PAYMENT can be cancelled; the row is retained in history. */
    @Query("""UPDATE supplier_entries
        SET status = 'CANCELLED', cancelReason = :reason, cancelledAt = :cancelledAt
        WHERE entryId = :entryId AND type = 'PAYMENT' AND status = 'ACTIVE'
        AND cancelReason IS NULL AND cancelledAt IS NULL""")
    suspend fun cancelActivePayment(entryId: Long, reason: String, cancelledAt: Long): Int
}


data class SupplierPurchaseHistoryV9(
    val purchaseId: Long,
    val supplierInvoiceNo: String?,
    val invoiceDate: Long,
    val netTotal: Long
)

data class SupplierInvoiceSummaryV9(
    val supplierId: Long,
    val invoiceCount: Int,
    val latestInvoiceDate: Long?
)

data class SupplierEntryHistoryV9(
    val entryId: Long,
    val type: SupplierEntryType,
    val amount: Long,
    val entryDate: Long,
    val status: RecordStatus,
    val reference: String?,
    val note: String?,
    val cancelReason: String?,
    val cancelledAt: Long?
)

data class SupplierCorrectionHistoryV9(
    val correctionId: Long,
    val purchaseId: Long,
    val correctionDate: Long,
    val reason: String,
    val supplierAmountDelta: Long,
    val confirmedAt: Long?
)
