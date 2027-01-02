package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.entity.PurchaseInvoiceEntity
import com.example.myapplication.data.v9.entity.PurchaseLineEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PurchaseServiceV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "purchase_service_v9_test.db"
    private var db: PharmacyDatabaseV9? = null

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
    fun confirmsPaidAndFreeBoxes_withRoundedCost_andIsIdempotent() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = true)
        val purchaseId = insertDraft(database, supplierId, listOf(
            PurchaseLineEntity(
                purchaseId = 0,
                itemId = itemId,
                baseUnitsPerBox = 1,
                paidQty = 0,
                freeQty = 0,
                lineTotal = 0,
                lineDiscount = 0,
                expiryDate = LocalDate.of(2030, 1, 15).toEpochDay(),
                paidBoxes = 2,
                freeBoxes = 1,
                unitPurchasePrice = 1_000,
                proposedBoxSalePrice = 50_000L
            )
        ))

        val service = PurchaseServiceV9(database, FixedAppClock(1_800_000_000_000L, TimeZone.getTimeZone("UTC")))
        val result = service.confirmDraftPurchase(purchaseId)
        assertTrue(result is PurchaseConfirmationResultV9.Confirmed)
        val confirmed = result as PurchaseConfirmationResultV9.Confirmed
        assertEquals(1, confirmed.batchCount)
        assertEquals(2_000L, confirmed.netTotal)
        assertEquals(50_000L, database.itemDao().getById(itemId)!!.boxSalePrice)

        val sql = database.openHelper.writableDatabase
        sql.query("SELECT paidQty, freeQty, lineTotal, unitCost, initialRoundingDelta FROM purchase_lines WHERE purchaseId = $purchaseId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2L, c.getLong(0))
            assertEquals(1L, c.getLong(1))
            assertEquals(2_000L, c.getLong(2))
            assertEquals(667L, c.getLong(3))
            assertEquals(-1L, c.getLong(4))
        }
        sql.query("SELECT qtyReceived, qtyRemaining, costRemaining, unitCost, source, isSellable, basicPurchasePrice FROM batches WHERE purchaseLineId IN (SELECT lineId FROM purchase_lines WHERE purchaseId = $purchaseId)").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(3L, c.getLong(0))
            assertEquals(3L, c.getLong(1))
            assertEquals(2_000L, c.getLong(2))
            assertEquals(667L, c.getLong(3))
            assertEquals("PURCHASE", c.getString(4))
            assertEquals(1, c.getInt(5))
            assertEquals(1_000L, c.getLong(6))
        }
        sql.query("SELECT COUNT(*) FROM stock_movements WHERE type = 'PURCHASE' AND invoiceRef = 'PUR-$purchaseId'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        sql.query("SELECT status, confirmedAt, netTotal FROM purchase_invoices WHERE purchaseId = $purchaseId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("CONFIRMED", c.getString(0))
            assertEquals(1_800_000_000_000L, c.getLong(1))
            assertEquals(2_000L, c.getLong(2))
        }

        assertEquals(PurchaseConfirmationResultV9.AlreadyConfirmed, service.confirmDraftPurchase(purchaseId))
        sql.query("SELECT COUNT(*) FROM batches WHERE purchaseLineId IN (SELECT lineId FROM purchase_lines WHERE purchaseId = $purchaseId)").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
    }

    @Test
    fun confirmationRejectsExpiredRequiredItemBeforeAnyStockWrite() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = true)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val nowMillis = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val expiredDate = today.minusDays(1).toEpochDay()
        val purchaseId = insertDraft(database, supplierId, listOf(
            purchaseLine(0, itemId).copy(expiryDate = expiredDate)
        ))

        val result = PurchaseServiceV9(database, FixedAppClock(nowMillis))
            .confirmDraftPurchase(purchaseId)

        assertEquals(PurchaseConfirmationResultV9.ExpiryExpired(itemId, expiredDate), result)
        val sql = database.openHelper.writableDatabase
        sql.query("SELECT COUNT(*) FROM batches").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM stock_movements").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT status, confirmedAt FROM purchase_invoices WHERE purchaseId = $purchaseId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("DRAFT", c.getString(0))
            assertTrue(c.isNull(1))
        }
    }

    @Test
    fun confirmationAcceptsExpiryAtEndOfCurrentMonth() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = true)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val nowMillis = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val currentMonthEnd = today.withDayOfMonth(today.lengthOfMonth()).toEpochDay()
        val purchaseId = insertDraft(database, supplierId, listOf(
            purchaseLine(0, itemId).copy(expiryDate = currentMonthEnd)
        ))

        val result = PurchaseServiceV9(database, FixedAppClock(nowMillis))
            .confirmDraftPurchase(purchaseId)

        assertTrue(result is PurchaseConfirmationResultV9.Confirmed)
        assertEquals("CONFIRMED", database.purchaseDao().getInvoice(purchaseId)?.status?.name)
    }

    @Test
    fun duplicateSupplierInvoiceNumberIsDetectedOnlyForSameSupplierAndOtherDrafts() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val otherSupplierId = database.openHelper.writableDatabase.compileStatement(
            "INSERT INTO suppliers(name, isActive, createdAt) VALUES ('Other Supplier', 1, 1000)"
        ).run { executeInsert() }
        val firstDraftId = insertDraft(database, supplierId, emptyList())
        val secondDraftId = insertDraft(database, supplierId, emptyList())
        val selfOnlyDraftId = insertDraft(database, supplierId, emptyList())
        val otherSupplierDraftId = insertDraft(database, otherSupplierId, emptyList())
        val dao = database.purchaseDao()

        assertEquals(1, dao.updateDraftSupplierInvoiceNo(firstDraftId, "INV-2027-01"))
        assertEquals(1, dao.updateDraftSupplierInvoiceNo(secondDraftId, " inv-2027-01 "))
        assertEquals(1, dao.updateDraftSupplierInvoiceNo(selfOnlyDraftId, "SELF-ONLY"))
        assertEquals(1, dao.updateDraftSupplierInvoiceNo(otherSupplierDraftId, "INV-2027-01"))

        assertTrue(dao.hasSupplierInvoiceNumber(supplierId, "INV-2027-01", secondDraftId))
        assertTrue(dao.hasSupplierInvoiceNumber(supplierId, " inv-2027-01 ", firstDraftId))
        assertFalse(dao.hasSupplierInvoiceNumber(otherSupplierId, "INV-2027-01", otherSupplierDraftId))
        assertFalse(dao.hasSupplierInvoiceNumber(supplierId, "SELF-ONLY", selfOnlyDraftId))
    }

    @Test
    fun confirmationRejectsFreeBoxesWithoutReferencePurchasePrice() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = false)
        val invalidLine = purchaseLine(0, itemId).copy(
            paidBoxes = 0L,
            freeBoxes = 1L,
            unitPurchasePrice = 0L
        )
        val purchaseId = insertDraft(database, supplierId, listOf(invalidLine))

        val result = PurchaseServiceV9(
            database,
            FixedAppClock(1_800_000_000_000L)
        ).confirmDraftPurchase(purchaseId)

        assertEquals(PurchaseConfirmationResultV9.InvalidPurchaseLine, result)
        val sql = database.openHelper.writableDatabase
        sql.query("SELECT COUNT(*) FROM batches").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM stock_movements").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT status, confirmedAt FROM purchase_invoices WHERE purchaseId = $purchaseId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("DRAFT", c.getString(0))
            assertTrue(c.isNull(1))
        }
    }

    @Test
    fun recordsPurchasePaymentAndAllowsSupplierCreditWithoutDuplicates() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = false)
        val purchaseId = insertDraft(database, supplierId, listOf(purchaseLine(0, itemId)))
        val service = PurchaseServiceV9(database, FixedAppClock(1_800_000_000_000L))

        val result = service.confirmDraftPurchase(purchaseId, paidAmount = 150L)
        assertTrue(result is PurchaseConfirmationResultV9.Confirmed)

        val sql = database.openHelper.writableDatabase
        sql.query("SELECT amount, type, status, reference, requestUuid FROM supplier_entries WHERE supplierId = $supplierId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(150L, c.getLong(0))
            assertEquals("PAYMENT", c.getString(1))
            assertEquals("ACTIVE", c.getString(2))
            assertEquals("PUR-$purchaseId", c.getString(3))
            assertTrue(c.getString(4).isNotBlank())
            assertTrue(!c.moveToNext())
        }

        val balance = SupplierPaymentServiceV9(database).getBalance(supplierId)
        assertTrue(balance is SupplierPaymentResultV9.Balance)
        assertEquals(-50L, (balance as SupplierPaymentResultV9.Balance).value.balance)

        assertEquals(PurchaseConfirmationResultV9.AlreadyConfirmed, service.confirmDraftPurchase(purchaseId, 150L))
        sql.query("SELECT COUNT(*) FROM supplier_entries WHERE supplierId = $supplierId AND type = 'PAYMENT'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
    }

    @Test
    fun paymentInsertFailure_rollsBackPurchaseStockAndInvoiceConfirmation() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val itemId = insertItem(database, requiresExpiry = false)
        val purchaseId = insertDraft(database, supplierId, listOf(
            purchaseLine(0, itemId).copy(proposedBoxSalePrice = 8_000L)
        ))
        database.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER test_fail_purchase_payment
               BEFORE INSERT ON supplier_entries WHEN NEW.type = 'PAYMENT'
               BEGIN SELECT RAISE(ABORT, 'intentional purchase payment rollback test'); END"""
        )

        var failed = false
        try {
            PurchaseServiceV9(database, FixedAppClock(1_800_000_000_000L))
                .confirmDraftPurchase(purchaseId, paidAmount = 50L)
        } catch (_: Throwable) {
            failed = true
        }
        assertTrue("Expected injected payment failure", failed)
        assertEquals(null, database.itemDao().getById(itemId)!!.boxSalePrice)

        val sql = database.openHelper.writableDatabase
        sql.query("SELECT COUNT(*) FROM batches WHERE purchaseLineId IN (SELECT lineId FROM purchase_lines WHERE purchaseId = $purchaseId)").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM stock_movements WHERE invoiceRef = 'PUR-$purchaseId'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM supplier_entries WHERE supplierId = $supplierId AND type = 'PAYMENT'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT status, confirmedAt FROM purchase_invoices WHERE purchaseId = $purchaseId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("DRAFT", c.getString(0))
            assertTrue(c.isNull(1))
        }
    }

    @Test
    fun databaseFailureMidPosting_rollsBackBatchesMovementsAndInvoiceState() = runBlocking {
        val database = newDatabase()
        val supplierId = insertSupplier(database)
        val firstItem = insertItem(database, requiresExpiry = false, name = "First")
        val secondItem = insertItem(database, requiresExpiry = false, name = "Second")
        val purchaseId = insertDraft(database, supplierId, listOf(
            purchaseLine(0, firstItem),
            purchaseLine(0, secondItem)
        ))
        database.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER test_fail_second_purchase_movement
               BEFORE INSERT ON stock_movements WHEN NEW.itemId = $secondItem
               BEGIN SELECT RAISE(ABORT, 'intentional purchase service rollback test'); END"""
        )

        var failed = false
        try {
            PurchaseServiceV9(database, FixedAppClock(1_800_000_000_000L))
                .confirmDraftPurchase(purchaseId)
        } catch (_: Throwable) {
            failed = true
        }
        assertTrue("Expected injected movement failure", failed)

        val sql = database.openHelper.writableDatabase
        sql.query("SELECT COUNT(*) FROM batches WHERE purchaseLineId IN (SELECT lineId FROM purchase_lines WHERE purchaseId = $purchaseId)").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT COUNT(*) FROM stock_movements WHERE invoiceRef = 'PUR-$purchaseId'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        sql.query("SELECT status, confirmedAt FROM purchase_invoices WHERE purchaseId = $purchaseId").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("DRAFT", c.getString(0))
            assertTrue(c.isNull(1))
        }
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
            "INSERT INTO suppliers(name, isActive, createdAt) VALUES ('Test Supplier', 1, 1000)"
        )

        return sql.query(
            "SELECT supplierId FROM suppliers WHERE name = 'Test Supplier' ORDER BY supplierId DESC LIMIT 1"
        ).use { c ->
            check(c.moveToFirst()) { "supplier not found" }
            c.getLong(0)
        }
    }

    private fun insertItem(
        database: PharmacyDatabaseV9,
        requiresExpiry: Boolean,
        name: String = "Test Item"
    ): Long {
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            """INSERT INTO items(tradeName, activeIngredient, strength, dosageForm, company, category,
               location, barcode, requiresPrescription, stripsPerBox, boxSalePrice, reorderLevel,
               isActive, createdAt, requiresExpiry)
               VALUES ('$name', '', '', '', '', '', NULL, NULL, 0, NULL, NULL, 0, 1, 1000, ${if (requiresExpiry) 1 else 0})"""
        )
        return sql.query(
            "SELECT itemId FROM items WHERE tradeName = '$name' ORDER BY itemId DESC LIMIT 1"
        ).use { c ->
            check(c.moveToFirst()) { "item '$name' not found" }
            c.getLong(0)
        }
    }

    private suspend fun insertDraft(
        database: PharmacyDatabaseV9,
        supplierId: Long,
        lines: List<PurchaseLineEntity>
    ): Long {
        val purchaseDao = database.purchaseDao()
        val purchaseId = purchaseDao.insertInvoice(
                PurchaseInvoiceEntity(
                    supplierId = supplierId,
                    status = com.example.myapplication.data.v9.entity.PurchaseStatus.DRAFT,
                    invoiceDate = 1_800_000_000_000L,
                    generalDiscount = 0,
                    netTotal = 0,
                    requestUuid = UUID.randomUUID().toString(),
                    createdAt = 1_800_000_000_000L
                )
            )
        lines.forEach { purchaseDao.insertLine(it.copy(purchaseId = purchaseId)) }
        return purchaseId
    }

    private fun purchaseLine(purchaseId: Long, itemId: Long) = PurchaseLineEntity(
        purchaseId = purchaseId,
        itemId = itemId,
        baseUnitsPerBox = 1,
        paidQty = 0,
        freeQty = 0,
        lineTotal = 0,
        lineDiscount = 0,
        expiryDate = null,
        paidBoxes = 1,
        freeBoxes = 0,
        unitPurchasePrice = 100
    )
}
