package com.example.myapplication.utils

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.core.FixedAppClock
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.domain.SupplierBalanceV9
import com.example.myapplication.data.v9.service.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/**
 * Integration coverage for a V9 backup requested while a Room write transaction is open.
 *
 * This verifies the resulting archive and business balances. It intentionally does not inspect
 * Room's private executor or claim to observe its internal queue.
 */
@RunWith(AndroidJUnit4::class)
class BackupManagerV9ConcurrencyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun createBackupV9_startedDuringOpenWriteTransactionContainsCommittedState() = runBlocking {
        val liveName = "backup_manager_v9_concurrency.db"
        val copyName = "backup_manager_v9_concurrency_copy.db"
        val published = File(context.cacheDir, "published_v9_concurrency.zip")
        val extracted = context.getDatabasePath(copyName)

        context.deleteDatabase(liveName)
        context.deleteDatabase(copyName)
        published.delete()

        val releaseWriter = CompletableDeferred<Unit>()
        val writerHoldsTransaction = CompletableDeferred<Unit>()
        val backupEntered = CompletableDeferred<Unit>()
        // True only if the writer had already been released when takeSnapshotV9 reached its
        // first dbFile.length() call inside the Room write transaction.
        val snapshotEnteredAfterWriterRelease = CompletableDeferred<Boolean>()

        var live: PharmacyDatabaseV9? = null
        var snapshot: PharmacyDatabaseV9? = null
        var writer: Deferred<Unit>? = null
        var backup: Deferred<Uri?>? = null
        var testFailure: Throwable? = null

        // Independent scope lets finally release and join both operations even after assertion failure.
        val tasks = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun open(name: String): PharmacyDatabaseV9 =
            Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, name)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()

        try {
            DatabaseReadinessGate.markReadyForTests()
            val db = open(liveName).also { live = it }
            DatabaseTriggersV9.ensureTriggers(db.openHelper.writableDatabase)

            val now = 1_800_000_000_000L
            val clock = FixedAppClock(now)
            val payments = SupplierPaymentServiceV9(db, clock)

            // Create realistic stock and supplier-ledger history through the production services.
            val itemId = (ItemServiceV9(db, clock).create(
                ItemDraftV9(tradeName = "Backup Concurrency Item", boxSalePrice = 200L)
            ) as ItemSaveResultV9.Saved).itemId

            val supplierId = (SupplierSetupServiceV9(db, clock).create(
                SupplierSetupDraftV9(name = "Backup Concurrency Supplier", openingBalance = 5_000L)
            ) as SupplierSetupResultV9.Created).supplierId

            val openingBatchId = (OpeningStockServiceV9(db, clock)
                .addOpeningStock(itemId, 10L, 1_000L) as OpeningStockResultV9.Added).batchId

            val drafts = PurchaseDraftServiceV9(db, clock)
            val purchaseId = (drafts.createDraft(supplierId, now)
                as PurchaseDraftResultV9.Created).purchaseId

            assertEquals(
                PurchaseDraftResultV9.Updated(purchaseId),
                drafts.addLine(
                    purchaseId,
                    PurchaseLineDraftV9(itemId = itemId, paidBoxes = 10L, unitPurchasePrice = 120L)
                )
            )

            val purchase = PurchaseServiceV9(db, clock).confirmDraftPurchase(purchaseId)
                as PurchaseConfirmationResultV9.Confirmed
            assertEquals(1_200L, purchase.netTotal)

            val purchaseBatchId = db.openHelper.writableDatabase
                .query("SELECT batchId FROM batches WHERE source = 'PURCHASE'").use {
                    assertTrue("Expected a purchase batch", it.moveToFirst())
                    it.getLong(0)
                }

            suspend fun sell(cartUuid: String, quantity: Long) {
                val draft = SaleDraftServiceV9(db, clock).createPendingSale(
                    cartUuid,
                    null,
                    listOf(SaleLineDraftV9(itemId, quantity, 200L))
                ) as SaleDraftResultV9.Created

                val result = SaleServiceV9(db, clock).confirmPendingSale(draft.saleId)
                assertTrue("Sale confirmation failed: $result", result is SaleConfirmationResultV9.Confirmed)
            }

            suspend fun pay(requestUuid: String, amount: Long) {
                val result = payments.recordPayment(supplierId, requestUuid, amount, now)
                assertTrue("Supplier payment failed: $result", result is SupplierPaymentResultV9.Recorded)
            }

            suspend fun batchBalances(source: PharmacyDatabaseV9): List<Pair<Long, Long>> =
                listOf(openingBatchId, purchaseBatchId).map { batchId ->
                    val batch = requireNotNull(source.batchDao().getById(batchId))
                    batch.qtyRemaining to batch.costRemaining
                }

            suspend fun supplierBalance(source: PharmacyDatabaseV9): SupplierBalanceV9 =
                (SupplierPaymentServiceV9(source, clock).getBalance(supplierId)
                    as SupplierPaymentResultV9.Balance).value

            // Baseline state before the concurrent transaction.
            sell("11111111-1111-4111-8111-111111111111", 12L)
            pay("22222222-2222-4222-8222-222222222222", 700L)

            assertEquals(listOf(0L to 0L, 8L to 960L), batchBalances(db))
            assertEquals(5_500L, supplierBalance(db).balance)

            // Observe entry into BackupManager before its snapshot call, without changing production code.
            val observedContext = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this

                override fun getCacheDir(): File {
                    backupEntered.complete(Unit)
                    return super.getCacheDir()
                }
            }

            // takeSnapshotV9 reads dbFile.length() first, after acquiring Room's writer connection.
            val observedDbFile = object : File(context.getDatabasePath(liveName).path) {
                override fun length(): Long {
                    snapshotEnteredAfterWriterRelease.complete(releaseWriter.isCompleted)
                    return super.length()
                }
            }

            val writerTask = tasks.async {
                db.withTransaction {
                    // These writes remain uncommitted while releaseWriter is incomplete.
                    sell("33333333-3333-4333-8333-333333333333", 3L)
                    pay("44444444-4444-4444-8444-444444444444", 500L)
                    writerHoldsTransaction.complete(Unit)
                    releaseWriter.await()
                }
            }
            writer = writerTask
            withTimeout(10_000L) { writerHoldsTransaction.await() }

            // Start the backup while the write transaction is still held.
            val backupTask = tasks.async {
                BackupManager.createBackupFromV9(
                    appContext = observedContext,
                    db = db,
                    dbFile = observedDbFile,
                    publish = { zip, _ ->
                        zip.copyTo(published, overwrite = true)
                        Uri.fromFile(published)
                    }
                )
            }
            backup = backupTask

            // This signal occurs after BackupManager has acquired its operation mutex and entered
            // its work-directory setup, while the writer transaction is still held.
            withTimeout(10_000L) { backupEntered.await() }
            assertFalse(
                "Backup completed while the write transaction was still held",
                backupTask.isCompleted
            )

            releaseWriter.complete(Unit)
            withTimeout(20_000L) { writerTask.await() }
            assertNotNull("V9 backup creation failed", withTimeout(30_000L) { backupTask.await() })

            assertTrue(
                "Snapshot did not reach its first file read after the writer was released",
                snapshotEnteredAfterWriterRelease.await()
            )

            // Validate the archive's database directly before opening it through Room.
            ZipFile(published).use { zip ->
                val entry = requireNotNull(zip.getEntry(PharmacyDatabaseV9.DATABASE_NAME))
                zip.getInputStream(entry).use { input ->
                    extracted.outputStream().use { output -> input.copyTo(output) }
                }
            }

            SQLiteDatabase.openDatabase(
                extracted.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY
            ).use { raw ->
                raw.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    assertTrue("integrity_check returned no rows", cursor.moveToFirst())
                    assertEquals("ok", cursor.getString(0))
                    assertFalse("integrity_check returned additional errors", cursor.moveToNext())
                }

                raw.rawQuery("PRAGMA foreign_key_check", null).use { cursor ->
                    assertEquals("Foreign-key violations found", 0, cursor.count)
                }

                assertEquals("Unexpected V9 schema version", 16, raw.version)
                val verification = DatabaseVerifierV9.verify(raw)
                assertTrue(verification.errors.toString(), verification.isValid)
            }

            val archivedDb = open(copyName).also { snapshot = it }

            val expectedBatchesAfterCommit = listOf(0L to 0L, 5L to 600L)
            val expectedSupplierAfterCommit = SupplierBalanceV9(
                openingBalance = 5_000L,
                confirmedPurchases = 1_200L,
                confirmedCorrections = 0L,
                activePayments = 1_200L,
                balance = 5_000L
            )

            assertEquals(expectedBatchesAfterCommit, batchBalances(db))
            assertEquals(batchBalances(db), batchBalances(archivedDb))
            assertEquals(expectedSupplierAfterCommit, supplierBalance(db))
            assertEquals(supplierBalance(db), supplierBalance(archivedDb))
        } catch (failure: Throwable) {
            testFailure = failure
            throw failure
        } finally {
            // Always release the transaction before waiting for background operations.
            releaseWriter.complete(Unit)

            val startedTasks = listOfNotNull(writer, backup)
            withContext(NonCancellable) {
                startedTasks.forEach { task ->
                    withTimeoutOrNull(30_000L) { task.join() }
                }
            }

            snapshot?.close()
            context.deleteDatabase(copyName)

            if (startedTasks.all { it.isCompleted }) {
                tasks.cancel()
                live?.close()
                DatabaseReadinessGate.resetForTests()
                context.deleteDatabase(liveName)
                published.delete()
            } else {
                // Do not close/delete files that a still-running task may be using.
                val stuck = AssertionError(
                    "Writer or backup is still running; live test database files were preserved"
                )
                testFailure?.addSuppressed(stuck) ?: throw stuck
            }
        }
    }
}
