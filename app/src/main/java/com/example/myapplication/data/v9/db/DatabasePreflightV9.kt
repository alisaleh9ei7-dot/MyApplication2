package com.example.myapplication.data.v9.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.File

/**
 * Read-only checks for an existing V9 file. Call this before Room.databaseBuilder(...).build().
 * A missing file is allowed so Room can create a brand-new database from the current schema.
 */
object DatabasePreflightV9 {
    private const val EXPECTED_SCHEMA_VERSION = 11
    private const val EXPECTED_IDENTITY_HASH = "c3384af348d37f674d6a57abf5af9a18"

    private val requiredTables = setOf(
        "items",
        "item_changes",
        "suppliers",
        "supplier_entries",
        "purchase_invoices",
        "purchase_lines",
        "batches",
        "stock_movements",
        "sales_invoices",
        "sales_lines",
        "sale_allocations",
        "invoice_counters",
        "expenses",
        "cash_entries",
        "settings",
        "customer_returns",
        "purchase_corrections",
        "purchase_correction_lines"
    )

    sealed interface Result {
        data object FreshDatabase : Result
        data class VerifiedExisting(val schemaVersion: Int) : Result
        data class Rejected(val reason: Reason) : Result
    }

    enum class Reason {
        DATABASE_FILE_UNREADABLE,
        SQLITE_INTEGRITY_CHECK_FAILED,
        FOREIGN_KEY_VIOLATION,
        UNSUPPORTED_SCHEMA_VERSION,
        REQUIRED_TABLE_MISSING,
        ROOM_IDENTITY_HASH_MISMATCH
    }

    fun verify(
        context: Context,
        databaseFile: File = context.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
    ): Result {
        val file = databaseFile
        if (!file.exists()) return Result.FreshDatabase
        if (!file.isFile || file.length() == 0L) {
            return Result.Rejected(Reason.DATABASE_FILE_UNREADABLE)
        }

        val database = try {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        } catch (_: SQLiteException) {
            return Result.Rejected(Reason.DATABASE_FILE_UNREADABLE)
        }

        return try {
            if (!database.quickCheckPassed()) {
                return Result.Rejected(Reason.SQLITE_INTEGRITY_CHECK_FAILED)
            }
            if (database.hasForeignKeyViolations()) {
                return Result.Rejected(Reason.FOREIGN_KEY_VIOLATION)
            }

            val version = database.userVersion()
            if (version !in 9..EXPECTED_SCHEMA_VERSION) {
                return Result.Rejected(Reason.UNSUPPORTED_SCHEMA_VERSION)
            }
            if (!database.hasRequiredTables()) {
                return Result.Rejected(Reason.REQUIRED_TABLE_MISSING)
            }
            if (version == EXPECTED_SCHEMA_VERSION &&
                database.roomIdentityHash() != EXPECTED_IDENTITY_HASH
            ) {
                return Result.Rejected(Reason.ROOM_IDENTITY_HASH_MISMATCH)
            }
            Result.VerifiedExisting(version)
        } catch (_: SQLiteException) {
            Result.Rejected(Reason.DATABASE_FILE_UNREADABLE)
        } finally {
            database.close()
        }
    }

    private fun SQLiteDatabase.quickCheckPassed(): Boolean =
        rawQuery("PRAGMA quick_check(1)", null).use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == "ok" && !cursor.moveToNext()
        }

    private fun SQLiteDatabase.hasForeignKeyViolations(): Boolean =
        rawQuery("PRAGMA foreign_key_check", null).use { cursor -> cursor.moveToFirst() }

    private fun SQLiteDatabase.userVersion(): Int =
        rawQuery("PRAGMA user_version", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else -1
        }

    private fun SQLiteDatabase.hasRequiredTables(): Boolean {
        val found = mutableSetOf<String>()
        rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
            null
        ).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) found += cursor.getString(nameIndex)
        }
        return found.containsAll(requiredTables) && found.contains("room_master_table")
    }

    private fun SQLiteDatabase.roomIdentityHash(): String? =
        rawQuery(
            "SELECT identity_hash FROM room_master_table WHERE id = 42 LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}
