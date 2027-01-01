package com.example.myapplication.data.v9.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Direct-SQLite integrity checks for the V9 Pilot. No Room entities or DAOs are used.
 * This verifier deliberately ignores display-only unitCost/rounding fields and all
 * deferred purchase-correction/return accounting. Legacy unit columns are checked
 * only for their Schema 11 compatibility constants; all operational quantities are boxes.
 */
object DatabaseVerifierV9 {
    data class Result(val errors: List<String>) {
        val isValid: Boolean get() = errors.isEmpty()
    }

    fun verify(database: SQLiteDatabase): Result =
        verifyQueries { sql -> database.rawQuery(sql, null) }

    fun verify(database: SupportSQLiteDatabase): Result =
        verifyQueries { sql -> database.query(sql) }

    private fun verifyQueries(query: (String) -> Cursor): Result {
        val errors = mutableListOf<String>()

        fun check(name: String, sql: String) {
            val count = query(sql).use { cursor ->
                if (!cursor.moveToFirst()) -1L else cursor.getLong(0)
            }
            if (count != 0L) errors += "$name (violations=$count)"
        }

        val integrityRows = query("PRAGMA integrity_check").use { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.moveToNext()) rows += cursor.getString(0)
            rows
        }
        if (integrityRows != listOf("ok")) errors += "sqlite_integrity_check"

        val foreignKeyRows = query("PRAGMA foreign_key_check").use { cursor ->
            var count = 0
            while (cursor.moveToNext()) count++
            count
        }
        if (foreignKeyRows != 0) errors += "sqlite_foreign_key_check (violations=$foreignKeyRows)"

        check(
            "unsupported_movement_type",
            """SELECT COUNT(*) FROM stock_movements
               WHERE type NOT IN ('OPENING','PURCHASE','SALE','SALE_CANCEL','STOCK_OUT','BATCH_ADJUSTMENT')"""
        )
        check(
            "unsupported_batch_source",
            """SELECT COUNT(*) FROM batches WHERE source NOT IN ('PURCHASE','OPENING')"""
        )
        check(
            "non_box_item_factor",
            "SELECT COUNT(*) FROM items WHERE stripsPerBox IS NOT NULL"
        )
        check(
            "non_box_purchase_line",
            "SELECT COUNT(*) FROM purchase_lines WHERE baseUnitsPerBox <> 1"
        )
        check(
            "non_box_batch",
            "SELECT COUNT(*) FROM batches WHERE baseUnitsPerBox <> 1 OR qtySupplierReturned <> 0 OR isSellable <> 1 OR parentBatchId IS NOT NULL"
        )
        check(
            "non_box_sale_line",
            """SELECT COUNT(*) FROM sales_lines
               WHERE unitType <> 'BOX' OR stripsPerBoxFrozen <> 1
                  OR qty <= 0 OR baseQty <> qty"""
        )

        check(
            "sale_invoice_state_or_timing",
            """SELECT COUNT(*) FROM sales_invoices
               WHERE (status = 'PENDING' AND
                      (confirmedAt IS NOT NULL OR cancelledAt IS NOT NULL OR cancelReason IS NOT NULL))
                  OR (status = 'CONFIRMED' AND
                      (confirmedAt IS NULL OR cancelledAt IS NOT NULL OR cancelReason IS NOT NULL))
                  OR (status = 'CANCELLED' AND
                      (confirmedAt IS NULL OR cancelledAt IS NULL))
                  OR (status IN ('CONFIRMED','CANCELLED') AND
                      NOT EXISTS(SELECT 1 FROM sales_lines l WHERE l.saleId = sales_invoices.saleId))
                  OR status NOT IN ('PENDING','CONFIRMED','CANCELLED')
                  OR (confirmedAt IS NOT NULL AND confirmedAt < 0)
                  OR (cancelledAt IS NOT NULL AND cancelledAt < confirmedAt)"""
        )
        check(
            "purchase_invoice_state_or_timing",
            """SELECT COUNT(*) FROM purchase_invoices
               WHERE (status = 'DRAFT' AND confirmedAt IS NOT NULL)
                  OR (status = 'CONFIRMED' AND confirmedAt IS NULL)
                  OR status NOT IN ('DRAFT','CONFIRMED','CANCELLED')
                  OR (confirmedAt IS NOT NULL AND confirmedAt < 0)"""
        )
        check(
            "sale_line_totals",
            """SELECT COUNT(*) FROM sales_invoices i
               WHERE i.grossTotal <> COALESCE((
                       SELECT SUM(l.unitPrice * l.qty) FROM sales_lines l WHERE l.saleId = i.saleId
                     ), 0)
                  OR i.discountTotal <> COALESCE((
                       SELECT SUM(l.lineDiscount) FROM sales_lines l WHERE l.saleId = i.saleId
                     ), 0)
                  OR i.netTotal <> COALESCE((
                       SELECT SUM(l.lineTotal) FROM sales_lines l WHERE l.saleId = i.saleId
                     ), 0)
                  OR i.grossTotal < 0 OR i.discountTotal < 0 OR i.netTotal < 0"""
        )
        check(
            "sale_line_values",
            """SELECT COUNT(*) FROM sales_lines
               WHERE qty <= 0 OR unitPrice < 0 OR lineDiscount < 0 OR lineTotal < 0
                  OR lineTotal <> unitPrice * qty - lineDiscount"""
        )
        check(
            "pending_sale_has_postings",
            """SELECT COUNT(*) FROM sales_invoices i
               WHERE i.status = 'PENDING' AND (
                 EXISTS(SELECT 1 FROM sale_allocations a
                        JOIN sales_lines l ON l.lineId = a.lineId WHERE l.saleId = i.saleId)
                 OR EXISTS(SELECT 1 FROM stock_movements m
                           WHERE m.saleId = i.saleId AND m.type IN ('SALE','SALE_CANCEL'))
               )"""
        )
        check(
            "confirmed_sale_allocation_totals",
            """SELECT COUNT(*) FROM sales_lines l
               JOIN sales_invoices i ON i.saleId = l.saleId
               WHERE i.status IN ('CONFIRMED','CANCELLED')
                 AND (COALESCE((SELECT SUM(a.qtyBase) FROM sale_allocations a
                                WHERE a.lineId = l.lineId), 0) <> l.qty
                   OR COALESCE((SELECT SUM(a.revenueFrozen) FROM sale_allocations a
                                WHERE a.lineId = l.lineId), 0) <> l.lineTotal)"""
        )
        val hasReferenceCostColumn = query("PRAGMA table_info(sale_allocations)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == "referenceCostFrozen") found = true
            }
            found
        }
        if (hasReferenceCostColumn) {
            check(
                "sale_reference_cost_snapshot_mismatch",
                """SELECT COUNT(*) FROM sale_allocations a JOIN batches b ON b.batchId=a.batchId
                   LEFT JOIN purchase_lines p ON p.lineId=b.purchaseLineId
                   WHERE a.qtyBase<=0 OR a.costFrozen<0 OR a.referenceCostFrozen<0
                      OR (b.source='PURCHASE' AND (p.lineId IS NULL OR p.unitPurchasePrice<0
                        OR p.unitPurchasePrice>CAST('9223372036854775807' AS INTEGER)/a.qtyBase
                        OR a.referenceCostFrozen<>p.unitPurchasePrice*a.qtyBase))
                      OR (b.source='OPENING' AND a.referenceCostFrozen<>a.costFrozen)
                      OR b.source NOT IN ('PURCHASE','OPENING')"""
            )
        }
        check(
            "sale_allocation_without_matching_movement",
            """SELECT COUNT(*) FROM sale_allocations a
               JOIN sales_lines l ON l.lineId = a.lineId
               JOIN sales_invoices i ON i.saleId = l.saleId
               LEFT JOIN stock_movements m ON m.allocId = a.allocId AND m.type = 'SALE'
               WHERE i.status IN ('CONFIRMED','CANCELLED')
                 AND (m.movementId IS NULL OR m.saleId <> i.saleId
                   OR m.invoiceRef <> i.displayNo OR m.batchId <> a.batchId
                   OR m.itemId <> l.itemId OR m.qtyDelta <> -a.qtyBase
                   OR m.costDelta <> -a.costFrozen)"""
        )
        check(
            "sale_movement_without_allocation",
            """SELECT COUNT(*) FROM stock_movements m
               LEFT JOIN sale_allocations a ON a.allocId = m.allocId
               LEFT JOIN sales_lines l ON l.lineId = a.lineId
               LEFT JOIN sales_invoices i ON i.saleId = l.saleId
               WHERE m.type = 'SALE' AND (
                 a.allocId IS NULL OR i.saleId IS NULL OR i.saleId <> m.saleId
                 OR i.displayNo <> m.invoiceRef OR a.batchId <> m.batchId
                 OR l.itemId <> m.itemId OR m.qtyDelta <> -a.qtyBase
                 OR m.costDelta <> -a.costFrozen)"""
        )
        check(
            "sale_movement_timestamp_mismatch",
            """SELECT COUNT(*) FROM stock_movements m
               JOIN sales_invoices i ON i.saleId = m.saleId
               WHERE m.type = 'SALE' AND m.movementDate <> i.confirmedAt"""
        )
        check(
            "sale_cancel_reversal_mismatch",
            """SELECT COUNT(*) FROM stock_movements s
               JOIN sales_invoices i ON i.saleId = s.saleId
               LEFT JOIN stock_movements r ON r.type = 'SALE_CANCEL'
                 AND r.reversesMovementId = s.movementId
               WHERE s.type = 'SALE' AND (
                 (i.status = 'CANCELLED' AND (
                    r.movementId IS NULL OR r.saleId <> s.saleId
                    OR r.invoiceRef <> s.invoiceRef OR r.batchId <> s.batchId
                    OR r.itemId <> s.itemId OR r.qtyDelta <> -s.qtyDelta
                    OR r.costDelta <> -s.costDelta OR r.reason IS NOT i.cancelReason
                    OR r.movementDate <> i.cancelledAt
                 ))
                 OR (i.status <> 'CANCELLED' AND r.movementId IS NOT NULL)
               )"""
        )
        check(
            "orphan_or_duplicate_sale_cancel",
            """SELECT COUNT(*) FROM stock_movements r
               WHERE r.type = 'SALE_CANCEL' AND (
                 r.reversesMovementId IS NULL
                 OR NOT EXISTS(SELECT 1 FROM stock_movements s
                               WHERE s.movementId = r.reversesMovementId
                                 AND s.type = 'SALE' AND s.saleId = r.saleId
                                 AND s.qtyDelta = -r.qtyDelta AND s.costDelta = -r.costDelta)
                 OR (SELECT COUNT(*) FROM stock_movements r2
                     WHERE r2.reversesMovementId = r.reversesMovementId) <> 1
               )"""
        )

        check(
            "purchase_line_values",
            """SELECT COUNT(*) FROM purchase_lines p
               JOIN purchase_invoices i ON i.purchaseId = p.purchaseId
               WHERE p.baseUnitsPerBox <> 1 OR p.paidBoxes < 0 OR p.freeBoxes < 0
                  OR p.unitPurchasePrice < 0 OR p.lineTotal < 0 OR p.lineDiscount <> 0
                  OR (i.status = 'CONFIRMED' AND (
                      p.paidBoxes + p.freeBoxes <= 0
                      OR p.paidQty <> p.paidBoxes OR p.freeQty <> p.freeBoxes
                      OR p.lineTotal <> p.paidBoxes * p.unitPurchasePrice
                  ))"""
        )
        check(
            "purchase_invoice_total",
            """SELECT COUNT(*) FROM purchase_invoices i
               WHERE i.status = 'CONFIRMED'
                 AND (NOT EXISTS(SELECT 1 FROM purchase_lines p0 WHERE p0.purchaseId = i.purchaseId)
                      OR i.generalDiscount <> 0 OR
                      i.netTotal <> COALESCE((SELECT SUM(p.lineTotal) FROM purchase_lines p
                                              WHERE p.purchaseId = i.purchaseId), 0))"""
        )
        check(
            "purchase_posting_mismatch",
            """SELECT COUNT(*) FROM purchase_lines p
               JOIN purchase_invoices i ON i.purchaseId = p.purchaseId
               LEFT JOIN batches b ON b.purchaseLineId = p.lineId
               LEFT JOIN stock_movements m ON m.batchId = b.batchId AND m.type = 'PURCHASE'
               WHERE (i.status = 'DRAFT' AND (b.batchId IS NOT NULL OR m.movementId IS NOT NULL))
                  OR (i.status = 'CONFIRMED' AND (
                     b.batchId IS NULL OR m.movementId IS NULL
                     OR b.source <> 'PURCHASE' OR b.itemId <> p.itemId
                     OR b.qtyReceived <> p.paidBoxes + p.freeBoxes
                     OR m.qtyDelta <> b.qtyReceived OR m.costDelta <> p.lineTotal
                     OR m.invoiceRef <> 'PUR-' || i.purchaseId
                  ))"""
        )
        check(
            "purchase_duplicate_batch_or_movement",
            """SELECT COUNT(*) FROM purchase_lines p
               JOIN purchase_invoices i ON i.purchaseId = p.purchaseId
               WHERE i.status = 'CONFIRMED' AND (
                 (SELECT COUNT(*) FROM batches b WHERE b.purchaseLineId = p.lineId) <> 1
                 OR (SELECT COUNT(*) FROM batches b
                     JOIN stock_movements m ON m.batchId = b.batchId AND m.type = 'PURCHASE'
                     WHERE b.purchaseLineId = p.lineId) <> 1
               )"""
        )

        check(
            "batch_balance_bounds",
            """SELECT COUNT(*) FROM batches b
               WHERE b.qtyReceived <= 0 OR b.qtyRemaining < 0
                  OR b.costRemaining < 0
                  OR (b.qtyRemaining = 0 AND b.costRemaining <> 0)
                  OR b.costRemaining > COALESCE((
                    SELECT SUM(m.costDelta) FROM stock_movements m
                    WHERE m.batchId = b.batchId
                      AND m.type IN ('OPENING','PURCHASE','BATCH_ADJUSTMENT')
                      AND m.costDelta > 0
                  ), 0)"""
        )
        check(
            "batch_ledger_quantity_mismatch",
            """SELECT COUNT(*) FROM batches b
               WHERE b.qtyRemaining <> COALESCE((
                 SELECT SUM(m.qtyDelta) FROM stock_movements m WHERE m.batchId = b.batchId
               ), 0)"""
        )
        check(
            "batch_ledger_cost_mismatch",
            """SELECT COUNT(*) FROM batches b
               WHERE b.costRemaining <> COALESCE((
                 SELECT SUM(m.costDelta) FROM stock_movements m WHERE m.batchId = b.batchId
               ), 0)"""
        )
        check(
            "opening_batch_movement_mismatch",
            """SELECT COUNT(*) FROM batches b
               WHERE b.source = 'OPENING' AND (
                 b.purchaseLineId IS NOT NULL OR b.parentBatchId IS NOT NULL
                 OR (SELECT COUNT(*) FROM stock_movements m
                     WHERE m.batchId = b.batchId AND m.type = 'OPENING') <> 1
                 OR b.qtyReceived <> COALESCE((SELECT SUM(m.qtyDelta) FROM stock_movements m
                                               WHERE m.batchId = b.batchId AND m.type = 'OPENING'), 0)
               )"""
        )
        check(
            "purchase_batch_movement_mismatch",
            """SELECT COUNT(*) FROM batches b
               WHERE b.source = 'PURCHASE' AND (
                 b.purchaseLineId IS NULL OR b.parentBatchId IS NOT NULL
                 OR (SELECT COUNT(*) FROM stock_movements m
                     WHERE m.batchId = b.batchId AND m.type = 'PURCHASE') <> 1
               )"""
        )
        check(
            "stock_out_movement_invalid",
            """SELECT COUNT(*) FROM stock_movements m
               WHERE m.type = 'STOCK_OUT' AND (
                 m.batchId IS NULL OR m.qtyDelta >= 0 OR m.costDelta > 0
                 OR m.reason IS NULL OR m.reason NOT IN ('EXPIRED','DAMAGED','ENTRY_ERROR')
                 OR m.saleId IS NOT NULL OR m.allocId IS NOT NULL
                 OR m.invoiceRef IS NOT NULL OR m.reversesMovementId IS NOT NULL
                 OR NOT EXISTS(SELECT 1 FROM batches b
                               WHERE b.batchId = m.batchId AND b.itemId = m.itemId
                                 AND b.source IN ('PURCHASE','OPENING'))
               )"""
        )
        check(
            "movement_link_shape_invalid",
            """SELECT COUNT(*) FROM stock_movements m
               WHERE m.batchId IS NULL OR m.qtyDelta = 0
                  OR (m.type = 'OPENING' AND (
                        m.qtyDelta <= 0 OR m.costDelta < 0
                        OR m.saleId IS NOT NULL OR m.allocId IS NOT NULL
                        OR m.invoiceRef IS NOT NULL OR m.reversesMovementId IS NOT NULL
                        OR m.customerReturnId IS NOT NULL OR m.purchaseCorrectionLineId IS NOT NULL
                        OR NOT EXISTS(SELECT 1 FROM batches b WHERE b.batchId = m.batchId
                                      AND b.source = 'OPENING' AND b.itemId = m.itemId)))
                  OR (m.type = 'PURCHASE' AND (
                        m.qtyDelta <= 0 OR m.costDelta < 0 OR m.invoiceRef IS NULL
                        OR m.saleId IS NOT NULL OR m.allocId IS NOT NULL
                        OR m.reversesMovementId IS NOT NULL
                        OR m.customerReturnId IS NOT NULL OR m.purchaseCorrectionLineId IS NOT NULL
                        OR NOT EXISTS(SELECT 1 FROM batches b WHERE b.batchId = m.batchId
                                      AND b.source = 'PURCHASE' AND b.itemId = m.itemId)))
                  OR (m.type = 'SALE' AND (
                        m.qtyDelta >= 0 OR m.costDelta > 0
                        OR m.saleId IS NULL OR m.allocId IS NULL OR m.invoiceRef IS NULL
                        OR m.reversesMovementId IS NOT NULL
                        OR m.customerReturnId IS NOT NULL OR m.purchaseCorrectionLineId IS NOT NULL))
                  OR (m.type = 'SALE_CANCEL' AND (
                        m.qtyDelta <= 0 OR m.costDelta < 0
                        OR m.saleId IS NULL OR m.allocId IS NOT NULL
                        OR m.invoiceRef IS NULL OR m.reversesMovementId IS NULL
                        OR m.customerReturnId IS NOT NULL OR m.purchaseCorrectionLineId IS NOT NULL))
                  OR (m.type = 'STOCK_OUT' AND (
                        m.qtyDelta >= 0 OR m.costDelta > 0 OR m.reason IS NULL
                        OR m.saleId IS NOT NULL OR m.allocId IS NOT NULL
                        OR m.invoiceRef IS NOT NULL OR m.reversesMovementId IS NOT NULL
                        OR m.customerReturnId IS NOT NULL OR m.purchaseCorrectionLineId IS NOT NULL))
                  OR (m.type = 'BATCH_ADJUSTMENT' AND (
                        (m.qtyDelta > 0 AND m.costDelta < 0)
                        OR (m.qtyDelta < 0 AND m.costDelta > 0)
                        OR m.reason IS NOT 'MANUAL_BATCH_EDIT'
                        OR m.saleId IS NOT NULL OR m.allocId IS NOT NULL
                        OR m.invoiceRef IS NOT NULL OR m.reversesMovementId IS NOT NULL
                        OR m.customerReturnId IS NOT NULL OR m.purchaseCorrectionLineId IS NOT NULL))"""
        )

        check(
            "supplier_entry_values",
            """SELECT COUNT(*) FROM supplier_entries
               WHERE type NOT IN ('OPENING','PAYMENT','RECEIPT')
                  OR status NOT IN ('ACTIVE','CANCELLED')
                  OR (type = 'PAYMENT' AND amount < 0)
                  OR (status = 'CANCELLED' AND
                      (cancelReason IS NULL OR cancelledAt IS NULL))
                  OR (status = 'ACTIVE' AND
                      (cancelReason IS NOT NULL OR cancelledAt IS NOT NULL))"""
        )
        check(
            "unsupported_active_supplier_receipt",
            "SELECT COUNT(*) FROM supplier_entries WHERE type = 'RECEIPT' AND status = 'ACTIVE'"
        )
        check(
            "duplicate_active_supplier_opening",
            """SELECT COUNT(*) FROM (
                 SELECT supplierId FROM supplier_entries
                 WHERE type = 'OPENING' AND status = 'ACTIVE'
                 GROUP BY supplierId HAVING COUNT(*) > 1
               )"""
        )
        check(
            "negative_confirmed_purchase_or_supplier_payment",
            """SELECT
                 (SELECT COUNT(*) FROM purchase_invoices WHERE status = 'CONFIRMED' AND netTotal < 0)
                 + (SELECT COUNT(*) FROM supplier_entries
                    WHERE type = 'PAYMENT' AND status = 'ACTIVE' AND amount < 0)"""
        )

        // Schema 11 backups remain valid during restore/rollback and do not have expenseId.
        val hasExpenseLink = query("PRAGMA table_info(cash_entries)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            var found = false
            while (cursor.moveToNext()) {
                if (nameIndex >= 0 && cursor.getString(nameIndex) == "expenseId") found = true
            }
            found
        }
        if (hasExpenseLink) {
            check(
                "expense_cash_link_invalid",
                """SELECT COUNT(*) FROM cash_entries c
                   LEFT JOIN expenses e ON e.expenseId = c.expenseId
                   WHERE c.expenseId IS NOT NULL AND (
                     e.expenseId IS NULL OR c.type <> 'CASH_OUT' OR c.amount <> e.amount
                     OR (e.status = 'ACTIVE' AND c.status <> 'ACTIVE')
                     OR (e.status = 'CANCELLED' AND c.status <> 'CANCELLED')
                   )"""
            )
        }

        check(
            "customer_returns_not_supported",
            "SELECT COUNT(*) FROM customer_returns"
        )

        return Result(errors.distinct())
    }
}
