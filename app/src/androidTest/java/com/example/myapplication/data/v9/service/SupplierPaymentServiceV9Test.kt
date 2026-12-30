package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
class SupplierPaymentServiceV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "supplier_payment_v9_test.db"
    private var db: PharmacyDatabaseV9? = null

    @Before
    fun setUp() {
        DatabaseReadinessGate.markReadyForTests()
    }

    @After fun tearDown() {
        db?.close()
        db = null
        context.deleteDatabase(dbName)
        DatabaseReadinessGate.resetForTests()
    }

    @Test fun computesBalanceFromSourceRowsAndExcludesDraftAndCancelled() = runBlocking {
        val d = newDb(); val sid = supplier(d)
        opening(d, sid, 12000)
        purchase(d, sid, "CONFIRMED", 50000)
        purchase(d, sid, "CONFIRMED", 7000)
        purchase(d, sid, "DRAFT", 99000)
        correction(d, sid, -2500); correction(d, sid, 500)
        paymentRow(d, sid, 40000, "ACTIVE")
        paymentRow(d, sid, 20000, "ACTIVE")
        paymentRow(d, sid, 88000, "CANCELLED")
        val r = SupplierPaymentServiceV9(d).getBalance(sid)
        assertTrue(r is SupplierPaymentResultV9.Balance)
        val b = (r as SupplierPaymentResultV9.Balance).value
        assertEquals(12000L, b.openingBalance)
        assertEquals(57000L, b.confirmedPurchases)
        assertEquals(-2000L, b.confirmedCorrections)
        assertEquals(60000L, b.activePayments)
        assertEquals(7000L, b.balance)
    }

    @Test fun paymentAndCancellationUpdateBalanceAndRetainCancelledRow() = runBlocking {
        val d = newDb(); val sid = supplier(d); purchase(d, sid, "CONFIRMED", 10000)
        val service = SupplierPaymentServiceV9(d, FixedAppClock(1800000000000L, TimeZone.getTimeZone("UTC")))
        val result = service.recordPayment(sid, "11111111-1111-4111-8111-111111111111", 4000, 1800000000000L) as SupplierPaymentResultV9.Recorded
        assertEquals(6000L, result.balanceAfter.balance)
        val cancelled = service.cancelPayment(result.entryId, "Test cancellation") as SupplierPaymentResultV9.Cancelled
        assertEquals(10000L, cancelled.balanceAfter.balance)
        d.openHelper.writableDatabase.query("SELECT status,cancelReason,cancelledAt FROM supplier_entries WHERE entryId=${result.entryId}").use {
            assertTrue(it.moveToFirst()); assertEquals("CANCELLED",it.getString(0))
            assertEquals("Test cancellation",it.getString(1)); assertEquals(1800000000000L,it.getLong(2))
        }
        assertEquals(SupplierPaymentResultV9.NotActivePayment, service.cancelPayment(result.entryId, "Again"))
    }

    @Test fun zeroAndOverpaymentAreSupported_negativeAmountRejected() = runBlocking {
        val d = newDb(); val sid = supplier(d); purchase(d, sid, "CONFIRMED", 1000)
        val service = SupplierPaymentServiceV9(d)
        assertEquals(SupplierPaymentResultV9.InvalidAmount, service.recordPayment(sid,"22222222-2222-4222-8222-222222222222",-1,1800000000000L))
        assertTrue(service.recordPayment(sid,"33333333-3333-4333-8333-333333333333",0,1800000000000L) is SupplierPaymentResultV9.Recorded)
        val over = service.recordPayment(sid,"44444444-4444-4444-8444-444444444444",2500,1800000000000L) as SupplierPaymentResultV9.Recorded
        assertEquals(-1500L, over.balanceAfter.balance)
    }

    @Test fun emptyCancellationReasonRejected() = runBlocking {
        val d = newDb(); val sid = supplier(d); val service = SupplierPaymentServiceV9(d)
        val p = service.recordPayment(sid,"55555555-5555-4555-8555-555555555555",100,1800000000000L) as SupplierPaymentResultV9.Recorded
        assertEquals(SupplierPaymentResultV9.InvalidReason, service.cancelPayment(p.entryId,"  "))
    }


    @Test fun requestUuidDuplicateDoesNotInsertSecondPayment() = runBlocking {
        val d = newDb(); val sid = supplier(d); purchase(d, sid, "CONFIRMED", 10000)
        val service = SupplierPaymentServiceV9(d)
        val uuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val first = service.recordPayment(sid, uuid, 4000, 1800000000000L) as SupplierPaymentResultV9.Recorded
        val second = service.recordPayment(sid, uuid, 4000, 1800000000000L)
        assertTrue(second is SupplierPaymentResultV9.AlreadyProcessed)
        assertEquals(first.entryId, (second as SupplierPaymentResultV9.AlreadyProcessed).entryId)
        d.openHelper.writableDatabase.query("SELECT COUNT(*) FROM supplier_entries WHERE type='PAYMENT' AND requestUuid='$uuid'").use {
            assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0))
        }
        val balance = service.getBalance(sid) as SupplierPaymentResultV9.Balance
        assertEquals(6000L, balance.value.balance)
    }

    @Test fun reusedRequestUuidWithDifferentPayloadIsRejected() = runBlocking {
        val d = newDb(); val sid = supplier(d); val otherSid = supplierNamed(d, "Other Supplier")
        val service = SupplierPaymentServiceV9(d)
        val uuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        assertTrue(service.recordPayment(sid, uuid, 300, 1800000000000L) is SupplierPaymentResultV9.Recorded)
        assertEquals(
            SupplierPaymentResultV9.RequestKeyConflict,
            service.recordPayment(sid, uuid, 301, 1800000000000L)
        )
        assertEquals(
            SupplierPaymentResultV9.RequestKeyConflict,
            service.recordPayment(otherSid, uuid, 300, 1800000000000L)
        )
    }

    private fun supplierNamed(d: PharmacyDatabaseV9, name: String): Long {
        val s=d.openHelper.writableDatabase
        s.execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES(?,1,1000)", arrayOf(name))
        return s.query("SELECT supplierId FROM suppliers WHERE name=? ORDER BY supplierId DESC LIMIT 1", arrayOf(name)).use {
            check(it.moveToFirst()); it.getLong(0)
        }
    }
    private fun newDb(): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        return Room.databaseBuilder(context,PharmacyDatabaseV9::class.java,dbName)
            .allowMainThreadQueries().build().also { db=it }
    }
    private fun supplier(d: PharmacyDatabaseV9): Long {
        val s=d.openHelper.writableDatabase
        s.execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Supplier Test',1,1000)")
        return s.query("SELECT supplierId FROM suppliers WHERE name='Supplier Test' ORDER BY supplierId DESC LIMIT 1").use {
            check(it.moveToFirst()); it.getLong(0)
        }
    }
    private fun opening(d: PharmacyDatabaseV9,sid:Long,amount:Long) {
        d.openHelper.writableDatabase.execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status) VALUES(?,'OPENING',?,1000,'ACTIVE')", arrayOf(sid,amount))
    }
    private fun paymentRow(d: PharmacyDatabaseV9,sid:Long,amount:Long,status:String) {
        d.openHelper.writableDatabase.execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status) VALUES(?,'PAYMENT',?,1000,?)", arrayOf(sid,amount,status))
    }
    private fun purchase(d: PharmacyDatabaseV9,sid:Long,status:String,total:Long):Long {
        val s=d.openHelper.writableDatabase
        val uuid="p-$status-$total-${System.nanoTime()}"
        s.execSQL("INSERT INTO purchase_invoices(supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt) VALUES(?,?,1000,0,?,?,1000,?)",
            arrayOf(sid,status,total,uuid,if(status=="CONFIRMED") 1000L else null))
        return s.query("SELECT purchaseId FROM purchase_invoices ORDER BY purchaseId DESC LIMIT 1").use { check(it.moveToFirst());it.getLong(0) }
    }
    private fun correction(d:PharmacyDatabaseV9,sid:Long,delta:Long) {
        val pid=purchase(d,sid,"CONFIRMED",0)
        d.openHelper.writableDatabase.execSQL("INSERT INTO purchase_corrections(purchaseId,requestUuid,correctionDate,reason,status,supplierAmountDelta,createdAt,confirmedAt,ledgerMark) VALUES(?,?,1000,'Test','CONFIRMED',?,1000,1000,0)",
            arrayOf(pid,"c-${System.nanoTime()}",delta))
    }
}
