package com.example.myapplication.data.v9.db

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The single authoritative persistent-trigger set for the V9 Pilot.
 * Quantities are boxes only. Legacy conversion columns remain in Schema 11,
 * but any non-box representation is rejected at the SQL boundary.
 */
object DatabaseTriggersV9 {
    private const val PURCHASE_LINE_POSTED_IMMUTABLE_TRIGGER_NAME = "trg_v9_purchase_line_posted_immutable"
    private val purchaseLinePostedImmutableTrigger = """CREATE TRIGGER trg_v9_purchase_line_posted_immutable
           BEFORE UPDATE ON purchase_lines
           WHEN COALESCE((SELECT status FROM purchase_invoices WHERE purchaseId = OLD.purchaseId), '') <> 'DRAFT'
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_IMMUTABLE'); END"""

    val TRIGGERS: List<String> = listOf(
        // Stock ledger is append-only.
        """CREATE TRIGGER trg_v9_movements_no_update BEFORE UPDATE ON stock_movements
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_MOVEMENT_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_movements_no_delete BEFORE DELETE ON stock_movements
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_MOVEMENT_IMMUTABLE'); END""",

        // Batch balances and lifetime.
        """CREATE TRIGGER trg_v9_batches_no_negative_insert BEFORE INSERT ON batches
           WHEN NEW.qtyReceived <= 0 OR NEW.qtyRemaining < 0 OR NEW.costRemaining < 0
             OR NEW.qtyRemaining > NEW.qtyReceived
             OR (NEW.qtyRemaining = 0 AND NEW.costRemaining <> 0)
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_BALANCE_INVALID'); END""",
        """CREATE TRIGGER trg_v9_batches_balance_bounds BEFORE UPDATE ON batches
           WHEN NEW.qtyRemaining < 0 OR NEW.costRemaining < 0
             OR (NEW.qtyRemaining = 0 AND NEW.costRemaining <> 0)
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_BALANCE_INVALID'); END""",
        """CREATE TRIGGER trg_v9_batches_no_delete BEFORE DELETE ON batches
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_RECORD_DELETE_NOT_ALLOWED'); END""",
        """CREATE TRIGGER trg_v9_batches_qty_received_immutable
           BEFORE UPDATE OF qtyReceived ON batches
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_QTY_RECEIVED_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_batches_sellable_immutable
           BEFORE UPDATE OF isSellable ON batches
           WHEN NEW.isSellable IS NOT OLD.isSellable
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_SELLABLE_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_batch_supplier_return_forbidden
           BEFORE UPDATE OF qtySupplierReturned ON batches
           WHEN NEW.qtySupplierReturned <> 0
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_RETURN_UNSUPPORTED'); END""",
        """CREATE TRIGGER trg_v9_batches_box_snapshot_immutable
           BEFORE UPDATE OF baseUnitsPerBox, itemId, source, purchaseLineId ON batches
           WHEN NEW.baseUnitsPerBox IS NOT OLD.baseUnitsPerBox
             OR NEW.itemId IS NOT OLD.itemId OR NEW.source IS NOT OLD.source
             OR NEW.purchaseLineId IS NOT OLD.purchaseLineId
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_SNAPSHOT_IMMUTABLE'); END""",

        // In V9 Pilot, the legacy item conversion field must remain empty.
        """CREATE TRIGGER trg_v9_items_box_only_insert BEFORE INSERT ON items
           WHEN NEW.stripsPerBox IS NOT NULL
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BOX_ONLY'); END""",
        """CREATE TRIGGER trg_v9_items_box_only_update BEFORE UPDATE OF stripsPerBox ON items
           WHEN NEW.stripsPerBox IS NOT NULL
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BOX_ONLY'); END""",

        // Sales invoice state machine: PENDING -> CONFIRMED -> CANCELLED.
        """CREATE TRIGGER trg_v9_sales_initial_state BEFORE INSERT ON sales_invoices
           WHEN NEW.status <> 'PENDING' OR NEW.confirmedAt IS NOT NULL
             OR NEW.cancelledAt IS NOT NULL OR NEW.cancelReason IS NOT NULL
             OR NEW.grossTotal < 0 OR NEW.discountTotal < 0 OR NEW.netTotal < 0
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_SALE_INITIAL_STATE'); END""",
        """CREATE TRIGGER trg_v9_sales_state_transition
           BEFORE UPDATE OF status, confirmedAt, cancelledAt, cancelReason ON sales_invoices
           WHEN
             (OLD.status = 'PENDING' AND NEW.status = 'CONFIRMED' AND (
                NEW.confirmedAt IS NULL OR NEW.cancelledAt IS NOT NULL OR NEW.cancelReason IS NOT NULL
                OR NOT EXISTS(SELECT 1 FROM sales_lines l0 WHERE l0.saleId = OLD.saleId)
                OR OLD.grossTotal <> COALESCE((SELECT SUM(l.unitPrice * l.qty)
                                               FROM sales_lines l WHERE l.saleId = OLD.saleId), 0)
                OR OLD.discountTotal <> COALESCE((SELECT SUM(l.lineDiscount)
                                                  FROM sales_lines l WHERE l.saleId = OLD.saleId), 0)
                OR OLD.netTotal <> COALESCE((SELECT SUM(l.lineTotal)
                                             FROM sales_lines l WHERE l.saleId = OLD.saleId), 0)
                OR EXISTS(
                    SELECT 1 FROM sales_lines l WHERE l.saleId = OLD.saleId AND (
                      COALESCE((SELECT SUM(a.qtyBase) FROM sale_allocations a WHERE a.lineId = l.lineId), 0) <> l.qty
                      OR COALESCE((SELECT SUM(a.revenueFrozen) FROM sale_allocations a WHERE a.lineId = l.lineId), 0) <> l.lineTotal
                    )
                )
                OR (SELECT COUNT(*) FROM stock_movements m
                    WHERE m.saleId = OLD.saleId AND m.type = 'SALE')
                   <> (SELECT COUNT(*) FROM sale_allocations a
                       JOIN sales_lines l ON l.lineId = a.lineId WHERE l.saleId = OLD.saleId)
                OR EXISTS(SELECT 1 FROM stock_movements m
                          WHERE m.saleId = OLD.saleId AND m.type = 'SALE'
                            AND m.movementDate <> NEW.confirmedAt)
             ))
             OR
             (OLD.status = 'CONFIRMED' AND NEW.status = 'CANCELLED' AND (
                OLD.confirmedAt IS NULL OR NEW.confirmedAt IS NOT OLD.confirmedAt
                OR NEW.cancelledAt IS NULL OR NEW.cancelledAt < OLD.confirmedAt
                OR NOT EXISTS(SELECT 1 FROM stock_movements s
                              WHERE s.saleId = OLD.saleId AND s.type = 'SALE')
                OR EXISTS(
                    SELECT 1 FROM stock_movements s
                    WHERE s.saleId = OLD.saleId AND s.type = 'SALE'
                      AND NOT EXISTS(
                        SELECT 1 FROM stock_movements r
                        WHERE r.type = 'SALE_CANCEL' AND r.reversesMovementId = s.movementId
                          AND r.saleId = OLD.saleId AND r.invoiceRef = OLD.displayNo
                          AND r.batchId = s.batchId AND r.itemId = s.itemId
                          AND r.qtyDelta = -s.qtyDelta AND r.costDelta = -s.costDelta
                          AND r.movementDate = NEW.cancelledAt
                          AND r.allocId IS NULL AND r.reason IS NEW.cancelReason
                      )
                )
                OR EXISTS(
                    SELECT 1 FROM stock_movements r
                    WHERE r.saleId = OLD.saleId AND r.type = 'SALE_CANCEL'
                      AND (r.reason IS NOT NEW.cancelReason OR r.movementDate IS NOT NEW.cancelledAt OR NOT EXISTS(
                        SELECT 1 FROM stock_movements s
                        WHERE s.movementId = r.reversesMovementId
                          AND s.type = 'SALE' AND s.saleId = OLD.saleId
                      ))
                )
             ))
             OR (NEW.status = OLD.status AND (
                NEW.confirmedAt IS NOT OLD.confirmedAt OR NEW.cancelledAt IS NOT OLD.cancelledAt
                OR NEW.cancelReason IS NOT OLD.cancelReason
             ))
             OR NOT ((OLD.status = 'PENDING' AND NEW.status = 'CONFIRMED')
                  OR (OLD.status = 'CONFIRMED' AND NEW.status = 'CANCELLED')
                  OR NEW.status = OLD.status)
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_SALE_STATE_TRANSITION'); END""",
        """CREATE TRIGGER trg_v9_sales_header_immutable
           BEFORE UPDATE OF displayNo, customerName, prescriptionImageName, grossTotal,
                            discountTotal, netTotal, cartUuid ON sales_invoices
           WHEN OLD.status <> 'PENDING'
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_SALE_HEADER_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_sales_no_delete BEFORE DELETE ON sales_invoices
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_RECORD_DELETE_NOT_ALLOWED'); END""",
        """CREATE TRIGGER trg_v9_sales_lines_no_delete BEFORE DELETE ON sales_lines
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_RECORD_DELETE_NOT_ALLOWED'); END""",
        """CREATE TRIGGER trg_v9_allocations_no_update BEFORE UPDATE ON sale_allocations
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ALLOCATION_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_allocations_no_delete BEFORE DELETE ON sale_allocations
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ALLOCATION_IMMUTABLE'); END""",

        // Purchase drafts can be edited; posted purchases are historical.
        """CREATE TRIGGER trg_v9_purchase_invoice_initial_state BEFORE INSERT ON purchase_invoices
           WHEN NEW.status <> 'DRAFT' OR NEW.confirmedAt IS NOT NULL
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_INITIAL_STATE'); END""",
        """CREATE TRIGGER trg_v9_purchase_state_transition
           BEFORE UPDATE OF status, confirmedAt ON purchase_invoices
           WHEN (OLD.status = 'DRAFT' AND NEW.status = 'CONFIRMED' AND (
                    NEW.confirmedAt IS NULL OR NEW.confirmedAt < 0 OR NEW.generalDiscount <> 0
                    OR NOT EXISTS(SELECT 1 FROM purchase_lines p0 WHERE p0.purchaseId = OLD.purchaseId)
                    OR NEW.netTotal <> COALESCE((SELECT SUM(lineTotal) FROM purchase_lines
                                                 WHERE purchaseId = OLD.purchaseId), 0)
                    OR EXISTS(SELECT 1 FROM purchase_lines p
                              WHERE p.purchaseId = OLD.purchaseId AND (
                                p.paidQty <> p.paidBoxes OR p.freeQty <> p.freeBoxes
                                OR p.lineTotal <> p.paidBoxes * p.unitPurchasePrice
                                OR p.lineDiscount <> 0
                              ))
                    OR EXISTS(
                        SELECT 1 FROM purchase_lines p
                        WHERE p.purchaseId = OLD.purchaseId AND (
                          p.baseUnitsPerBox <> 1
                          OR p.paidBoxes < 0 OR p.freeBoxes < 0
                          OR p.paidBoxes + p.freeBoxes <= 0
                          OR NOT EXISTS(SELECT 1 FROM batches b
                                        WHERE b.purchaseLineId = p.lineId
                                          AND b.source = 'PURCHASE'
                                          AND b.qtyReceived = p.paidBoxes + p.freeBoxes
                                          AND b.costRemaining = p.lineTotal)
                          OR NOT EXISTS(SELECT 1 FROM batches b
                                        JOIN stock_movements m ON m.batchId = b.batchId
                                        WHERE b.purchaseLineId = p.lineId
                                          AND m.type = 'PURCHASE'
                                          AND m.qtyDelta = b.qtyReceived
                                          AND m.costDelta = b.costRemaining
                                          AND m.invoiceRef = 'PUR-' || OLD.purchaseId)
                        )
                    )
                ))
             OR (NEW.status = OLD.status AND NEW.confirmedAt IS NOT OLD.confirmedAt)
             OR NOT (OLD.status = 'DRAFT' AND NEW.status = 'CONFIRMED')
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_STATE_TRANSITION'); END""",
        """CREATE TRIGGER trg_v9_purchase_header_immutable
           BEFORE UPDATE OF supplierId, supplierInvoiceNo, invoiceDate, generalDiscount,
                            requestUuid, createdAt ON purchase_invoices
           WHEN OLD.status <> 'DRAFT'
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_HEADER_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_purchase_line_insert_draft BEFORE INSERT ON purchase_lines
           WHEN COALESCE((SELECT status FROM purchase_invoices WHERE purchaseId = NEW.purchaseId), '') <> 'DRAFT'
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_NOT_DRAFT'); END""",
        """CREATE TRIGGER trg_v9_purchase_line_values_insert BEFORE INSERT ON purchase_lines
           WHEN NEW.baseUnitsPerBox <> 1 OR NEW.paidBoxes < 0 OR NEW.freeBoxes < 0
             OR NEW.paidBoxes + NEW.freeBoxes <= 0 OR NEW.unitPurchasePrice < 0
             OR NEW.lineDiscount <> 0 OR NEW.lineTotal < 0
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_INVALID'); END""",
        """CREATE TRIGGER trg_v9_purchase_line_values_update BEFORE UPDATE ON purchase_lines
           WHEN NEW.baseUnitsPerBox <> 1 OR NEW.paidBoxes < 0 OR NEW.freeBoxes < 0
             OR NEW.paidBoxes + NEW.freeBoxes <= 0 OR NEW.unitPurchasePrice < 0
             OR NEW.lineDiscount <> 0 OR NEW.lineTotal < 0
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_INVALID'); END""",
        """CREATE TRIGGER trg_v9_purchase_invoice_delete_draft BEFORE DELETE ON purchase_invoices
           WHEN OLD.status <> 'DRAFT'
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_DELETE_NOT_ALLOWED'); END""",
        """CREATE TRIGGER trg_v9_purchase_line_delete_draft BEFORE DELETE ON purchase_lines
           WHEN COALESCE((SELECT status FROM purchase_invoices WHERE purchaseId = OLD.purchaseId), '') <> 'DRAFT'
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_DELETE_NOT_ALLOWED'); END""",
        purchaseLinePostedImmutableTrigger,
        """CREATE TRIGGER trg_v9_purchase_line_box_only_insert BEFORE INSERT ON purchase_lines
           WHEN NEW.baseUnitsPerBox <> 1
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BOX_ONLY'); END""",
        """CREATE TRIGGER trg_v9_purchase_line_box_only_update BEFORE UPDATE OF baseUnitsPerBox ON purchase_lines
           WHEN NEW.baseUnitsPerBox <> 1
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BOX_ONLY'); END""",

        // Sale lines are immutable box snapshots.
        """CREATE TRIGGER trg_v9_sales_line_box_only_insert BEFORE INSERT ON sales_lines
           WHEN NEW.unitType <> 'BOX' OR NEW.qty <= 0 OR NEW.stripsPerBoxFrozen <> 1
             OR NEW.baseQty <> NEW.qty OR NEW.unitPrice < 0 OR NEW.lineDiscount < 0
             OR NEW.lineTotal < 0 OR NEW.lineTotal <> NEW.unitPrice * NEW.qty - NEW.lineDiscount
             OR NOT EXISTS(SELECT 1 FROM sales_invoices i
                           WHERE i.saleId = NEW.saleId AND i.status = 'PENDING')
             OR NOT EXISTS(SELECT 1 FROM items i WHERE i.itemId = NEW.itemId AND i.isActive = 1)
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BOX_ONLY'); END""",
        """CREATE TRIGGER trg_v9_sales_line_immutable BEFORE UPDATE ON sales_lines
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_SALE_LINE_IMMUTABLE'); END""",

        // Allocation must belong to a pending invoice and a sellable batch of the same item.
        """CREATE TRIGGER trg_v9_allocation_validate_insert BEFORE INSERT ON sale_allocations
           WHEN NEW.qtyBase <= 0 OR NEW.revenueFrozen < 0 OR NEW.costFrozen < 0
             OR NEW.referenceCostFrozen < 0
             OR NOT EXISTS(
               SELECT 1 FROM sales_lines l
               JOIN sales_invoices i ON i.saleId = l.saleId
               JOIN batches b ON b.batchId = NEW.batchId
               WHERE l.lineId = NEW.lineId AND i.status = 'PENDING'
                 AND b.itemId = l.itemId AND b.isSellable = 1
                 AND b.source IN ('PURCHASE','OPENING') AND b.baseUnitsPerBox = 1
                 AND l.unitType = 'BOX' AND l.stripsPerBoxFrozen = 1
                 AND l.baseQty = l.qty
                 AND ((b.source='PURCHASE' AND EXISTS(SELECT 1 FROM purchase_lines p WHERE p.lineId=b.purchaseLineId
                      AND p.unitPurchasePrice>=0 AND p.unitPurchasePrice<=9223372036854775807/NEW.qtyBase
                      AND NEW.referenceCostFrozen=p.unitPurchasePrice*NEW.qtyBase))
                   OR (b.source='OPENING' AND NEW.referenceCostFrozen=NEW.costFrozen))
             )
             OR NEW.qtyBase > COALESCE((
               SELECT l.qty - COALESCE((SELECT SUM(a.qtyBase) FROM sale_allocations a
                                        WHERE a.lineId = l.lineId), 0)
               FROM sales_lines l WHERE l.lineId = NEW.lineId
             ), -1)
             OR NEW.revenueFrozen > COALESCE((
               SELECT l.lineTotal - COALESCE((SELECT SUM(a.revenueFrozen) FROM sale_allocations a
                                               WHERE a.lineId = l.lineId), 0)
               FROM sales_lines l WHERE l.lineId = NEW.lineId
             ), -1)
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ALLOCATION_INVALID'); END""",

        // Every sale movement must match its frozen allocation exactly.
        """CREATE TRIGGER trg_v9_sale_movement_validate BEFORE INSERT ON stock_movements
           WHEN NEW.type = 'SALE' AND (
             NEW.batchId IS NULL OR NEW.saleId IS NULL OR NEW.invoiceRef IS NULL
             OR NEW.allocId IS NULL OR NEW.qtyDelta >= 0 OR NEW.costDelta > 0
             OR NOT EXISTS(
               SELECT 1 FROM sales_invoices i
               JOIN sales_lines l ON l.saleId = i.saleId
               JOIN sale_allocations a ON a.lineId = l.lineId
               JOIN batches b ON b.batchId = a.batchId
               WHERE i.saleId = NEW.saleId AND i.displayNo = NEW.invoiceRef
                 AND i.status = 'PENDING' AND a.allocId = NEW.allocId
                 AND a.batchId = NEW.batchId AND l.itemId = NEW.itemId
                 AND b.itemId = NEW.itemId AND b.isSellable = 1
                 AND NEW.qtyDelta = -a.qtyBase AND NEW.costDelta = -a.costFrozen
             )
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_SALE_MOVEMENT_INVALID'); END""",
        """CREATE TRIGGER trg_v9_sale_cancel_validate BEFORE INSERT ON stock_movements
           WHEN NEW.type = 'SALE_CANCEL' AND (
             NEW.saleId IS NULL OR NEW.invoiceRef IS NULL OR NEW.batchId IS NULL
             OR NEW.reversesMovementId IS NULL OR NEW.allocId IS NOT NULL
             OR NEW.qtyDelta <= 0 OR NEW.costDelta < 0
             OR NOT EXISTS(SELECT 1 FROM sales_invoices i
                           WHERE i.saleId = NEW.saleId AND i.displayNo = NEW.invoiceRef
                             AND i.status = 'CONFIRMED')
             OR NOT EXISTS(SELECT 1 FROM stock_movements s
                           WHERE s.movementId = NEW.reversesMovementId AND s.type = 'SALE'
                             AND s.saleId = NEW.saleId AND s.invoiceRef = NEW.invoiceRef
                             AND s.batchId = NEW.batchId AND s.itemId = NEW.itemId
                             AND NEW.qtyDelta = -s.qtyDelta AND NEW.costDelta = -s.costDelta)
             OR EXISTS(SELECT 1 FROM stock_movements r
                       WHERE r.reversesMovementId = NEW.reversesMovementId)
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_SALE_CANCEL_INVALID'); END""",

        // Only PURCHASE and OPENING batches exist in the Pilot.
        """CREATE TRIGGER trg_v9_batch_source_validate BEFORE INSERT ON batches
           WHEN NEW.source NOT IN ('PURCHASE','OPENING') OR NEW.baseUnitsPerBox <> 1
             OR NEW.qtySupplierReturned <> 0 OR NEW.isSellable <> 1
             OR (NEW.source = 'PURCHASE' AND (
                  NEW.purchaseLineId IS NULL OR NEW.parentBatchId IS NOT NULL
                  OR NOT EXISTS(SELECT 1 FROM purchase_lines p
                                WHERE p.lineId = NEW.purchaseLineId AND p.itemId = NEW.itemId
                                  AND p.baseUnitsPerBox = 1)
             ))
             OR (NEW.source = 'OPENING' AND (
                  NEW.purchaseLineId IS NOT NULL OR NEW.parentBatchId IS NOT NULL
             ))
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_SOURCE_INVALID'); END""",
        """CREATE TRIGGER trg_v9_opening_movement_validate BEFORE INSERT ON stock_movements
           WHEN NEW.type = 'OPENING' AND (
             NEW.qtyDelta <= 0 OR NEW.batchId IS NULL OR NEW.costDelta < 0
             OR NEW.invoiceRef IS NOT NULL OR NEW.saleId IS NOT NULL
             OR NEW.allocId IS NOT NULL OR NEW.reversesMovementId IS NOT NULL
             OR NOT EXISTS(SELECT 1 FROM batches b WHERE b.batchId = NEW.batchId
                           AND b.source = 'OPENING' AND b.itemId = NEW.itemId)
             OR EXISTS(SELECT 1 FROM stock_movements m
                       WHERE m.batchId = NEW.batchId AND m.type = 'OPENING')
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_OPENING_MOVEMENT_INVALID'); END""",
        """CREATE TRIGGER trg_v9_purchase_movement_validate BEFORE INSERT ON stock_movements
           WHEN NEW.type = 'PURCHASE' AND (
             NEW.qtyDelta <= 0 OR NEW.costDelta < 0 OR NEW.batchId IS NULL
             OR NEW.invoiceRef IS NULL OR NEW.saleId IS NOT NULL
             OR NEW.allocId IS NOT NULL OR NEW.reversesMovementId IS NOT NULL
             OR NOT EXISTS(
               SELECT 1 FROM batches b
               JOIN purchase_lines p ON p.lineId = b.purchaseLineId
               JOIN purchase_invoices i ON i.purchaseId = p.purchaseId
               WHERE b.batchId = NEW.batchId AND b.source = 'PURCHASE'
                 AND b.itemId = NEW.itemId AND b.qtyReceived = NEW.qtyDelta
                 AND b.costRemaining = NEW.costDelta
                 AND i.status = 'DRAFT' AND NEW.invoiceRef = 'PUR-' || i.purchaseId
             )
             OR EXISTS(SELECT 1 FROM stock_movements m
                       WHERE m.batchId = NEW.batchId AND m.type = 'PURCHASE')
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_MOVEMENT_INVALID'); END""",
        """CREATE TRIGGER trg_v9_stock_out_validate BEFORE INSERT ON stock_movements
           WHEN NEW.type = 'STOCK_OUT' AND (
             NEW.batchId IS NULL OR NEW.qtyDelta >= 0 OR NEW.costDelta > 0
             OR NEW.reason IS NULL OR NEW.reason NOT IN ('EXPIRED','DAMAGED','ENTRY_ERROR')
             OR NEW.saleId IS NOT NULL OR NEW.allocId IS NOT NULL
             OR NEW.invoiceRef IS NOT NULL OR NEW.reversesMovementId IS NOT NULL
             OR NOT EXISTS(SELECT 1 FROM batches b
                           WHERE b.batchId = NEW.batchId AND b.itemId = NEW.itemId
                             AND b.source IN ('PURCHASE','OPENING'))
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_STOCK_OUT_INVALID'); END""",
        """CREATE TRIGGER trg_v9_batch_adjustment_validate BEFORE INSERT ON stock_movements
           WHEN NEW.type = 'BATCH_ADJUSTMENT' AND (
             NEW.batchId IS NULL OR NEW.qtyDelta = 0
             OR (NEW.qtyDelta > 0 AND NEW.costDelta < 0)
             OR (NEW.qtyDelta < 0 AND NEW.costDelta > 0)
             OR NEW.reason IS NOT 'MANUAL_BATCH_EDIT'
             OR NEW.saleId IS NOT NULL OR NEW.allocId IS NOT NULL
             OR NEW.invoiceRef IS NOT NULL OR NEW.reversesMovementId IS NOT NULL
             OR NEW.customerReturnId IS NOT NULL OR NEW.purchaseCorrectionLineId IS NOT NULL
             OR NOT EXISTS(SELECT 1 FROM batches b
                           WHERE b.batchId = NEW.batchId AND b.itemId = NEW.itemId
                             AND b.source IN ('PURCHASE','OPENING'))
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_BATCH_ADJUSTMENT_INVALID'); END""",
        /** Each movement must exactly explain the batch balance already written in the same transaction. */
        """CREATE TRIGGER trg_v9_movement_matches_batch_delta BEFORE INSERT ON stock_movements
           WHEN NOT EXISTS(
             SELECT 1 FROM batches b
             WHERE b.batchId = NEW.batchId
               AND NEW.qtyDelta = b.qtyRemaining - COALESCE((
                   SELECT SUM(m.qtyDelta) FROM stock_movements m WHERE m.batchId = b.batchId
               ), 0)
               AND NEW.costDelta = b.costRemaining - COALESCE((
                   SELECT SUM(m.costDelta) FROM stock_movements m WHERE m.batchId = b.batchId
               ), 0)
           )
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_MOVEMENT_BATCH_DELTA_MISMATCH'); END""",
        """CREATE TRIGGER trg_v9_movement_link_shape BEFORE INSERT ON stock_movements
           WHEN NEW.batchId IS NULL OR NEW.qtyDelta = 0
             OR (NEW.type IN ('OPENING','PURCHASE','STOCK_OUT') AND (
                  NEW.saleId IS NOT NULL OR NEW.allocId IS NOT NULL
                  OR NEW.reversesMovementId IS NOT NULL
                  OR NEW.customerReturnId IS NOT NULL
                  OR NEW.purchaseCorrectionLineId IS NOT NULL
             ))
             OR (NEW.type = 'SALE' AND (
                  NEW.saleId IS NULL OR NEW.allocId IS NULL OR NEW.invoiceRef IS NULL
                  OR NEW.reversesMovementId IS NOT NULL
                  OR NEW.customerReturnId IS NOT NULL
                  OR NEW.purchaseCorrectionLineId IS NOT NULL
             ))
             OR (NEW.type = 'SALE_CANCEL' AND (
                  NEW.saleId IS NULL OR NEW.allocId IS NOT NULL
                  OR NEW.invoiceRef IS NULL OR NEW.reversesMovementId IS NULL
                  OR NEW.customerReturnId IS NOT NULL
                  OR NEW.purchaseCorrectionLineId IS NOT NULL
             ))
             OR (NEW.type = 'BATCH_ADJUSTMENT' AND (
                  NEW.reason IS NOT 'MANUAL_BATCH_EDIT'
                  OR NEW.saleId IS NOT NULL OR NEW.allocId IS NOT NULL
                  OR NEW.invoiceRef IS NOT NULL OR NEW.reversesMovementId IS NOT NULL
                  OR NEW.customerReturnId IS NOT NULL
                  OR NEW.purchaseCorrectionLineId IS NOT NULL
             ))
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_MOVEMENT_LINK_INVALID'); END""",
        """CREATE TRIGGER trg_v9_movement_type_pilot BEFORE INSERT ON stock_movements
           WHEN NEW.type NOT IN ('OPENING','PURCHASE','SALE','SALE_CANCEL','STOCK_OUT','BATCH_ADJUSTMENT')
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_MOVEMENT_TYPE_UNSUPPORTED'); END""",

        // Generic item history is append-only; do not constrain it to a retired unit field.
        """CREATE TRIGGER trg_v9_item_changes_no_update BEFORE UPDATE ON item_changes
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ITEM_CHANGE_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_item_changes_no_delete BEFORE DELETE ON item_changes
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ITEM_CHANGE_IMMUTABLE'); END""",
        """CREATE TRIGGER trg_v9_items_no_delete_after_history BEFORE DELETE ON items
           WHEN EXISTS(SELECT 1 FROM item_changes WHERE itemId = OLD.itemId)
             OR EXISTS(SELECT 1 FROM batches WHERE itemId = OLD.itemId)
             OR EXISTS(SELECT 1 FROM purchase_lines WHERE itemId = OLD.itemId)
             OR EXISTS(SELECT 1 FROM sales_lines WHERE itemId = OLD.itemId)
             OR EXISTS(SELECT 1 FROM stock_movements WHERE itemId = OLD.itemId)
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ITEM_DELETE_NOT_ALLOWED'); END""",

        // Returns and purchase corrections are outside Pilot V1.
        """CREATE TRIGGER trg_v9_customer_returns_rejected BEFORE INSERT ON customer_returns
           BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_CUSTOMER_RETURNS_UNSUPPORTED'); END"""
    )

    private val triggerNameRegex =
        Regex("(?i)^\\s*CREATE\\s+TRIGGER\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([A-Za-z0-9_]+)")

    private fun triggerName(sql: String): String =
        triggerNameRegex.find(sql)?.groupValues?.get(1)
            ?: error("Invalid V9 trigger definition: missing trigger name")

    private fun normalizeSql(sql: String): String = sql
        .replace(Regex("(?i)\\bIF\\s+NOT\\s+EXISTS\\b"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .removeSuffix(";")

    /**
     * Room migrations are trusted schema maintenance and may need to normalize historical
     * purchase-line fields. Temporarily suspend only the canonical posted-line guard, then
     * restore its exact definition before the migration transaction can commit.
     *
     * If the guard is absent, it remains absent until the normal post-migration trigger
     * reconciliation installs the complete current trigger set.
     */
    fun <T> withPostedPurchaseLineImmutabilitySuspended(
        db: SupportSQLiteDatabase,
        migration: () -> T
    ): T {
        val existingSql = db.query(
            "SELECT sql FROM sqlite_master WHERE type = 'trigger' AND name = ?",
            arrayOf(PURCHASE_LINE_POSTED_IMMUTABLE_TRIGGER_NAME)
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

        if (existingSql != null) {
            check(normalizeSql(existingSql) == normalizeSql(purchaseLinePostedImmutableTrigger)) {
                "Unexpected posted purchase-line trigger definition"
            }
            db.execSQL("DROP TRIGGER $PURCHASE_LINE_POSTED_IMMUTABLE_TRIGGER_NAME")
        }

        return try {
            migration()
        } finally {
            if (existingSql != null) db.execSQL(existingSql)
        }
    }

    /**
     * Repairs missing/changed known triggers atomically. Unknown persistent triggers
     * are never silently removed; they block startup for diagnosis.
     */
    fun ensureTriggers(db: SupportSQLiteDatabase) {
        val expected = TRIGGERS.associateBy(::triggerName)
        check(expected.size == TRIGGERS.size) { "Duplicate V9 trigger name" }

        db.beginTransaction()
        try {
            val existing = readTriggers(db)
            val unknown = existing.keys - expected.keys
            check(unknown.isEmpty()) { "Unexpected persistent V9 triggers: ${unknown.sorted()}" }

            expected.forEach { (name, sql) ->
                val actual = existing[name]
                if (actual == null || normalizeSql(actual) != normalizeSql(sql)) {
                    db.execSQL("DROP TRIGGER IF EXISTS $name")
                    db.execSQL(sql)
                }
            }

            val verified = readTriggers(db)
            check(verified.keys == expected.keys) { "V9 trigger set verification failed" }
            expected.forEach { (name, sql) ->
                check(normalizeSql(verified.getValue(name)) == normalizeSql(sql)) {
                    "V9 trigger definition verification failed: $name"
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Same registry and policy for the pre-Room SQLite startup path. */
    fun ensureTriggers(db: SQLiteDatabase) {
        val expected = TRIGGERS.associateBy(::triggerName)
        check(expected.size == TRIGGERS.size) { "Duplicate V9 trigger name" }

        db.beginTransaction()
        try {
            val existing = linkedMapOf<String, String>()
            db.rawQuery(
                """SELECT name, sql FROM sqlite_master
                   WHERE type = 'trigger' AND name NOT LIKE 'sqlite_%'""",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    existing[cursor.getString(0)] = cursor.getString(1)
                }
            }

            val unknown = existing.keys - expected.keys
            check(unknown.isEmpty()) { "Unexpected persistent V9 triggers: ${unknown.sorted()}" }

            expected.forEach { (name, sql) ->
                val actual = existing[name]
                if (actual == null || normalizeSql(actual) != normalizeSql(sql)) {
                    db.execSQL("DROP TRIGGER IF EXISTS $name")
                    db.execSQL(sql)
                }
            }

            val verified = linkedMapOf<String, String>()
            db.rawQuery(
                """SELECT name, sql FROM sqlite_master
                   WHERE type = 'trigger' AND name NOT LIKE 'sqlite_%'""",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    verified[cursor.getString(0)] = cursor.getString(1)
                }
            }
            check(verified.keys == expected.keys) { "V9 trigger set verification failed" }
            expected.forEach { (name, sql) ->
                check(normalizeSql(verified.getValue(name)) == normalizeSql(sql)) {
                    "V9 trigger definition verification failed: $name"
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun readTriggers(db: SupportSQLiteDatabase): Map<String, String> {
        val result = linkedMapOf<String, String>()
        db.query(
            """SELECT name, sql FROM sqlite_master
               WHERE type = 'trigger' AND name NOT LIKE 'sqlite_%'"""
        ).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val sqlIndex = cursor.getColumnIndexOrThrow("sql")
            while (cursor.moveToNext()) result[cursor.getString(nameIndex)] = cursor.getString(sqlIndex)
        }
        return result
    }
}
