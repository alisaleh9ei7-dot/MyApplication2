package com.example.myapplication.data.v9.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.service.CsvOpeningStockImporterV9
import com.example.myapplication.data.v9.service.ExpenseServiceV9
import com.example.myapplication.data.v9.service.ItemDraftV9
import com.example.myapplication.data.v9.service.ItemServiceV9
import com.example.myapplication.data.v9.service.OpeningStockServiceV9
import com.example.myapplication.data.v9.service.PurchaseCorrectionServiceV9
import com.example.myapplication.data.v9.service.PurchaseDraftServiceV9
import com.example.myapplication.data.v9.service.PurchaseLineDraftV9
import com.example.myapplication.data.v9.service.PurchaseServiceV9
import com.example.myapplication.data.v9.service.SaleCancellationServiceV9
import com.example.myapplication.data.v9.service.SaleDraftServiceV9
import com.example.myapplication.data.v9.service.SaleServiceV9
import com.example.myapplication.data.v9.service.SettingsServiceV9
import com.example.myapplication.data.v9.service.StockOutReasonV9
import com.example.myapplication.data.v9.service.StockOutServiceV9
import com.example.myapplication.data.v9.service.SupplierPaymentResultV9
import com.example.myapplication.data.v9.service.SupplierPaymentServiceV9
import com.example.myapplication.data.v9.service.SupplierSetupDraftV9
import com.example.myapplication.data.v9.service.SupplierSetupServiceV9
import com.example.myapplication.data.v9.service.SupplierUpdateDraftV9
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseReadinessGateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var database: PharmacyDatabaseV9

    @Before
    fun setUp() {
        DatabaseReadinessGate.resetForTests()
        database = Room.inMemoryDatabaseBuilder(
            context,
            PharmacyDatabaseV9::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
        DatabaseReadinessGate.resetForTests()
    }

    @Test
    fun writesAreRejectedBeforeReadyAndSafeModeReasonIsStable() = runBlocking {
        expectSafeMode {
            ItemServiceV9(database).create(ItemDraftV9("blocked"))
        }

        DatabaseReadinessGate.enterSafeMode("first startup failure")
        DatabaseReadinessGate.enterSafeMode("later failure")
        assertEquals(DatabaseReadinessStateV9.SAFE_MODE, DatabaseReadinessGate.state)
        assertEquals("first startup failure", DatabaseReadinessGate.reason)

        expectSafeMode {
            SettingsServiceV9(database).save("", null)
        }
    }

    @Test
    fun writeServiceEntrypointsRejectSafeMode() = runBlocking {
        DatabaseReadinessGate.enterSafeMode("synthetic safe mode")

        val itemService = ItemServiceV9(database)
        val itemDraft = ItemDraftV9("blocked")
        val purchaseDraftService = PurchaseDraftServiceV9(database)
        val purchaseLine = PurchaseLineDraftV9(
            itemId = 1L,
            paidBoxes = 1L,
            unitPurchasePrice = 1L
        )
        val supplierPaymentService = SupplierPaymentServiceV9(database)
        val expenseService = ExpenseServiceV9(database)
        val settingsService = SettingsServiceV9(database)
        val importer = CsvOpeningStockImporterV9(database)
        val correctionService = PurchaseCorrectionServiceV9(database)

        val writes: List<suspend () -> Any?> = listOf(
            { itemService.create(itemDraft) },
            { itemService.update(1L, itemDraft) },
            { itemService.setActive(1L, true) },
            { OpeningStockServiceV9(database).addOpeningStock(1L, 1L, 0L) },
            { purchaseDraftService.createDraft(1L, 1L) },
            { purchaseDraftService.updateSupplierInvoiceNo(1L, "invoice") },
            { purchaseDraftService.addLine(1L, purchaseLine) },
            { purchaseDraftService.updateLine(1L, 1L, purchaseLine) },
            { purchaseDraftService.removeLine(1L, 1L) },
            { purchaseDraftService.deleteDraft(1L) },
            { PurchaseServiceV9(database).confirmDraftPurchase(1L, -1L) },
            { SaleDraftServiceV9(database).createPendingSale("invalid", null, emptyList()) },
            { SaleServiceV9(database).confirmPendingSale(1L) },
            { SaleCancellationServiceV9(database).cancelConfirmedSale(1L) },
            { StockOutServiceV9(database).record(1L, 1L, StockOutReasonV9.EXPIRED) },
            { SupplierSetupServiceV9(database).create(SupplierSetupDraftV9("blocked")) },
            { SupplierSetupServiceV9(database).update(1L, SupplierUpdateDraftV9(name = "blocked", phone = null, notes = null)) },
            { supplierPaymentService.recordPayment(1L, "invalid", -1L, -1L) },
            { supplierPaymentService.cancelPayment(1L, "blocked") },
            { expenseService.add(0L, "") },
            { expenseService.cancel(1L) },
            { settingsService.saveAll(emptyMap()) },
            { settingsService.save("", null) },
            { importer.apply(importer.preview("", "")) },
            { correctionService.previewCorrection(1L) },
            { correctionService.confirmCorrection(1L) }
        )

        writes.forEach { write -> expectSafeMode(write) }
    }

    @Test
    fun readOnlySupplierBalanceAndCsvPreviewRemainAvailableInSafeMode() = runBlocking {
        DatabaseReadinessGate.enterSafeMode("synthetic safe mode")

        assertEquals(
            SupplierPaymentResultV9.SupplierNotFound,
            SupplierPaymentServiceV9(database).getBalance(999L)
        )
        assertFalse(CsvOpeningStockImporterV9(database).preview("", "").canImport)
    }

    private suspend fun expectSafeMode(block: suspend () -> Any?) {
        var failure: SafeModeException? = null
        try {
            block()
        } catch (caught: SafeModeException) {
            failure = caught
        }
        assertNotNull("Expected E_SAFE_MODE", failure)
        assertEquals("E_SAFE_MODE", failure?.code)
    }
}
