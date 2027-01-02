package com.example.myapplication.data.v9.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MonthlyProfitReportV9Test {
    private val context:Context=ApplicationProvider.getApplicationContext()
    private val dbName="monthly_profit_report_v9_test.db"
    private var db:PharmacyDatabaseV9?=null
    @After fun tearDown(){db?.close();db=null;context.deleteDatabase(dbName)}
    @Test fun laterCancellationReversesRevenueAndCostsOnlyInCancellationMonth()=runBlocking{
        context.deleteDatabase(dbName)
        val database=Room.databaseBuilder(context,PharmacyDatabaseV9::class.java,dbName).allowMainThreadQueries().build()
        db=database
        val sql=database.openHelper.writableDatabase
        val jan=1_800_000_000_000L;val feb=1_802_678_400_000L;val mar=1_805_356_800_000L
        sql.execSQL("""INSERT INTO items(itemId,tradeName,activeIngredient,strength,dosageForm,company,category,requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry)
            VALUES(1,'Test item','','','','','',0,0,1,1,0)""")
        sql.execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Supplier',1,1)")
        sql.execSQL("""INSERT INTO purchase_invoices(purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt)
            VALUES(1,1,'CONFIRMED',1,0,100,'purchase-report-1',1,1)""")
        sql.execSQL("""INSERT INTO purchase_lines(lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta)
            VALUES(1,1,1,1,1,1,100,0,0,1,1,100,50,0)""")
        sql.execSQL("""INSERT INTO batches(batchId,itemId,baseUnitsPerBox,source,purchaseLineId,qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,basicPurchasePrice,costIsEstimated,receivedAt,isSellable)
            VALUES(1,1,1,'PURCHASE',1,2,0,0,0,50,100,0,1,1),(2,1,1,'OPENING',NULL,2,0,0,0,100,NULL,0,1,1),(3,1,1,'OPENING',NULL,1,0,0,0,20,NULL,0,1,1)""")
        sql.execSQL("""INSERT INTO sales_invoices(saleId,displayNo,status,confirmedAt,cancelledAt,cancelReason,customerName,grossTotal,discountTotal,netTotal,cartUuid)
            VALUES(1,'INV-JAN','CANCELLED',?,?,'cancel test',NULL,400,0,400,'sale-report-1'),
                  (2,'INV-JAN-2','CONFIRMED',?,NULL,NULL,NULL,300,0,300,'sale-report-2')""",arrayOf(jan+10000L,feb+10000L,jan+20000L))
        sql.execSQL("""INSERT INTO sales_lines(lineId,saleId,itemId,unitType,qty,stripsPerBoxFrozen,baseQty,unitPrice,lineDiscount,lineTotal)
            VALUES(1,1,1,'BOX',2,1,2,200,0,400),(2,2,1,'BOX',1,1,1,300,0,300)""")
        sql.execSQL("""INSERT INTO sale_allocations(allocId,lineId,batchId,qtyBase,revenueFrozen,costFrozen,referenceCostFrozen,basicPurchasePriceFrozen)
            VALUES(1,1,1,2,400,80,200,200),(2,2,2,1,300,120,120,NULL)""")
        sql.execSQL("""INSERT INTO stock_movements(movementId,movementDate,type,batchId,itemId,qtyDelta,costDelta,invoiceRef,saleId,allocId,reversesMovementId,reason)
            VALUES(1,?,'SALE',1,1,-2,-80,'INV-JAN',1,1,NULL,NULL),(2,?,'SALE_CANCEL',1,1,2,80,'INV-JAN',1,NULL,1,NULL),
                  (3,?,'SALE',2,1,-1,-120,'INV-JAN-2',2,2,NULL,NULL),
                  (4,?,'STOCK_OUT',2,1,-1,-80,NULL,NULL,NULL,NULL,'DAMAGED'),
                  (5,?,'STOCK_OUT',3,1,-1,-20,NULL,NULL,NULL,NULL,'ENTRY_ERROR')""",
            arrayOf(jan+10000L,feb+10000L,jan+20000L,jan+30000L,jan+35000L))
        sql.execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(?,'Rent',NULL,30,'ACTIVE')",arrayOf(jan+40000L))
        val january=database.reportDao().monthlyProfitSummary(jan,feb)
        assertEquals(700L,january.salesTotal);assertEquals(2,january.salesCount)
        assertEquals(0L,january.cancellationsTotal);assertEquals(320L,january.referenceCostOfSales)
        assertEquals(200L,january.basicPurchasePriceOfSales)
        assertEquals(1,january.basicPurchasePriceMissingAllocationCount)
        assertEquals(200L,january.actualCostOfSales);assertEquals(80L,january.writeOffLoss);assertEquals(30L,january.expensesTotal)
        val february=database.reportDao().monthlyProfitSummary(feb,mar)
        assertEquals(0L,february.salesTotal);assertEquals(400L,february.cancellationsTotal);assertEquals(1,february.cancellationCount)
        assertEquals(-200L,february.referenceCostOfSales)
        assertEquals(-200L,february.basicPurchasePriceOfSales)
        assertEquals(0,february.basicPurchasePriceMissingAllocationCount)
        assertEquals(-80L,february.actualCostOfSales)
        assertEquals(0L,february.writeOffLoss);assertEquals(0L,february.expensesTotal)
        val janNet=january.salesTotal-january.cancellationsTotal
        assertEquals(500L,janNet-january.actualCostOfSales)
        val febNet=february.salesTotal-february.cancellationsTotal
        assertEquals(-200L,febNet-february.basicPurchasePriceOfSales)
        assertEquals(-120L,february.basicPurchasePriceOfSales-february.actualCostOfSales)
        assertEquals(-320L,febNet-february.actualCostOfSales)
    }
}
