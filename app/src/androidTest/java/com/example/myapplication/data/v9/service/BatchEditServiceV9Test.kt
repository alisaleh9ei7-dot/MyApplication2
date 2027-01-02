package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.StockMovementEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BatchEditServiceV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "batch_edit_service_v9_test.db"
    private val now = 1_800_000_000_000L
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
    fun editsOnlySelectedBatchAndRecordsQuantityAdjustmentWithoutChangingOldMovements() = runBlocking {
        val database = newDatabase()
        DatabaseTriggersV9.ensureTriggers(database.openHelper.writableDatabase)
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Batch edit test", requiresExpiry = true, createdAt = now)
        )
        val expiryBefore = 20_000L
        val batchId = database.batchDao().insert(
            BatchEntity(
                itemId = itemId,
                source = BatchSource.OPENING,
                qtyReceived = 2,
                qtyRemaining = 2,
                costRemaining = 200,
                unitCost = 100,
                salePrice = 500,
                expiryDate = expiryBefore,
                receivedAt = now
            )
        )
        val openingMovementId = database.stockMovementDao().insert(
            StockMovementEntity(
                movementDate = now,
                type = MovementType.OPENING,
                batchId = batchId,
                itemId = itemId,
                qtyDelta = 2,
                costDelta = 200
            )
        )

        val result = BatchEditServiceV9(database, FixedAppClock(now)).update(
            batchId = batchId,
            expiryDate = 20_365L,
            unitCost = 120,
            salePrice = 650,
            qtyRemaining = 3,
            basicPurchasePrice = 300
        )
        assertTrue(result is BatchEditResultV9.Saved)
        val saved = database.batchDao().getById(batchId)!!
        assertEquals(3L, saved.qtyRemaining)
        assertEquals(320L, saved.costRemaining)
        assertEquals(120L, saved.unitCost)
        assertEquals(650L, saved.salePrice)
        assertEquals(300L, saved.basicPurchasePrice)
        assertEquals(20_365L, saved.expiryDate)

        val movementsAfterIncrease = database.stockMovementDao().forBatch(batchId)
        assertEquals(2, movementsAfterIncrease.size)
        assertEquals(openingMovementId, movementsAfterIncrease.first().movementId)
        assertEquals(MovementType.BATCH_ADJUSTMENT, movementsAfterIncrease.last().type)
        assertEquals(1L, movementsAfterIncrease.last().qtyDelta)
        assertEquals(120L, movementsAfterIncrease.last().costDelta)

        val costBeforeUnitCostOnlyChange = saved.costRemaining
        val unitCostOnly = BatchEditServiceV9(database, FixedAppClock(now + 1)).update(
            batchId = batchId,
            expiryDate = saved.expiryDate,
            unitCost = 135,
            salePrice = saved.salePrice,
            qtyRemaining = saved.qtyRemaining,
            basicPurchasePrice = saved.basicPurchasePrice
        )
        assertTrue(unitCostOnly is BatchEditResultV9.Saved)
        assertEquals(
            costBeforeUnitCostOnlyChange,
            database.batchDao().getById(batchId)!!.costRemaining
        )
        assertEquals(2, database.stockMovementDao().forBatch(batchId).size)

        val reduced = BatchEditServiceV9(database, FixedAppClock(now + 2)).update(
            batchId = batchId,
            expiryDate = saved.expiryDate,
            unitCost = 135,
            salePrice = saved.salePrice,
            qtyRemaining = 1,
            basicPurchasePrice = saved.basicPurchasePrice
        )
        assertTrue(reduced is BatchEditResultV9.Saved)
        val afterReduction = database.batchDao().getById(batchId)!!
        assertEquals(1L, afterReduction.qtyRemaining)
        assertEquals(107L, afterReduction.costRemaining)
        val allMovements = database.stockMovementDao().forBatch(batchId)
        assertEquals(3, allMovements.size)
        assertEquals(-2L, allMovements.last().qtyDelta)
        assertEquals(-213L, allMovements.last().costDelta)
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun requiresExpiryAndRejectsNegativeQuantityWithoutWriting() = runBlocking {
        val database = newDatabase()
        DatabaseTriggersV9.ensureTriggers(database.openHelper.writableDatabase)
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Expiry required", requiresExpiry = true, createdAt = now)
        )
        val batchId = database.batchDao().insert(
            BatchEntity(
                itemId = itemId,
                source = BatchSource.OPENING,
                qtyReceived = 1,
                qtyRemaining = 1,
                costRemaining = 50,
                unitCost = 50,
                expiryDate = 20_000L,
                receivedAt = now
            )
        )
        database.stockMovementDao().insert(
            StockMovementEntity(
                movementDate = now,
                type = MovementType.OPENING,
                batchId = batchId,
                itemId = itemId,
                qtyDelta = 1,
                costDelta = 50
            )
        )

        val service = BatchEditServiceV9(database, FixedAppClock(now))
        assertEquals(
            BatchEditResultV9.ExpiryRequired,
            service.update(batchId, null, 50, null, 1, null)
        )
        assertEquals(
            BatchEditResultV9.InvalidQuantity,
            service.update(batchId, 20_100L, 50, null, -1, null)
        )
        assertEquals(1L, database.batchDao().getById(batchId)!!.qtyRemaining)
        assertEquals(1, database.stockMovementDao().forBatch(batchId).size)
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun basicPriceEditIsAuditedWithoutChangingActualCostOrFrozenSaleAllocation() = runBlocking {
        val database = newDatabase()
        val itemId = database.itemDao().insert(
            ItemEntity(tradeName = "Basic price audit", createdAt = now)
        )
        val batchId = database.batchDao().insert(
            BatchEntity(
                itemId = itemId,
                source = BatchSource.OPENING,
                qtyReceived = 2,
                qtyRemaining = 2,
                costRemaining = 200,
                unitCost = 100,
                basicPurchasePrice = 200,
                receivedAt = now
            )
        )
        val sql = database.openHelper.writableDatabase
        sql.execSQL(
            """INSERT INTO sales_invoices(displayNo,status,grossTotal,discountTotal,netTotal,cartUuid)
               VALUES('INV-BATCH-PRICE','PENDING',100,0,100,'batch-price-cart')"""
        )
        val saleId = sql.query("SELECT saleId FROM sales_invoices WHERE cartUuid='batch-price-cart'").use {
            check(it.moveToFirst())
            it.getLong(0)
        }
        sql.execSQL(
            """INSERT INTO sales_lines(saleId,itemId,unitType,qty,stripsPerBoxFrozen,baseQty,unitPrice,lineDiscount,lineTotal)
               VALUES($saleId,$itemId,'BOX',1,1,1,100,0,100)"""
        )
        val lineId = sql.query("SELECT lineId FROM sales_lines WHERE saleId=$saleId").use {
            check(it.moveToFirst())
            it.getLong(0)
        }
        sql.execSQL(
            """INSERT INTO sale_allocations(lineId,batchId,qtyBase,revenueFrozen,costFrozen,referenceCostFrozen,basicPurchasePriceFrozen)
               VALUES($lineId,$batchId,1,100,100,100,200)"""
        )

        val result = BatchEditServiceV9(database, FixedAppClock(now + 1)).update(
            batchId = batchId,
            expiryDate = null,
            unitCost = 100,
            salePrice = null,
            qtyRemaining = 2,
            basicPurchasePrice = 350
        )
        assertTrue(result is BatchEditResultV9.Saved)
        val updated = database.batchDao().getById(batchId)!!
        assertEquals(350L, updated.basicPurchasePrice)
        assertEquals(200L, updated.costRemaining)

        sql.query("SELECT basicPurchasePriceFrozen,costFrozen FROM sale_allocations WHERE lineId=$lineId").use {
            assertTrue(it.moveToFirst())
            assertEquals(200L, it.getLong(0))
            assertEquals(100L, it.getLong(1))
        }
        sql.query("SELECT oldValue,newValue FROM item_changes WHERE fieldName='batch.basicPurchasePrice'").use {
            assertTrue(it.moveToFirst())
            assertEquals("200", it.getString(0))
            assertEquals("350", it.getString(1))
        }
    }

    private fun newDatabase(): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        return Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also { db = it }
    }
}
