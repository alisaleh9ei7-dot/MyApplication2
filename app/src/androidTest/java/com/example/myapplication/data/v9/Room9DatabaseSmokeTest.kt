package com.example.myapplication.data.v9

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Room9DatabaseSmokeTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val testDatabaseName = "room9_smoke_test.db"

    private var database: PharmacyDatabaseV9? = null

    @After
    fun tearDown() {
        database?.close()
        database = null
        context.deleteDatabase(testDatabaseName)
    }

    @Test
    fun createsCleanSchema_closes_reopens_andPassesIntegrityCheck() {
        context.deleteDatabase(testDatabaseName)

        database = Room.databaseBuilder(
            context,
            PharmacyDatabaseV9::class.java,
            testDatabaseName
        ).build()

        val firstSql = database!!.openHelper.writableDatabase
        assertExpectedTables(firstSql)

        val requiredColumns = mapOf(
            "items" to listOf("requiresExpiry"),
            "supplier_entries" to listOf("cancelReason", "cancelledAt"),
            "purchase_lines" to listOf(
                "paidBoxes", "freeBoxes", "unitPurchasePrice",
                "unitCost", "initialRoundingDelta"
            ),
            "stock_movements" to listOf(
                "customerReturnId", "purchaseCorrectionLineId"
            ),
            "customer_returns" to listOf(
                "allocId", "qtyBase", "refundAmount", "costAmount",
                "quarantineBatchId", "returnedAt", "reason"
            ),
            "purchase_corrections" to listOf(
                "purchaseId", "requestUuid", "correctionDate", "reason",
                "status", "supplierAmountDelta", "createdAt",
                "confirmedAt", "ledgerMark"
            ),
            "purchase_correction_lines" to listOf(
                "correctionId", "purchaseLineId", "batchId",
                "baseUnitsPerBox", "previousPaidBoxes", "correctedPaidBoxes",
                "previousFreeBoxes", "correctedFreeBoxes",
                "previousUnitPurchasePrice", "correctedUnitPurchasePrice",
                "previousLineTotal", "correctedLineTotal",
                "previousUnitCost", "correctedUnitCost",
                "qtyDeltaBase", "remainingCostDelta",
                "soldCostAdjustment", "roundingDelta"
            )
        )

        requiredColumns.forEach { (table, columns) ->
            val actualColumns = readColumns(firstSql, table)
            columns.forEach { column ->
                assertTrue("$table is missing column $column", column in actualColumns)
            }
        }

        // Verify the specified defaults are stored in SQLite, not just Kotlin.
        assertEquals("0", readDefault(firstSql, "items", "requiresExpiry"))
        listOf(
            "paidBoxes", "freeBoxes", "unitPurchasePrice",
            "unitCost", "initialRoundingDelta"
        ).forEach { column ->
            assertEquals("0", readDefault(firstSql, "purchase_lines", column))
        }
        assertEquals("0", readDefault(firstSql, "purchase_corrections", "ledgerMark"))

        // Confirm key unique indexes and foreign keys are physically present.
        assertTrue(
            readIndexNames(firstSql, "purchase_corrections")
                .contains("index_purchase_corrections_requestUuid")
        )
        assertTrue(
            readIndexNames(firstSql, "purchase_correction_lines")
                .contains("index_purchase_correction_lines_correctionId_purchaseLineId")
        )
        assertEquals(2, readForeignKeyCount(firstSql, "customer_returns"))
        assertEquals(3, readForeignKeyCount(firstSql, "purchase_correction_lines"))

        database!!.close()
        database = null

        // Reopen the same test file and ensure SQLite remains valid and empty.
        database = Room.databaseBuilder(
            context,
            PharmacyDatabaseV9::class.java,
            testDatabaseName
        ).build()

        val reopenedSql = database!!.openHelper.writableDatabase
        assertExpectedTables(reopenedSql)
        reopenedSql.query("PRAGMA integrity_check").use { cursor ->
            assertTrue("integrity_check returned no row", cursor.moveToFirst())
            assertEquals("ok", cursor.getString(0))
        }

        listOf(
            "items", "suppliers", "purchase_invoices", "purchase_lines",
            "batches", "stock_movements", "sales_invoices", "customer_returns",
            "purchase_corrections", "purchase_correction_lines"
        ).forEach { table ->
            reopenedSql.query("SELECT COUNT(*) FROM `$table`").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("$table should be empty in a new V9 database", 0, cursor.getInt(0))
            }
        }
    }

    private fun assertExpectedTables(sql: androidx.sqlite.db.SupportSQLiteDatabase) {
        val expected = setOf(
            "items", "item_changes", "suppliers", "supplier_entries",
            "purchase_invoices", "purchase_lines", "batches", "stock_movements",
            "sales_invoices", "sales_lines", "sale_allocations", "invoice_counters",
            "expenses", "cash_entries", "settings", "customer_returns",
            "purchase_corrections", "purchase_correction_lines"
        )

        val actual = mutableSetOf<String>()
        sql.query(
            "SELECT name FROM sqlite_master WHERE type='table' " +
                "AND name NOT IN ('android_metadata', 'room_master_table', 'sqlite_sequence')"
        ).use { cursor ->
            while (cursor.moveToNext()) actual += cursor.getString(0)
        }

        assertEquals("Unexpected V9 table set", expected, actual)
    }

    private fun readColumns(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String
    ): Set<String> {
        val columns = mutableSetOf<String>()
        sql.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) columns += cursor.getString(nameIndex)
        }
        return columns
    }

    private fun readDefault(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        column: String
    ): String? {
        sql.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == column) {
                    return cursor.getString(defaultIndex)?.trim('\'', '"')
                }
            }
        }
        throw AssertionError("Column $table.$column not found")
    }

    private fun readIndexNames(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String
    ): Set<String> {
        val names = mutableSetOf<String>()
        sql.query("PRAGMA index_list(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) names += cursor.getString(nameIndex)
        }
        return names
    }

    private fun readForeignKeyCount(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String
    ): Int {
        var count = 0
        sql.query("PRAGMA foreign_key_list(`$table`)").use { cursor ->
            while (cursor.moveToNext()) count++
        }
        return count
    }
}
