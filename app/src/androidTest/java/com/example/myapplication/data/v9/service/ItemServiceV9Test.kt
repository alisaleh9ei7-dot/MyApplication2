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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ItemServiceV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "item_service_v9_test.db"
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
    fun createNormalizesFieldsAndRejectsDuplicateNaturalKeyAndBarcode() = runBlocking {
        val database = newDatabase()
        val service = ItemServiceV9(database, FixedAppClock(1_800_000_000_000L))
        val draft = ItemDraftV9(
            tradeName = "  Panadol  ",
            activeIngredient = " Paracetamol ",
            strength = " 500 mg ",
            dosageForm = " Tablet ",
            company = " Acme ",
            barcode = " 123456 ",
            boxSalePrice = 25_000L,
            reorderLevel = 3L,
            requiresExpiry = true
        )

        val first = service.create(draft) as ItemSaveResultV9.Saved
        val saved = database.itemDao().getById(first.itemId)!!
        assertEquals("Panadol", saved.tradeName)
        assertEquals("Paracetamol", saved.activeIngredient)
        assertEquals("123456", saved.barcode)
        assertEquals(25_000L, saved.boxSalePrice)
        assertEquals(3L, saved.reorderLevel)
        assertTrue(saved.requiresExpiry)
        assertNull(saved.stripsPerBox)

        assertEquals(ItemSaveResultV9.DuplicateNaturalKey, service.create(draft.copy(barcode = "654321")))
        assertEquals(
            ItemSaveResultV9.DuplicateBarcode,
            service.create(draft.copy(tradeName = "Different Item", barcode = "123456"))
        )
        assertEquals(1, database.itemDao().search("Pana", true, 20).size)
    }

    @Test
    fun updateChangesCatalogFieldsAndDeactivationRetainsTheItem() = runBlocking {
        val database = newDatabase()
        val service = ItemServiceV9(database, FixedAppClock(1_800_000_000_000L))
        val created = service.create(ItemDraftV9(tradeName = "Original")) as ItemSaveResultV9.Saved
        val original = database.itemDao().getById(created.itemId)!!

        val update = service.update(
            created.itemId,
            ItemDraftV9(
                tradeName = "Updated",
                dosageForm = "Capsule",
                boxSalePrice = 50_000L,
                reorderLevel = 5L
            )
        )
        assertEquals(ItemSaveResultV9.Saved(created.itemId), update)

        val changed = database.itemDao().getById(created.itemId)!!
        assertEquals("Updated", changed.tradeName)
        assertEquals("Capsule", changed.dosageForm)
        assertEquals(original.createdAt, changed.createdAt)
        assertTrue(changed.isActive)

        assertEquals(ItemActiveResultV9.Updated, service.setActive(created.itemId, false))
        val inactive = database.itemDao().getById(created.itemId)!!
        assertFalse(inactive.isActive)
        assertEquals("Updated", inactive.tradeName)
        assertEquals(ItemActiveResultV9.Unchanged, service.setActive(created.itemId, false))
        assertEquals(ItemSaveResultV9.ItemNotFound, service.update(Long.MAX_VALUE, ItemDraftV9("Missing")))
    }

    @Test
    fun invalidCatalogValuesAreRejectedBeforeWriting() = runBlocking {
        val database = newDatabase()
        val service = ItemServiceV9(database, FixedAppClock(1_800_000_000_000L))

        assertEquals(ItemSaveResultV9.InvalidName, service.create(ItemDraftV9("   ")))
        assertEquals(
            ItemSaveResultV9.InvalidReorderLevel,
            service.create(ItemDraftV9("Valid", reorderLevel = -1L))
        )
        assertEquals(
            ItemSaveResultV9.InvalidSalePrice,
            service.create(ItemDraftV9("Negative Price", boxSalePrice = -1L))
        )
        assertEquals(
            ItemSaveResultV9.InvalidSalePrice,
            service.create(ItemDraftV9("Zero Price", boxSalePrice = 0L))
        )
        val exactPrice = service.create(
            ItemDraftV9("Exact Price", boxSalePrice = 12_345L)
        ) as ItemSaveResultV9.Saved
        assertEquals(12_345L, database.itemDao().getById(exactPrice.itemId)!!.boxSalePrice)
        assertEquals(1, database.itemDao().search("", true, 20).size)
    }

    private fun newDatabase(): PharmacyDatabaseV9 {
        context.deleteDatabase(dbName)
        return Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also { db = it }
    }
}
