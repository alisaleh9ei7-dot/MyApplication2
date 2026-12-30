package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
class PurchaseDraftAndSupplierSetupV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "purchase_draft_supplier_setup_v9_test.db"
    private var db: PharmacyDatabaseV9? = null
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() {
        DatabaseReadinessGate.markReadyForTests()
    }

    @After
    fun tearDown() {
        db?.close()
        db = null
        context.deleteDatabase(dbName)
        DatabaseReadinessGate.resetForTests()
    }

    @Test
    fun supplierCreationWithOpeningBalance_isAtomicAndIncludedInBalance() = runBlocking {
        val database = newDatabase()
        val service = SupplierSetupServiceV9(
            database,
            FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        )

        val result = service.create(
            SupplierSetupDraftV9(
                name = "  Main Supplier  ",
                phone = "  012345  ",
                notes = "  Main account  ",
                openingBalance = 5_000L
            )
        )
        assertTrue(result is SupplierSetupResultV9.Created)
        val created = result as SupplierSetupResultV9.Created
        assertTrue(created.openingEntryId != null)

        val supplier = database.supplierDao().getSupplier(created.supplierId)
        requireNotNull(supplier)
        assertEquals("Main Supplier", supplier.name)
        assertEquals("012345", supplier.phone)
        assertEquals("Main account", supplier.notes)

        val opening = database.supplierDao().getEntry(created.openingEntryId!!)
        requireNotNull(opening)
        assertEquals("OPENING", opening.type.name)
        assertEquals(5_000L, opening.amount)
        assertEquals(now, opening.entryDate)

        val balance = SupplierPaymentServiceV9(database).getBalance(created.supplierId)
        assertTrue(balance is SupplierPaymentResultV9.Balance)
        assertEquals(5_000L, (balance as SupplierPaymentResultV9.Balance).value.balance)

        assertEquals(
            SupplierSetupResultV9.DuplicateName,
            service.create(SupplierSetupDraftV9(name = "Main Supplier"))
        )
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM suppliers"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM supplier_entries WHERE type = 'OPENING'"))
    }

    @Test
    fun supplierAndOpeningEntry_rollBackTogetherWhenOpeningInsertFails() = runBlocking {
        val database = newDatabase()
        database.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER test_reject_supplier_opening
               BEFORE INSERT ON supplier_entries WHEN NEW.type = 'OPENING'
               BEGIN SELECT RAISE(ABORT, 'intentional opening-entry failure'); END"""
        )

        var failed = false
        try {
            SupplierSetupServiceV9(
                database,
                FixedAppClock(now, TimeZone.getTimeZone("UTC"))
            ).create(SupplierSetupDraftV9(name = "Atomic Supplier", openingBalance = 900L))
        } catch (_: Throwable) {
            failed = true
        }

        assertTrue("Expected injected opening-entry failure", failed)
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM suppliers WHERE name = 'Atomic Supplier'"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM supplier_entries WHERE type = 'OPENING'"))
    }

    @Test
    fun supplierUpdateChangesOnlyBasicFieldsAndPreservesLedgerAndBalance() = runBlocking {
        val database = newDatabase()
        val setup = SupplierSetupServiceV9(database, FixedAppClock(now))
        val created = setup.create(
            SupplierSetupDraftV9(name = "Original Supplier", openingBalance = 5_000L)
        ) as SupplierSetupResultV9.Created
        val supplierId = created.supplierId
        val original = requireNotNull(database.supplierDao().getSupplier(supplierId))
        val openingEntryId = requireNotNull(created.openingEntryId)

        assertEquals(
            SupplierUpdateResultV9.Updated(supplierId),
            setup.update(
                supplierId,
                SupplierUpdateDraftV9(
                    name = "  Updated Supplier  ",
                    phone = "  098765  ",
                    notes = "  Updated notes  "
                )
            )
        )

        val updated = requireNotNull(database.supplierDao().getSupplier(supplierId))
        assertEquals("Updated Supplier", updated.name)
        assertEquals("098765", updated.phone)
        assertEquals("Updated notes", updated.notes)
        assertEquals(original.supplierId, updated.supplierId)
        assertEquals(original.createdAt, updated.createdAt)
        assertEquals(original.isActive, updated.isActive)

        val opening = requireNotNull(database.supplierDao().getEntry(openingEntryId))
        assertEquals(supplierId, opening.supplierId)
        assertEquals(5_000L, opening.amount)
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM supplier_entries"))

        val balance = SupplierPaymentServiceV9(database).getBalance(supplierId)
        assertTrue(balance is SupplierPaymentResultV9.Balance)
        assertEquals(5_000L, (balance as SupplierPaymentResultV9.Balance).value.balance)

        assertEquals(
            SupplierUpdateResultV9.Updated(supplierId),
            setup.update(supplierId, SupplierUpdateDraftV9(
                name = "Updated Supplier",
                phone = "   ",
                notes = ""
            ))
        )
        val cleared = requireNotNull(database.supplierDao().getSupplier(supplierId))
        assertEquals(null, cleared.phone)
        assertEquals(null, cleared.notes)
        assertEquals(5_000L, (SupplierPaymentServiceV9(database).getBalance(supplierId)
            as SupplierPaymentResultV9.Balance).value.balance)
    }

    @Test
    fun supplierUpdateRejectsBlankDuplicateAndUnknownSupplierWithoutChangingData() = runBlocking {
        val database = newDatabase()
        val setup = SupplierSetupServiceV9(database, FixedAppClock(now))
        val first = setup.create(SupplierSetupDraftV9(name = "First Supplier")) as SupplierSetupResultV9.Created
        setup.create(SupplierSetupDraftV9(name = "Second Supplier"))

        assertEquals(
            SupplierUpdateResultV9.InvalidName,
            setup.update(first.supplierId, SupplierUpdateDraftV9(name = "   "))
        )
        assertEquals(
            SupplierUpdateResultV9.DuplicateName,
            setup.update(first.supplierId, SupplierUpdateDraftV9(name = "Second Supplier"))
        )
        assertEquals(
            SupplierUpdateResultV9.SupplierNotFound,
            setup.update(Long.MAX_VALUE, SupplierUpdateDraftV9(name = "Missing Supplier"))
        )

        assertEquals("First Supplier", database.supplierDao().getSupplier(first.supplierId)?.name)
        assertEquals(2L, scalar(database, "SELECT COUNT(*) FROM suppliers"))
    }

    @Test
    fun purchaseDraftEditsRemainDraftOnly_andCanBeRemoved() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = true)
        val service = PurchaseDraftServiceV9(
            database,
            FixedAppClock(now, TimeZone.getTimeZone("UTC"))
        )

        val created = service.createDraft(
            supplierId = supplierId,
            invoiceDate = now,
            supplierInvoiceNo = "  SUP-100  "
        )
        assertTrue(created is PurchaseDraftResultV9.Created)
        val purchaseId = (created as PurchaseDraftResultV9.Created).purchaseId

        assertEquals(
            PurchaseDraftResultV9.ExpiryRequired,
            service.addLine(purchaseId, PurchaseLineDraftV9(itemId, 2, 1, 1_000L))
        )

        assertEquals(
            PurchaseDraftResultV9.Updated(purchaseId),
            service.addLine(
                purchaseId,
                PurchaseLineDraftV9(itemId, paidBoxes = 2, freeBoxes = 1, unitPurchasePrice = 1_000L, expiryDate = LocalDate.of(2030, 1, 16).toEpochDay(), boxSalePrice = 50_000L)
            )
        )

        val line = database.purchaseDao().linesFor(purchaseId).single()
        assertEquals(2L, line.paidQty)
        assertEquals(1L, line.freeQty)
        assertEquals(2_000L, line.lineTotal)
        assertEquals(1L, line.baseUnitsPerBox)
        assertEquals(50_000L, line.proposedBoxSalePrice)
        assertEquals(null, database.itemDao().getById(itemId)!!.boxSalePrice)

        assertEquals(
            PurchaseDraftResultV9.DuplicateItem,
            service.addLine(
                purchaseId,
                PurchaseLineDraftV9(itemId, paidBoxes = 1, unitPurchasePrice = 500L, expiryDate = LocalDate.of(2030, 1, 16).toEpochDay())
            )
        )

        assertEquals(
            PurchaseDraftResultV9.Updated(purchaseId),
            service.updateLine(
                purchaseId,
                line.lineId,
                PurchaseLineDraftV9(itemId, paidBoxes = 3, freeBoxes = 2, unitPurchasePrice = 700L, expiryDate = LocalDate.of(2030, 1, 17).toEpochDay(), boxSalePrice = 75_000L)
            )
        )
        val updated = database.purchaseDao().linesFor(purchaseId).single()
        assertEquals(3L, updated.paidQty)
        assertEquals(2L, updated.freeQty)
        assertEquals(2_100L, updated.lineTotal)
        assertEquals(75_000L, updated.proposedBoxSalePrice)
        assertEquals(null, database.itemDao().getById(itemId)!!.boxSalePrice)

        // A draft must not affect stock or the supplier ledger before confirmation.
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM batches"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM stock_movements"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM supplier_entries"))

        assertEquals(
            PurchaseDraftResultV9.Updated(purchaseId),
            service.removeLine(purchaseId, line.lineId)
        )
        assertTrue(database.purchaseDao().linesFor(purchaseId).isEmpty())

        assertEquals(
            PurchaseDraftResultV9.Updated(purchaseId),
            service.deleteDraft(purchaseId)
        )
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM purchase_invoices WHERE purchaseId = $purchaseId"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM purchase_lines WHERE purchaseId = $purchaseId"))
        assertEquals(null, database.itemDao().getById(itemId)!!.boxSalePrice)
    }

    @Test
    fun purchaseDraftRequiresReferencePriceWhenFreeBoxesExist() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = false)
        val service = PurchaseDraftServiceV9(database, FixedAppClock(now))
        val created = service.createDraft(supplierId, now) as PurchaseDraftResultV9.Created

        assertEquals(
            PurchaseDraftResultV9.InvalidLine,
            service.addLine(
                created.purchaseId,
                PurchaseLineDraftV9(itemId, paidBoxes = 0, freeBoxes = 1, unitPurchasePrice = 0L)
            )
        )
        assertEquals(
            PurchaseDraftResultV9.Updated(created.purchaseId),
            service.addLine(
                created.purchaseId,
                PurchaseLineDraftV9(itemId, paidBoxes = 0, freeBoxes = 1, unitPurchasePrice = 100L)
            )
        )
        val line = database.purchaseDao().linesFor(created.purchaseId).single()
        assertEquals(
            PurchaseDraftResultV9.Updated(created.purchaseId),
            service.updateLine(
                created.purchaseId,
                line.lineId,
                PurchaseLineDraftV9(itemId, paidBoxes = 1, freeBoxes = 0, unitPurchasePrice = 0L)
            )
        )
        val updated = database.purchaseDao().linesFor(created.purchaseId).single()
        assertEquals(1L, updated.paidBoxes)
        assertEquals(0L, updated.freeBoxes)
        assertEquals(0L, updated.unitPurchasePrice)
    }

    @Test
    fun purchaseDraftRejectsInactiveSupplierAndInvalidQuantities() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = false)
        database.openHelper.writableDatabase.execSQL(
            "UPDATE suppliers SET isActive = 0 WHERE supplierId = $supplierId"
        )

        val service = PurchaseDraftServiceV9(database, FixedAppClock(now))
        assertEquals(
            PurchaseDraftResultV9.SupplierUnavailable,
            service.createDraft(supplierId, now)
        )

        database.openHelper.writableDatabase.execSQL(
            "UPDATE suppliers SET isActive = 1 WHERE supplierId = $supplierId"
        )
        val created = service.createDraft(supplierId, now) as PurchaseDraftResultV9.Created
        assertEquals(
            PurchaseDraftResultV9.InvalidLine,
            service.addLine(created.purchaseId, PurchaseLineDraftV9(itemId, paidBoxes = 0, freeBoxes = 0, unitPurchasePrice = 100L))
        )
        assertEquals(
            PurchaseDraftResultV9.InvalidSalePrice,
            service.addLine(
                created.purchaseId,
                PurchaseLineDraftV9(itemId, paidBoxes = 1, unitPurchasePrice = 100L, boxSalePrice = 0L)
            )
        )
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM purchase_lines"))

        assertEquals(
            PurchaseDraftResultV9.Updated(created.purchaseId),
            service.addLine(
                created.purchaseId,
                PurchaseLineDraftV9(itemId, paidBoxes = 1, unitPurchasePrice = 100L, boxSalePrice = 12_345L)
            )
        )
        assertEquals(12_345L, database.purchaseDao().linesFor(created.purchaseId).single().proposedBoxSalePrice)
        assertEquals(null, database.itemDao().getById(itemId)!!.boxSalePrice)
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM purchase_lines"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM batches"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM stock_movements"))
    }

    private fun newDatabase(): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        return Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also {
                db = it
                DatabaseTriggersV9.ensureTriggers(it.openHelper.writableDatabase)
            }
    }

    private fun insertSupplier(database: PharmacyDatabaseV9): Long {
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            "INSERT INTO suppliers(name, isActive, createdAt) VALUES ('Draft Test Supplier', 1, 1000)"
        )
        return sql.query(
            "SELECT supplierId FROM suppliers WHERE name = 'Draft Test Supplier' LIMIT 1"
        ).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
    }

    private fun insertItem(database: PharmacyDatabaseV9, requiresExpiry: Boolean): Long {
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            """INSERT INTO items(tradeName, activeIngredient, strength, dosageForm, company, category,
               location, barcode, requiresPrescription, stripsPerBox, boxSalePrice, reorderLevel,
               isActive, createdAt, requiresExpiry)
               VALUES ('Draft Test Item', '', '', '', '', '', NULL, NULL, 0, NULL, NULL, 0, 1, 1000, ${if (requiresExpiry) 1 else 0})"""
        )
        return sql.query(
            "SELECT itemId FROM items WHERE tradeName = 'Draft Test Item' LIMIT 1"
        ).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
    }

    private fun scalar(database: PharmacyDatabaseV9, query: String): Long =
        database.openHelper.writableDatabase.query(query).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
}
