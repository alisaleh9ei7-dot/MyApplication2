package com.example.myapplication.data.v9.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.math.BigInteger
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.myapplication.data.v9.dao.BatchDaoV9
import com.example.myapplication.data.v9.dao.ItemDaoV9
import com.example.myapplication.data.v9.dao.PurchaseDaoV9
import com.example.myapplication.data.v9.dao.SalesDaoV9
import com.example.myapplication.data.v9.dao.StockMovementDaoV9
import com.example.myapplication.data.v9.dao.SupplierDaoV9
import com.example.myapplication.data.v9.dao.ReportDaoV9
import com.example.myapplication.data.v9.dao.ExpenseDaoV9
import com.example.myapplication.data.v9.dao.CashEntryDaoV9
import com.example.myapplication.data.v9.dao.SettingDaoV9
import com.example.myapplication.data.v9.entity.*
import com.example.myapplication.data.v9.dao.PurchaseCorrectionDaoV9

/** Independent clean Room 9 database. V8/V7 are not referenced or migrated. */
@Database(
    entities = [
        ItemEntity::class, ItemChangeEntity::class,
        SupplierEntity::class, SupplierEntryEntity::class,
        PurchaseInvoiceEntity::class, PurchaseLineEntity::class,
        BatchEntity::class, StockMovementEntity::class,
        SalesInvoiceEntity::class, SalesLineEntity::class, SaleAllocationEntity::class,
        InvoiceCounterEntity::class,
        ExpenseEntity::class, CashEntryEntity::class,
        SettingEntity::class,
        CustomerReturnEntity::class, PurchaseCorrectionEntity::class,
        PurchaseCorrectionLineEntity::class
    ],
    version = 18,
    exportSchema = true
)
abstract class PharmacyDatabaseV9 : RoomDatabase() {
    abstract fun itemDao(): ItemDaoV9
    abstract fun batchDao(): BatchDaoV9
    abstract fun salesDao(): SalesDaoV9
    abstract fun purchaseDao(): PurchaseDaoV9
    abstract fun purchaseCorrectionDao(): PurchaseCorrectionDaoV9
    abstract fun stockMovementDao(): StockMovementDaoV9
    abstract fun supplierDao(): SupplierDaoV9
    abstract fun reportDao(): ReportDaoV9
    abstract fun expenseDao(): ExpenseDaoV9
    abstract fun cashEntryDao(): CashEntryDaoV9
    abstract fun settingDao(): SettingDaoV9

    companion object {
        const val DATABASE_NAME = "pharmacy_v9.db"

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE supplier_entries ADD COLUMN requestUuid TEXT DEFAULT NULL")
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_supplier_entries_requestUuid " +
                        "ON supplier_entries(requestUuid)"
                )
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE purchase_corrections ADD COLUMN previewedAt INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewQtyReceived INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewQtyRemaining INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewCostRemaining INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewUnitCost INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewLastMovementId INTEGER")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Nullable link: all existing cash rows and historical expenses remain untouched.
                database.execSQL("ALTER TABLE cash_entries ADD COLUMN expenseId INTEGER")
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_cash_entries_expenseId " +
                        "ON cash_entries(expenseId)"
                )
            }
        }

        /**
         * Schema 13 standardizes expiryDate as epochDay. Earlier purchase DatePicker values
         * were stored as UTC-midnight milliseconds; values already in epochDay remain unchanged.
         * The range guard makes this migration safe to execute again.
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                DatabaseTriggersV9.withPostedPurchaseLineImmutabilitySuspended(database) {
                    database.execSQL(
                        """UPDATE purchase_lines
                           SET expiryDate = CASE
                               WHEN expiryDate < 0 AND expiryDate % 86400000 != 0
                                   THEN CAST(expiryDate / 86400000 AS INTEGER) - 1
                               ELSE CAST(expiryDate / 86400000 AS INTEGER)
                           END
                           WHERE expiryDate IS NOT NULL
                             AND (expiryDate > 100000 OR expiryDate < -100000)"""
                    )
                    database.execSQL(
                        """UPDATE batches
                           SET expiryDate = CASE
                               WHEN expiryDate < 0 AND expiryDate % 86400000 != 0
                                   THEN CAST(expiryDate / 86400000 AS INTEGER) - 1
                               ELSE CAST(expiryDate / 86400000 AS INTEGER)
                           END
                           WHERE expiryDate IS NOT NULL
                             AND (expiryDate > 100000 OR expiryDate < -100000)"""
                    )
                }
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Draft sale-price proposals are nullable; existing lines have no pending change.
                database.execSQL("ALTER TABLE purchase_lines ADD COLUMN proposedBoxSalePrice INTEGER")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Expiry is recorded by month; normalize every stored date to that month's final day.
                fun normalizeToMonthEnd(table: String) {
                    database.execSQL(
                        """
                        UPDATE $table
                        SET expiryDate = CAST(
                            strftime(
                                '%s',
                                date(expiryDate * 86400, 'unixepoch', 'start of month', '+1 month', '-1 day')
                            ) / 86400 AS INTEGER
                        )
                        WHERE expiryDate IS NOT NULL
                        """
                    )
                }
                DatabaseTriggersV9.withPostedPurchaseLineImmutabilitySuspended(database) {
                    normalizeToMonthEnd("purchase_lines")
                    normalizeToMonthEnd("batches")
                }
            }
        }


        /** Schema 16 freezes reference COGS on each posted sale allocation. */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE sale_allocations ADD COLUMN referenceCostFrozen INTEGER NOT NULL DEFAULT 0")
                // The old append-only trigger blocks the one-time schema backfill.
                database.execSQL("DROP TRIGGER IF EXISTS trg_v9_allocations_no_update")
                data class Row(val id: Long, val qty: Long, val actual: Long, val source: String?, val price: Long?)
                val rows = mutableListOf<Row>()
                database.query(
                    """SELECT a.allocId,a.qtyBase,a.costFrozen,b.source,p.unitPurchasePrice
                       FROM sale_allocations a LEFT JOIN batches b ON b.batchId=a.batchId
                       LEFT JOIN purchase_lines p ON p.lineId=b.purchaseLineId ORDER BY a.allocId"""
                ).use { cur ->
                    val id=cur.getColumnIndexOrThrow("allocId")
                    val qty=cur.getColumnIndexOrThrow("qtyBase")
                    val actual=cur.getColumnIndexOrThrow("costFrozen")
                    val source=cur.getColumnIndexOrThrow("source")
                    val price=cur.getColumnIndexOrThrow("unitPurchasePrice")
                    while(cur.moveToNext()) rows += Row(cur.getLong(id),cur.getLong(qty),cur.getLong(actual),
                        if(cur.isNull(source)) null else cur.getString(source),
                        if(cur.isNull(price)) null else cur.getLong(price))
                }
                val max=BigInteger.valueOf(Long.MAX_VALUE)
                rows.forEach { row ->
                    if(row.qty<=0L || row.actual<0L) throw IllegalStateException("Invalid legacy sale allocation ${row.id}")
                    val reference=when(row.source) {
                        "PURCHASE" -> {
                            val price=row.price ?: throw IllegalStateException("Missing purchase price for allocation ${row.id}")
                            if(price<0L) throw IllegalStateException("Negative purchase price for allocation ${row.id}")
                            val value=BigInteger.valueOf(price).multiply(BigInteger.valueOf(row.qty))
                            if(value>max) throw IllegalStateException("Reference cost overflow for allocation ${row.id}")
                            value.longValueExact()
                        }
                        "OPENING" -> row.actual
                        else -> throw IllegalStateException("Unsupported batch source for allocation ${row.id}")
                    }
                    database.execSQL("UPDATE sale_allocations SET referenceCostFrozen=? WHERE allocId=?",arrayOf(reference,row.id))
                }
                val count=database.query("SELECT COUNT(*) FROM sale_allocations").use { if(it.moveToFirst()) it.getLong(0) else -1L }
                if(count!=rows.size.toLong()) throw IllegalStateException("Schema 16 allocation backfill was incomplete")
            }
        }


        /**
         * Schema 17 separates the batch's basic purchase price from its actual remaining cost.
         * Historical purchase batches are recoverable from their immutable purchase lines.
         * Opening-stock prices are intentionally left unknown rather than guessed from actual cost.
         */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE batches ADD COLUMN basicPurchasePrice INTEGER")
                database.execSQL("ALTER TABLE sale_allocations ADD COLUMN basicPurchasePriceFrozen INTEGER")

                // The allocation ledger is append-only; temporarily remove its update guard
                // only for this one-time historical snapshot backfill.
                database.execSQL("DROP TRIGGER IF EXISTS trg_v9_allocations_no_update")

                database.execSQL(
                    """UPDATE batches
                       SET basicPurchasePrice = (
                           SELECT p.unitPurchasePrice
                           FROM purchase_lines p
                           WHERE p.lineId = batches.purchaseLineId
                       )
                       WHERE source = 'PURCHASE'"""
                )
                database.execSQL(
                    """UPDATE sale_allocations
                       SET basicPurchasePriceFrozen = referenceCostFrozen
                       WHERE EXISTS (
                           SELECT 1 FROM batches b
                           WHERE b.batchId = sale_allocations.batchId
                             AND b.source = 'PURCHASE'
                       )"""
                )

                val invalidPurchasedBatches = database.query(
                    """SELECT COUNT(*) FROM batches
                       WHERE source = 'PURCHASE'
                         AND (purchaseLineId IS NULL OR basicPurchasePrice IS NULL OR basicPurchasePrice < 0)"""
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L }
                check(invalidPurchasedBatches == 0L) {
                    "Schema 17 could not recover basic purchase price for $invalidPurchasedBatches purchased batches"
                }

                val invalidPurchasedAllocations = database.query(
                    """SELECT COUNT(*) FROM sale_allocations a
                       JOIN batches b ON b.batchId = a.batchId
                       WHERE b.source = 'PURCHASE'
                         AND (a.basicPurchasePriceFrozen IS NULL OR a.basicPurchasePriceFrozen < 0)"""
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else -1L }
                check(invalidPurchasedAllocations == 0L) {
                    "Schema 17 could not recover basic purchase price for $invalidPurchasedAllocations purchased allocations"
                }

                database.execSQL(
                    """CREATE TRIGGER trg_v9_allocations_no_update
                       BEFORE UPDATE ON sale_allocations
                       BEGIN SELECT RAISE(ABORT, 'PHARMACY_V9:E_ALLOCATION_IMMUTABLE'); END"""
                )
            }
        }

        /**
         * Schema 18 snapshots the nullable basic purchase price during purchase-correction preview.
         * Old draft previews are invalidated because they did not capture this new input.
         */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewBasicPurchasePrice INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewBasicPurchasePriceCaptured INTEGER NOT NULL DEFAULT 0")
                database.execSQL(
                    """UPDATE purchase_corrections
                       SET previewedAt = NULL
                       WHERE status = 'DRAFT' AND previewedAt IS NOT NULL"""
                )
            }
        }

        private const val MARKER_NAME = "pharmacy_v9.ok"

        @Volatile
        private var INSTANCE: PharmacyDatabaseV9? = null

        /**
         * V9 is opened only after direct-SQLite preflight, trigger reconciliation and verifyData.
         * A genuinely new file is created by Room; its callback installs protection and writes
         * the marker only after the first verification succeeds.
         */
        fun closeAndReset() = synchronized(this) {
            val previous = INSTANCE
            INSTANCE = null
            DatabaseReadinessGate.markNotReady()
            previous?.close()
        }

        fun markRestoredDatabaseVerified(context: Context) {
            val appContext = context.applicationContext
            val file = appContext.getDatabasePath(DATABASE_NAME)
            val restoredVersion = (DatabasePreflightV9.verify(appContext, file) as? DatabasePreflightV9.Result.VerifiedExisting)
                ?.schemaVersion ?: throw safeMode("restored database failed read-only preflight")
            val marker = File(appContext.noBackupFilesDir, MARKER_NAME)
            if (restoredVersion < 16) {
                val legacy = try {
                    SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
                } catch (failure: Exception) {
                    throw safeMode("could not open legacy restored database for verification", failure)
                }
                try {
                    // Verify legacy structure without installing schema-16 triggers before Room migration.
                    verifyDataOrFail(legacy, "before schema 16 migration")
                } finally {
                    legacy.close()
                }
                if (!hasValidMarker(marker, restoredVersion)) writeMarker(marker, restoredVersion)
                return
            }
            val sqlite = try {
                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            } catch (failure: Exception) {
                throw safeMode("could not open restored database for verification", failure)
            }
            try {
                DatabaseTriggersV9.ensureTriggers(sqlite)
                verifyDataOrFail(sqlite, "after backup restore")
            } finally {
                sqlite.close()
            }

            if (hasValidMarker(marker, restoredVersion)) return
            val parent = marker.parentFile ?: throw safeMode("initialization marker directory is unavailable")
            if (!parent.exists() && !parent.mkdirs()) throw safeMode("could not create initialization marker directory")
            val temporary = File(parent, "$MARKER_NAME.restore.tmp")
            try {
                if (temporary.exists()) temporary.delete()
                FileOutputStream(temporary).use { output ->
                    output.write(markerContent(restoredVersion).toByteArray(StandardCharsets.UTF_8))
                    output.fd.sync()
                }
                if (marker.exists() && !marker.delete()) throw safeMode("could not replace invalid initialization marker")
                if (!temporary.renameTo(marker)) throw safeMode("could not atomically write restored database marker")
            } catch (failure: Throwable) {
                temporary.delete()
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) throw failure
                throw safeMode("could not write restored database marker", failure)
            }
        }

        /**
         * Restore verification must run Room migrations before the restore journal is committed.
         * This deliberately bypasses openProtectedDatabase so the active restore journal is not
         * interpreted as an interrupted restore while verification is in progress.
         */
        fun migrateRestoredDatabaseAndVerify(context: Context): Int {
            val appContext = context.applicationContext
            val marker = File(appContext.noBackupFilesDir, MARKER_NAME)
            val callback = object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    ensureAndVerify(db)
                    writeMarker(marker, db.version)
                }
            }
            val restored = Room.databaseBuilder(
                appContext,
                PharmacyDatabaseV9::class.java,
                DATABASE_NAME
            ).addMigrations(MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18)
                .addCallback(callback)
                .build()
            try {
                val opened = restored.openHelper.writableDatabase
                if (opened.version != 18 || !hasValidMarker(marker, opened.version)) {
                    throw safeMode("restored database did not complete verified migration to schema 18")
                }
                return opened.version
            } catch (failure: Throwable) {
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) {
                    throw failure
                }
                throw safeMode("restored Room database migration failed", failure)
            } finally {
                restored.close()
            }
        }

        fun getDatabase(context: Context): PharmacyDatabaseV9 = synchronized(this) {
            INSTANCE?.let {
                DatabaseReadinessGate.requireReady()
                return@synchronized it
            }
            if (DatabaseReadinessGate.isSafeMode) {
                DatabaseReadinessGate.requireReady()
            }
            DatabaseReadinessGate.beginStartup()
            try {
                openProtectedDatabase(context.applicationContext).also {
                    DatabaseReadinessGate.markReady()
                    INSTANCE = it
                }
            } catch (failure: Throwable) {
                val safeFailure = if (failure is SafeModeException) {
                    failure
                } else {
                    safeMode("V9 database startup failed", failure)
                }
                DatabaseReadinessGate.enterSafeMode(safeFailure.reason)
                throw safeFailure
            }
        }

        private fun openProtectedDatabase(context: Context): PharmacyDatabaseV9 {
            val databaseFile = context.getDatabasePath(DATABASE_NAME)
            val marker = File(context.noBackupFilesDir, MARKER_NAME)

            // Resolve an interrupted V9 restore before any Room instance can open the file.
            try {
                V9RestoreJournal.recover(databaseFile) { candidate ->
                    isVerifiedRestoreCandidate(context, candidate)
                }
            } catch (failure: Throwable) {
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) {
                    throw failure
                }
                throw safeMode("interrupted V9 restore recovery failed", failure)
            }

            if (databaseFile.isFile && marker.exists()) {
                val recovered = DatabasePreflightV9.verify(context, databaseFile)
                if (recovered is DatabasePreflightV9.Result.VerifiedExisting &&
                    !hasValidMarker(marker, recovered.schemaVersion)
                ) {
                    if (!hasKnownMarker(marker)) {
                        throw safeMode("initialization marker is malformed")
                    }
                    markRestoredDatabaseVerified(context)
                }
            }

            if (!databaseFile.exists() && marker.exists()) {
                throw safeMode("database file is missing but initialization marker remains")
            }

            if (databaseFile.exists()) {
                if (!DatabasePreflightV9.hasValidSqliteHeader(databaseFile)) {
                    throw safeMode("SQLite header is invalid")
                }

                if (marker.exists()) {
                    when (val preflight = DatabasePreflightV9.verify(context, databaseFile)) {
                        is DatabasePreflightV9.Result.VerifiedExisting -> {
                            if (!hasValidMarker(marker, preflight.schemaVersion)) {
                                throw safeMode("initialization marker does not match V9 database/version")
                            }
                            if (preflight.schemaVersion >= 16) prepareExistingDatabase(databaseFile)
                        }
                        else -> throw safeMode("existing database preflight failed: $preflight")
                    }
                } else {
                    val emptySchemaVersion = when {
                        DatabasePreflightV9.isEmptySchema11(databaseFile) -> 11
                        DatabasePreflightV9.isEmptySchema12(databaseFile) -> 12
                        DatabasePreflightV9.isEmptySchema13(databaseFile) -> 13
                        DatabasePreflightV9.isEmptySchema14(databaseFile) -> 14
                        DatabasePreflightV9.isEmptySchema15(databaseFile) -> 15
                        DatabasePreflightV9.isEmptySchema18(databaseFile) -> 18
                        DatabasePreflightV9.isEmptySchema17(databaseFile) -> 17
                        DatabasePreflightV9.isEmptySchema16(databaseFile) -> 16
                        else -> null
                    }
                    if (emptySchemaVersion != null) {
                        if (emptySchemaVersion >= 16) prepareExistingDatabase(databaseFile)
                        writeMarker(marker, emptySchemaVersion)
                    } else if (!DatabasePreflightV9.isUninitializedEmptyFile(databaseFile)) {
                        throw safeMode("database exists without a marker and is not an empty first-create file")
                    }
                }
            }

            val callback = object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    ensureAndVerify(db)
                }

                override fun onOpen(db: SupportSQLiteDatabase) {
                    ensureAndVerify(db)
                    // Room may just have migrated an existing database; update the marker only after verification.
                    writeMarker(marker, db.version)
                }
            }

            val database = Room.databaseBuilder(
                context,
                PharmacyDatabaseV9::class.java,
                DATABASE_NAME
            ).addMigrations(MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17)
                .addCallback(callback)
                .build()

            try {
                // Force the physical open now; do not return a lazy Room instance before callbacks finish.
                database.openHelper.writableDatabase
                if (!marker.exists()) {
                    database.close()
                    throw safeMode("database opened without completing its initialization marker")
                }
                if (!hasValidMarker(marker, database.openHelper.writableDatabase.version)) {
                    database.close()
                    throw safeMode("initialization marker verification failed")
                }
                return database
            } catch (failure: Throwable) {
                runCatching { database.close() }
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) {
                    throw failure
                }
                throw safeMode("Room could not open the pre-verified V9 database", failure)
            }
        }

        private fun isVerifiedRestoreCandidate(context: Context, file: File): Boolean {
            if (DatabasePreflightV9.verify(context, file) !is DatabasePreflightV9.Result.VerifiedExisting) {
                return false
            }
            return try {
                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { sqlite ->
                    DatabaseVerifierV9.verify(sqlite).isValid
                }
            } catch (_: Exception) {
                false
            }
        }

        private fun prepareExistingDatabase(file: File) {
            val sqlite = try {
                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            } catch (failure: Exception) {
                throw safeMode("could not open V9 SQLite file for trigger verification", failure)
            }
            try {
                verifyDataOrFail(sqlite, "before ensureTriggers")
                DatabaseTriggersV9.ensureTriggers(sqlite)
                verifyDataOrFail(sqlite, "after ensureTriggers")
            } catch (failure: Throwable) {
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) {
                    throw failure
                }
                throw safeMode("V9 trigger or data verification failed", failure)
            } finally {
                sqlite.close()
            }
        }

        private fun ensureAndVerify(db: SupportSQLiteDatabase) {
            try {
                verifyDataOrFail(db, "before ensureTriggers")
                DatabaseTriggersV9.ensureTriggers(db)
                verifyDataOrFail(db, "after ensureTriggers")
            } catch (failure: Throwable) {
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) {
                    throw failure
                }
                throw safeMode("V9 startup protection failed", failure)
            }
        }

        private fun verifyDataOrFail(db: SQLiteDatabase, phase: String) {
            val result = DatabaseVerifierV9.verify(db)
            if (!result.isValid) {
                throw safeMode("V9 verifyData failed $phase: ${result.errors.joinToString("; ")}")
            }
        }

        private fun verifyDataOrFail(db: SupportSQLiteDatabase, phase: String) {
            val result = DatabaseVerifierV9.verify(db)
            if (!result.isValid) {
                throw safeMode("V9 verifyData failed $phase: ${result.errors.joinToString("; ")}")
            }
        }

        private fun markerContent(version: Int): String =
            "database=$DATABASE_NAME\nversion=$version\n"

        private fun hasKnownMarker(marker: File): Boolean = try {
            marker.isFile && marker.readText(StandardCharsets.UTF_8).trim() in
                setOf(markerContent(11).trim(), markerContent(12).trim(), markerContent(13).trim(), markerContent(14).trim(), markerContent(15).trim(), markerContent(16).trim(), markerContent(17).trim(), markerContent(18).trim())
        } catch (_: Exception) {
            false
        }

        private fun hasValidMarker(marker: File, version: Int): Boolean = try {
            marker.isFile && marker.readText(StandardCharsets.UTF_8).trim() ==
                markerContent(version).trim()
        } catch (_: Exception) {
            false
        }

        private fun writeMarker(marker: File, version: Int) {
            val parent = marker.parentFile
                ?: throw safeMode("initialization marker directory is unavailable")
            if (!parent.exists() && !parent.mkdirs()) {
                throw safeMode("could not create initialization marker directory")
            }
            val temporary = File(parent, "$MARKER_NAME.tmp")
            try {
                FileOutputStream(temporary).use { output ->
                    output.write(markerContent(version).toByteArray(StandardCharsets.UTF_8))
                    output.fd.sync()
                }
                if (!temporary.renameTo(marker)) {
                    throw safeMode("could not atomically write initialization marker")
                }
            } catch (failure: Throwable) {
                temporary.delete()
                if (failure is IllegalStateException && failure.message?.startsWith("E_SAFE_MODE:") == true) {
                    throw failure
                }
                throw safeMode("could not write initialization marker", failure)
            }
        }

        private fun safeMode(reason: String, cause: Throwable? = null): SafeModeException =
            SafeModeException(reason, cause)
    }
}
