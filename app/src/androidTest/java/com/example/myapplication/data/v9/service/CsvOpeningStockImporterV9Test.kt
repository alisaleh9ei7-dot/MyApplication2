package com.example.myapplication.data.v9.service

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
class CsvOpeningStockImporterV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "v9_csv_opening_stock_pilot_test.db"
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
    fun zeroSalePriceIsReportedAndNeverWritten() = runBlocking {
        val database = newDatabase()
        val importer = importer(database)
        val preview = importer.preview(itemsCsv(price = 0L), batchesCsv(price = 0L))

        assertFalse(preview.canImport)
        assertTrue(preview.errors.any { it.contains("أكبر من صفر") })
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM items"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM batches"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun validPreviewImportsOnlyOpeningBatchesAndPassesVerifier() = runBlocking {
        val database = newDatabase()
        val importer = importer(database)
        val preview = importer.preview(itemsCsv(price = 100_000L), batchesCsv(price = 100_000L))

        assertTrue(preview.errors.joinToString(), preview.canImport)
        assertEquals(1, preview.itemCount)
        assertEquals(1, preview.batchCount)
        assertEquals(2L, preview.totalQtyBoxes)
        assertEquals(100_000L, preview.totalCostRemaining)

        val result = importer.apply(preview)
        assertEquals(1, result.importedItems)
        assertEquals(1, result.importedBatches)
        assertEquals(2L, result.totalQtyBoxes)
        assertEquals(100_000L, result.totalCostRemaining)
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM items"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM batches WHERE source = 'OPENING'"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM stock_movements WHERE type = 'OPENING'"))
        assertEquals(2L, scalar(database, "SELECT qtyRemaining FROM batches"))
        assertEquals(100_000L, scalar(database, "SELECT costRemaining FROM batches"))
        assertEquals(1L, scalar(database, "SELECT baseUnitsPerBox FROM batches"))
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun applyRollsBackAllWritesWhenSecondBatchInsertFails() = runBlocking {
        val database = newDatabase()
        val importer = importer(database)

        val preview = importer.preview(
            itemsCsv(price = 100_000L, qty = 5L),
            batchesCsv(price = 100_000L, qty = 2L) +
                "TEST-001-B2,TEST-001,3,150000,2030-01-31,50000,100000\n"
        )

        assertTrue(preview.errors.joinToString(), preview.canImport)
        assertEquals(1, preview.itemCount)
        assertEquals(2, preview.batchCount)
        assertEquals(5L, preview.totalQtyBoxes)

        database.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER test_fail_second_csv_batch
            BEFORE INSERT ON batches
            WHEN NEW.qtyReceived = 3
            BEGIN
                SELECT RAISE(ABORT, 'forced test failure');
            END
            """.trimIndent()
        )

        var failure: Exception? = null
        try {
            importer.apply(preview)
        } catch (e: Exception) {
            failure = e
        } finally {
            database.openHelper.writableDatabase.execSQL(
                "DROP TRIGGER IF EXISTS test_fail_second_csv_batch"
            )
        }

        assertTrue("Expected the second batch insert to fail", failure != null)

        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM items"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM batches"))
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM stock_movements"))

        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun actualFiveItemPilotCsvAcceptsExactSourceSalePrices() = runBlocking {
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val itemsCsv = testAssets.open("csv_pilot_5_items.csv").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val batchesCsv = testAssets.open("csv_pilot_5_batches.csv").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val database = newDatabase()
        val importer = importer(database)
        val preview = importer.preview(itemsCsv, batchesCsv)

        assertEquals(5, preview.itemCount)
        assertEquals(8, preview.batchCount)
        assertEquals(18L, preview.totalQtyBoxes)
        assertEquals(2_595_000L, preview.totalCostRemaining)
        assertTrue(preview.errors.joinToString(), preview.canImport)
        assertTrue(preview.errors.isEmpty())
        assertEquals(
            mapOf(
                "MAG B FAM" to 810_000L,
                "VIMAX" to 200_000L,
                "ابيكسازور 2.5" to 265_000L,
                "اتورفيكس 10" to 120_000L,
                "اتوكائين" to 60_000L
            ),
            preview.items.associate { it.tradeName to it.boxSalePrice }
        )
        assertTrue(preview.warnings.any { it.contains("دون تقريب تلقائي") })

        val result = importer.apply(preview)
        assertEquals(5, result.importedItems)
        assertEquals(8, result.importedBatches)
        assertEquals(18L, result.totalQtyBoxes)
        assertEquals(2_595_000L, result.totalCostRemaining)
        assertEquals(2_595_000L, scalar(database, "SELECT SUM(costRemaining) FROM batches"))
        assertEquals(5L, scalar(database, "SELECT COUNT(*) FROM items"))
        assertEquals(8L, scalar(database, "SELECT COUNT(*) FROM batches WHERE source = 'OPENING'"))
        assertEquals(8L, scalar(database, "SELECT COUNT(*) FROM stock_movements WHERE type = 'OPENING'"))
        assertEquals(18L, scalar(database, "SELECT SUM(qtyRemaining) FROM batches"))
        assertEquals(18L, scalar(database, "SELECT SUM(qtyDelta) FROM stock_movements WHERE type = 'OPENING'"))
        assertEquals(810_000L, scalar(database, "SELECT boxSalePrice FROM items WHERE tradeName = 'MAG B FAM'"))
        assertEquals(200_000L, scalar(database, "SELECT boxSalePrice FROM items WHERE tradeName = 'VIMAX'"))
        assertEquals(265_000L, scalar(database, "SELECT boxSalePrice FROM items WHERE tradeName = 'ابيكسازور 2.5'"))
        assertEquals(120_000L, scalar(database, "SELECT boxSalePrice FROM items WHERE tradeName = 'اتورفيكس 10'"))
        assertEquals(60_000L, scalar(database, "SELECT boxSalePrice FROM items WHERE tradeName = 'اتوكائين'"))
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun remainingCostIsAuthoritativeAndDisplayUnitCostIsDerived() = runBlocking {
        val database = newDatabase()
        val importer = importer(database)
        val preview = importer.preview(
            itemsCsv(price = 100_000L, qty = 3L),
            batchesCsv(price = 100_000L, qty = 3L, remainingCost = 100_001L, sourceUnitCost = 50_000L)
        )

        assertTrue(preview.errors.joinToString(), preview.canImport)
        importer.apply(preview)

        assertEquals(100_001L, scalar(database, "SELECT costRemaining FROM batches"))
        assertEquals(33_333L, scalar(database, "SELECT unitCost FROM batches"))
        assertTrue(DatabaseVerifierV9.verify(database.openHelper.writableDatabase).isValid)
    }

    @Test
    fun anyExistingApplicationTableBlocksImport() = runBlocking {
        val database = newDatabase()
        val importer = importer(database)
        val preview = importer.preview(itemsCsv(price = 100_000L), batchesCsv(price = 100_000L))
        assertTrue(preview.canImport)
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO settings (\"key\", value, description) VALUES ('pilot-test', 'present', 'must block import')"
        )
        assertTrue(importer.emptyDatabaseError()?.contains("settings") == true)

        var rejected = false
        try {
            importer.apply(preview)
        } catch (_: IllegalStateException) {
            rejected = true
        }

        assertTrue(rejected)
        assertEquals(0L, scalar(database, "SELECT COUNT(*) FROM items"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM settings"))
    }

    @Test
    fun secondApplyIsRejectedBecausePilotDatabaseIsNoLongerEmpty() = runBlocking {
        val database = newDatabase()
        val importer = importer(database)
        val preview = importer.preview(itemsCsv(price = 100_000L), batchesCsv(price = 100_000L))
        assertTrue(preview.canImport)
        importer.apply(preview)

        var rejected = false
        try {
            importer.apply(preview)
        } catch (_: IllegalStateException) {
            rejected = true
        }
        assertTrue(rejected)
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM items"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM batches"))
        assertEquals(1L, scalar(database, "SELECT COUNT(*) FROM stock_movements"))
    }

    @Test
    fun duplicateColumnNamesAreRejected() {
        val malformedItems = itemsCsv(price = 100_000L)
            .replace("tradeName,dosageForm", "tradeName,tradeName,dosageForm")
        val preview = importer(newDatabase()).preview(
            malformedItems,
            batchesCsv(price = 100_000L)
        )

        assertFalse(preview.canImport)
        assertTrue(preview.errors.any { it.contains("أسماء أعمدة مكررة") })
    }

    @Test
    fun rowsWithExtraColumnsAreRejected() {
        val malformedItems = itemsCsv(price = 100_000L)
            .replace("100000,0,false,2", "100000,0,false,2,UNEXPECTED")
        val preview = importer(newDatabase()).preview(
            malformedItems,
            batchesCsv(price = 100_000L)
        )

        assertFalse(preview.canImport)
        assertTrue(preview.errors.any { it.contains("عدد الأعمدة لا يطابق") })
    }

    @Test
    fun quoteInsideUnquotedFieldIsRejected() {
        val malformedItems = itemsCsv(price = 100_000L)
            .replace("Test item", "Test \"item\"")
        val preview = importer(newDatabase()).preview(
            malformedItems,
            batchesCsv(price = 100_000L)
        )

        assertFalse(preview.canImport)
        assertTrue(preview.errors.any { it.contains("اقتباساً داخل حقل غير مقتبس") })
    }

    @Test
    fun charactersAfterClosingQuoteAreRejected() {
        val malformedItems = itemsCsv(price = 100_000L)
            .replace("Test item", "\"Test item\"suffix")
        val preview = importer(newDatabase()).preview(
            malformedItems,
            batchesCsv(price = 100_000L)
        )

        assertFalse(preview.canImport)
        assertTrue(preview.errors.any { it.contains("أحرفاً بعد إغلاق") })
    }

    @Test
    fun validQuotedFieldsAndEscapedQuotesAreAccepted() {
        val validItems = itemsCsv(price = 100_000L)
            .replace("Test item", "\"Test, \"\"quoted\"\" item\"")
        val preview = importer(newDatabase()).preview(
            validItems,
            batchesCsv(price = 100_000L)
        )

        assertTrue(preview.errors.joinToString(), preview.canImport)
        assertEquals("Test, \"quoted\" item", preview.items.single().tradeName)
    }

    private fun importer(database: PharmacyDatabaseV9) = CsvOpeningStockImporterV9(
        database,
        FixedAppClock(now, TimeZone.getTimeZone("UTC"))
    )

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

    private fun itemsCsv(price: Long, qty: Long = 2L) = """source_item_id,tradeName,dosageForm,company,category,barcode,requiresPrescription,stripsPerBox,boxSalePrice_scaled,reorderLevel_boxes,requiresExpiry,source_qty_boxes
TEST-001,Test item,Tablet,TestCo,Category,,false,,$price,0,false,$qty
"""

    private fun batchesCsv(
        price: Long,
        qty: Long = 2L,
        remainingCost: Long = 100_000L,
        sourceUnitCost: Long = 50_000L
    ) = """source_batch_id,source_item_id,qty_boxes,remaining_cost_scaled,expiry_date,source_unit_cost,source_sale_price
TEST-001-B1,TEST-001,$qty,$remainingCost,2030-01-31,$sourceUnitCost,$price
"""

    private fun scalar(database: PharmacyDatabaseV9, query: String): Long =
        database.openHelper.writableDatabase.query(query).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
}
