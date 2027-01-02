package com.example.myapplication.data.v9.db

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class PharmacyDatabaseV9MigrationTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testDb = "room9_supplier_request_uuid_migration.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        PharmacyDatabaseV9::class.java
    )

    @Test fun migration9To10PreservesLegacySupplierEntriesAndAddsUniqueNullableKey() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 9).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Legacy Supplier',1,1)")
            execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status) VALUES(1,'PAYMENT',50,1,'ACTIVE')")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 10, true, PharmacyDatabaseV9.MIGRATION_9_10
        )
        migrated.query("SELECT amount,requestUuid FROM supplier_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(50L, it.getLong(0))
            assertTrue(it.isNull(1))
        }
        migrated.execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status,requestUuid) VALUES(1,'PAYMENT',1,2,'ACTIVE','cccccccc-cccc-4ccc-8ccc-cccccccccccc')")
        var duplicateRejected = false
        try {
            migrated.execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status,requestUuid) VALUES(1,'PAYMENT',1,3,'ACTIVE','cccccccc-cccc-4ccc-8ccc-cccccccccccc')")
        } catch (_: Exception) {
            duplicateRejected = true
        }
        assertTrue(duplicateRejected)
        migrated.close()
        context.deleteDatabase(testDb)
    }


    @Test fun migration11To12PreservesHistoricalRowsAndAddsNullableUniqueExpenseLink() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 11).apply {
            execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(100,'Rent','Old expense',500,'ACTIVE')")
            execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status) VALUES(100,'CASH_OUT',500,'Old cash out','ACTIVE')")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 12, true, PharmacyDatabaseV9.MIGRATION_11_12
        )
        migrated.query("SELECT expenseId FROM cash_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertTrue(it.isNull(0))
        }
        migrated.query("SELECT amount,status FROM expenses WHERE expenseId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(500L, it.getLong(0))
            assertEquals("ACTIVE", it.getString(1))
        }
        migrated.query("SELECT amount,status FROM cash_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(500L, it.getLong(0))
            assertEquals("ACTIVE", it.getString(1))
        }

        migrated.execSQL("INSERT INTO expenses(expenseDate,category,description,amount,status) VALUES(200,'Utilities',NULL,700,'ACTIVE')")
        migrated.execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status,expenseId) VALUES(200,'CASH_OUT',700,'Utilities', 'ACTIVE', 2)")
        var duplicateRejected = false
        try {
            migrated.execSQL("INSERT INTO cash_entries(entryDate,type,amount,note,status,expenseId) VALUES(201,'CASH_OUT',700,'Duplicate', 'ACTIVE', 2)")
        } catch (_: Exception) {
            duplicateRejected = true
        }
        assertTrue(duplicateRejected)
        migrated.close()
        context.deleteDatabase(testDb)
    }

    @Test fun migration10To11PreservesLegacySupplierEntriesAndAddsPreviewSnapshotColumns() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 10).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Legacy Supplier',1,1)")
            execSQL("INSERT INTO supplier_entries(supplierId,type,amount,entryDate,status) VALUES(1,'PAYMENT',75,1,'ACTIVE')")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 11, true, PharmacyDatabaseV9.MIGRATION_10_11
        )
        migrated.query("SELECT amount FROM supplier_entries WHERE entryId=1").use {
            assertTrue(it.moveToFirst())
            assertEquals(75L, it.getLong(0))
        }

        val expectedColumns = setOf(
            "previewedAt",
            "previewQtyReceived",
            "previewQtyRemaining",
            "previewCostRemaining",
            "previewUnitCost",
            "previewLastMovementId"
        )
        val actualColumns = mutableSetOf<String>()
        migrated.query("PRAGMA table_info(purchase_corrections)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) actualColumns += cursor.getString(nameIndex)
        }
        assertTrue(actualColumns.contains("previewedAt"))
        val lineColumns = mutableSetOf<String>()
        migrated.query("PRAGMA table_info(purchase_correction_lines)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) lineColumns += cursor.getString(nameIndex)
        }
        assertTrue(lineColumns.containsAll(expectedColumns - "previewedAt"))
        migrated.close()
        context.deleteDatabase(testDb)
    }
    @Test
    fun migration12To13ConvertsLegacyMillisAndPreservesEpochDayAndNulls() {
        context.deleteDatabase(testDb)
        val epochDay = LocalDate.of(2030, 1, 15).toEpochDay()
        val legacyMillis = Math.multiplyExact(epochDay, 86_400_000L)

        helper.createDatabase(testDb, 12).apply {
            execSQL("INSERT INTO suppliers(name,isActive,createdAt) VALUES('Expiry Supplier',1,1)")
            execSQL("""INSERT INTO items(
                tradeName,activeIngredient,strength,dosageForm,company,category,
                requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES('Expiry Item','','','','','',0,0,1,1,1)""")
            execSQL("""INSERT INTO purchase_invoices(
                supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(1,'CONFIRMED',1,0,300,'expiry-migration-test',1,2)""")
            execSQL("""INSERT INTO purchase_lines(
                lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                expiryDate,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES
                (1,1,1,1,1,0,100,0,$legacyMillis,0,1,0,100,100,0),
                (2,1,1,1,1,0,100,0,$epochDay,0,1,0,100,100,0),
                (3,1,1,1,1,0,100,0,NULL,0,1,0,100,100,0)""")
            execSQL("""INSERT INTO batches(
                itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,qtyReceived,qtyRemaining,
                qtySupplierReturned,costRemaining,unitCost,costIsEstimated,salePrice,expiryDate,receivedAt,isSellable
            ) VALUES
                (1,1,'PURCHASE',1,NULL,1,1,0,100,100,0,200,$legacyMillis,1,1),
                (1,1,'PURCHASE',2,NULL,1,1,0,100,100,0,200,$epochDay,1,1),
                (1,1,'PURCHASE',3,NULL,1,1,0,100,100,0,200,NULL,1,1)""")
            execSQL("""CREATE TRIGGER trg_v9_purchase_line_posted_immutable
                BEFORE UPDATE ON purchase_lines
                WHEN COALESCE((SELECT status FROM purchase_invoices WHERE purchaseId = OLD.purchaseId), '') <> 'DRAFT'
                BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_IMMUTABLE'); END""")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 13, true, PharmacyDatabaseV9.MIGRATION_12_13
        )
        try {
            migrated.query("SELECT expiryDate FROM purchase_lines ORDER BY lineId").use {
                assertTrue(it.moveToFirst())
                assertEquals(epochDay, it.getLong(0))
                assertTrue(it.moveToNext())
                assertEquals(epochDay, it.getLong(0))
                assertTrue(it.moveToNext())
                assertTrue(it.isNull(0))
            }
            migrated.query("SELECT expiryDate FROM batches ORDER BY batchId").use {
                assertTrue(it.moveToFirst())
                assertEquals(epochDay, it.getLong(0))
                assertTrue(it.moveToNext())
                assertEquals(epochDay, it.getLong(0))
                assertTrue(it.moveToNext())
                assertTrue(it.isNull(0))
            }

            var postedLineUpdateRejected = false
            try {
                migrated.execSQL("UPDATE purchase_lines SET expiryDate = " + (epochDay + 1) + " WHERE lineId = 1")
            } catch (_: Exception) {
                postedLineUpdateRejected = true
            }
            assertTrue("Posted purchase-line protection must be restored after migration", postedLineUpdateRejected)

            // The migration remains safe to rerun while the posted-line guard is present.
            PharmacyDatabaseV9.MIGRATION_12_13.migrate(migrated)
            migrated.query("SELECT expiryDate FROM batches ORDER BY batchId").use {
                assertTrue(it.moveToFirst())
                assertEquals(epochDay, it.getLong(0))
                assertTrue(it.moveToNext())
                assertEquals(epochDay, it.getLong(0))
            }
        } finally {
            migrated.close()
            context.deleteDatabase(testDb)
        }
    }


    @Test
    fun migration14To15NormalizesConfirmedPurchaseExpiryAndRestoresPostedLineProtection() {
        context.deleteDatabase(testDb)
        val expiryDay = LocalDate.of(2030, 1, 15).toEpochDay()
        val expectedMonthEnd = LocalDate.of(2030, 1, 31).toEpochDay()

        helper.createDatabase(testDb, 14).apply {
            execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Expiry Supplier',1,1)")
            execSQL("""INSERT INTO items(
                itemId,tradeName,activeIngredient,strength,dosageForm,company,category,
                requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES(1,'Expiry Item','','','','','',0,0,1,1,1)""")
            execSQL("""INSERT INTO purchase_invoices(
                purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(1,1,'CONFIRMED',1,0,100,'expiry-month-end-test',1,2)""")
            execSQL("""INSERT INTO purchase_lines(
                lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                expiryDate,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(1,1,1,1,1,0,100,0,$expiryDay,0,1,0,100,100,0)""")
            execSQL("""INSERT INTO batches(
                batchId,itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,qtyReceived,qtyRemaining,
                qtySupplierReturned,costRemaining,unitCost,costIsEstimated,salePrice,expiryDate,receivedAt,isSellable
            ) VALUES(1,1,1,'PURCHASE',1,NULL,1,1,0,100,100,0,200,$expiryDay,1,1)""")
            execSQL("""CREATE TRIGGER trg_v9_purchase_line_posted_immutable
                BEFORE UPDATE ON purchase_lines
                WHEN COALESCE((SELECT status FROM purchase_invoices WHERE purchaseId = OLD.purchaseId), '') <> 'DRAFT'
                BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_PURCHASE_LINE_IMMUTABLE'); END""")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 15, true, PharmacyDatabaseV9.MIGRATION_14_15
        )
        try {
            migrated.query("SELECT expiryDate FROM purchase_lines WHERE lineId=1").use {
                assertTrue(it.moveToFirst())
                assertEquals(expectedMonthEnd, it.getLong(0))
            }
            migrated.query("SELECT expiryDate FROM batches WHERE batchId=1").use {
                assertTrue(it.moveToFirst())
                assertEquals(expectedMonthEnd, it.getLong(0))
            }

            var postedLineUpdateRejected = false
            try {
                migrated.execSQL("UPDATE purchase_lines SET expiryDate = " + (expectedMonthEnd + 1) + " WHERE lineId = 1")
            } catch (_: Exception) {
                postedLineUpdateRejected = true
            }
            assertTrue("Posted purchase-line protection must be restored after migration", postedLineUpdateRejected)
        } finally {
            migrated.close()
            context.deleteDatabase(testDb)
        }
    }

    @Test
    fun migration15To16FreezesReferenceCostForPurchasedAndOpeningAllocations() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb,15).apply {
            execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Supplier',1,1)")
            execSQL("""INSERT INTO items(itemId,tradeName,activeIngredient,strength,dosageForm,company,category,requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry)
                VALUES(1,'Purchased item','','','','','',0,0,1,1,0),(2,'Opening item','','','','','',0,0,1,1,0)""")
            execSQL("""INSERT INTO purchase_invoices(purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt)
                VALUES(1,1,'CONFIRMED',1,0,100,'purchase-1',1,1)""")
            execSQL("""INSERT INTO purchase_lines(lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta)
                VALUES(1,1,1,1,1,1,100,0,0,1,1,100,50,0)""")
            execSQL("""INSERT INTO batches(batchId,itemId,baseUnitsPerBox,source,purchaseLineId,qtyReceived,qtyRemaining,qtySupplierReturned,costRemaining,unitCost,costIsEstimated,receivedAt,isSellable)
                VALUES(1,1,1,'PURCHASE',1,2,1,0,50,50,0,1,1),(2,2,1,'OPENING',NULL,2,1,0,80,40,0,1,1)""")
            execSQL("""INSERT INTO sales_invoices(saleId,displayNo,status,confirmedAt,grossTotal,discountTotal,netTotal,cartUuid)
                VALUES(1,'INV-1','CONFIRMED',10,200,0,200,'cart-1'),(2,'INV-2','CONFIRMED',11,100,0,100,'cart-2')""")
            execSQL("""INSERT INTO sales_lines(lineId,saleId,itemId,unitType,qty,stripsPerBoxFrozen,baseQty,unitPrice,lineDiscount,lineTotal)
                VALUES(1,1,1,'BOX',2,1,2,100,0,200),(2,2,2,'BOX',1,1,1,100,0,100)""")
            execSQL("""INSERT INTO sale_allocations(allocId,lineId,batchId,qtyBase,revenueFrozen,costFrozen)
                VALUES(1,1,1,2,200,50),(2,2,2,1,100,40)""")
            execSQL("""CREATE TRIGGER trg_v9_allocations_no_update BEFORE UPDATE ON sale_allocations
                BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ALLOCATION_IMMUTABLE'); END""")
            close()
        }
        val migrated=helper.runMigrationsAndValidate(testDb,16,true,PharmacyDatabaseV9.MIGRATION_15_16)
        try{migrated.query("SELECT referenceCostFrozen FROM sale_allocations ORDER BY allocId").use{
            assertTrue(it.moveToFirst());assertEquals(200L,it.getLong(0))
            assertTrue(it.moveToNext());assertEquals(40L,it.getLong(0))
        }}finally{migrated.close();context.deleteDatabase(testDb)}
    }



    @Test
    fun migration16To17SeparatesBasicPurchasePriceAndPreservesUnknownOpeningPrices() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 16).apply {
            execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Supplier',1,1)")
            execSQL("""INSERT INTO items(
                itemId,tradeName,activeIngredient,strength,dosageForm,company,category,
                requiresPrescription,reorderLevel,isActive,createdAt,requiresExpiry
            ) VALUES
                (1,'Purchased item','','','','','',0,0,1,1,0),
                (2,'Opening item','','','','','',0,0,1,1,0)""")
            execSQL("""INSERT INTO purchase_invoices(
                purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(1,1,'CONFIRMED',1,0,200,'basic-price-migration',1,2)""")
            execSQL("""INSERT INTO purchase_lines(
                lineId,purchaseId,itemId,baseUnitsPerBox,paidQty,freeQty,lineTotal,lineDiscount,
                costIsEstimated,paidBoxes,freeBoxes,unitPurchasePrice,unitCost,initialRoundingDelta
            ) VALUES(1,1,1,1,2,0,200,0,0,2,0,100,100,0)""")
            execSQL("""INSERT INTO batches(
                batchId,itemId,baseUnitsPerBox,source,purchaseLineId,parentBatchId,qtyReceived,qtyRemaining,
                qtySupplierReturned,costRemaining,unitCost,costIsEstimated,receivedAt,isSellable
            ) VALUES
                (1,1,1,'PURCHASE',1,NULL,2,1,0,50,50,0,2,1),
                (2,2,1,'OPENING',NULL,NULL,1,1,0,40,40,0,2,1)""")
            execSQL("""INSERT INTO sales_invoices(
                saleId,displayNo,status,confirmedAt,grossTotal,discountTotal,netTotal,cartUuid
            ) VALUES
                (1,'INV-BASIC-1','CONFIRMED',3,150,0,150,'basic-cart-1'),
                (2,'INV-BASIC-2','CONFIRMED',4,100,0,100,'basic-cart-2')""")
            execSQL("""INSERT INTO sales_lines(
                lineId,saleId,itemId,unitType,qty,stripsPerBoxFrozen,baseQty,unitPrice,lineDiscount,lineTotal
            ) VALUES
                (1,1,1,'BOX',1,1,1,150,0,150),
                (2,2,2,'BOX',1,1,1,100,0,100)""")
            execSQL("""INSERT INTO sale_allocations(
                allocId,lineId,batchId,qtyBase,revenueFrozen,costFrozen,referenceCostFrozen
            ) VALUES
                (1,1,1,1,150,50,100),
                (2,2,2,1,100,40,40)""")
            execSQL("""CREATE TRIGGER trg_v9_allocations_no_update
                BEFORE UPDATE ON sale_allocations
                BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ALLOCATION_IMMUTABLE'); END""")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 17, true, PharmacyDatabaseV9.MIGRATION_16_17
        )
        try {
            migrated.query("SELECT basicPurchasePrice FROM batches ORDER BY batchId").use {
                assertTrue(it.moveToFirst())
                assertEquals(100L, it.getLong(0))
                assertTrue(it.moveToNext())
                assertTrue("Opening-stock basic price must remain unknown", it.isNull(0))
            }
            migrated.query(
                "SELECT basicPurchasePriceFrozen FROM sale_allocations ORDER BY allocId"
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals(100L, it.getLong(0))
                assertTrue(it.moveToNext())
                assertTrue("Opening allocation basic price must remain unknown", it.isNull(0))
            }

            var allocationUpdateRejected = false
            try {
                migrated.execSQL(
                    "UPDATE sale_allocations SET basicPurchasePriceFrozen=999 WHERE allocId=1"
                )
            } catch (_: Exception) {
                allocationUpdateRejected = true
            }
            assertTrue("Allocation append-only protection must be restored", allocationUpdateRejected)
        } finally {
            migrated.close()
            context.deleteDatabase(testDb)
        }
    }


    @Test
    fun migration17To18AddsBasicPricePreviewSnapshotAndInvalidatesOldDraftPreviews() {
        context.deleteDatabase(testDb)
        helper.createDatabase(testDb, 17).apply {
            execSQL("INSERT INTO suppliers(supplierId,name,isActive,createdAt) VALUES(1,'Migration Supplier',1,1)")
            execSQL("""INSERT INTO purchase_invoices(
                purchaseId,supplierId,status,invoiceDate,generalDiscount,netTotal,requestUuid,createdAt,confirmedAt
            ) VALUES(1,1,'CONFIRMED',1,0,100,'migration18-purchase',1,2)""")
            execSQL("""INSERT INTO purchase_corrections(
                correctionId,purchaseId,requestUuid,correctionDate,reason,status,supplierAmountDelta,createdAt,ledgerMark,previewedAt
            ) VALUES(1,1,'migration18-correction',3,'legacy preview','DRAFT',0,3,0,123)""")
            close()
        }

        val migrated = helper.runMigrationsAndValidate(
            testDb, 18, true, PharmacyDatabaseV9.MIGRATION_17_18
        )
        try {
            migrated.query("SELECT previewedAt FROM purchase_corrections WHERE correctionId=1").use {
                assertTrue(it.moveToFirst())
                assertTrue("Pre-V18 draft previews must be invalidated", it.isNull(0))
            }
            val columns = mutableMapOf<String, Pair<Int, String?>>()
            migrated.query("PRAGMA table_info(purchase_correction_lines)").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
                val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
                while (cursor.moveToNext()) {
                    columns[cursor.getString(nameIndex)] = cursor.getInt(notNullIndex) to
                        if (cursor.isNull(defaultIndex)) null else cursor.getString(defaultIndex)
                }
            }
            assertTrue(columns.containsKey("previewBasicPurchasePrice"))
            assertEquals(1, columns["previewBasicPurchasePriceCaptured"]?.first)
            assertEquals("0", columns["previewBasicPurchasePriceCaptured"]?.second)
        } finally {
            migrated.close()
            context.deleteDatabase(testDb)
        }
    }

}
