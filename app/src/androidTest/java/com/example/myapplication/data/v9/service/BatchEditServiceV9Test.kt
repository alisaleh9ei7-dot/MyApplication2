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
            qtyRemaining = 3
        )
        assertTrue(result is BatchEditResultV9.Saved)
        val saved = database.batchDao().getById(batchId)!!
        assertEquals(3L, saved.qtyRemaining)
        assertEquals(320L, saved.costRemaining)
        assertEquals(120L, saved.unitCost)
        assertEquals(650L, saved.salePrice)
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
            qtyRemaining = saved.qtyRemaining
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
            qtyRemaining = 1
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
            service.update(batchId, null, 50, null, 1)
        )
        assertEquals(
            BatchEditResultV9.InvalidQuantity,
            service.update(batchId, 20_100L, 50, null, -1)
        )
        assertEquals(1L, database.batchDao().getById(batchId)!!.qtyRemaining)
        assertEquals(1, database.stockMovementDao().forBatch(batchId).size)
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    private fun newDatabase(): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        return Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also { db = it }
    }
}
