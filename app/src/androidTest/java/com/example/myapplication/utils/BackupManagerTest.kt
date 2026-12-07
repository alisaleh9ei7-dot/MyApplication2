package com.example.myapplication.utils

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.local.AppDatabase
import com.example.myapplication.data.local.entity.SettingEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.random.Random

/**
 * اختبارات قبول النسخ الاحتياطي (Instrumented — تُشغَّل على جهاز/محاكي فقط).
 * تستخدم قاعدة اختبار مستقلة باسم backup_test_db ومجلد وصفات مؤقتاً، ولا تلمس قاعدة التطبيق الحقيقية.
 */
@RunWith(AndroidJUnit4::class)
class BackupManagerTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var dbFile: File
    private lateinit var outDir: File
    private lateinit var rxDir: File
    private val testDbName = "backup_test_db"
    private val workDir get() = File(context.cacheDir, BackupManager.WORK_DIR)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        BackupManager.testHookInsideSnapshotLock = null
        context.deleteDatabase(testDbName)
        outDir = File(context.cacheDir, "backup_test_out").apply { deleteRecursively(); mkdirs() }
        rxDir = File(context.cacheDir, "backup_test_rx").apply { deleteRecursively(); mkdirs() }
        workDir.deleteRecursively()
        db = Room.databaseBuilder(context, AppDatabase::class.java, testDbName)
            .addMigrations(AppDatabase.MIGRATION_6_7)
            .build()
        dbFile = context.getDatabasePath(testDbName)
    }

    @After
    fun tearDown() {
        BackupManager.testHookInsideSnapshotLock = null
        db.close()
        context.deleteDatabase(testDbName)
        outDir.deleteRecursively()
        rxDir.deleteRecursively()
        workDir.deleteRecursively()
    }

    // ───────────── أدوات ─────────────
    private suspend fun upsert(key: String, value: String) =
        db.settingDao().upsert(SettingEntity(key, value, "test"))

    private fun copyToOut(zip: File, name: String): Uri {
        val dest = File(outDir, name)
        zip.copyTo(dest, overwrite = true)
        return Uri.fromFile(dest)
    }

    private suspend fun backup(
        publish: suspend (File, String) -> Uri = { z, n -> copyToOut(z, n) }
    ): Uri? = BackupManager.createBackupFrom(context, db, dbFile, rxDir, publish)

    /** يستخرج قاعدة البيانات من ZIP النسخة ويفتحها للقراءة فقط. */
    private fun openBackedUpDb(uri: Uri): SQLiteDatabase {
        val tmp = File(outDir, "extracted_${System.nanoTime()}.db")
        ZipInputStream(FileInputStream(File(uri.path!!)).buffered()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                if (e.name == AppDatabase.DB_NAME) { FileOutputStream(tmp).use { z.copyTo(it) }; break }
                e = z.nextEntry
            }
        }
        assertTrue("DB entry not found in ZIP", tmp.exists())
        return SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READONLY)
    }

    /** قراءة مباشرة من القاعدة الحية (قراءة فقط) دون المرور بـ Flow/InvalidationTracker الذي يكتب Triggers. */
    private fun liveValue(key: String): String? =
        db.openHelper.readableDatabase
            .query("SELECT value FROM settings WHERE key = ?", arrayOf<Any?>(key))
            .use { if (it.moveToFirst()) it.getString(0) else null }

    private fun SQLiteDatabase.value(key: String): String? =
        rawQuery("SELECT value FROM settings WHERE key = ?", arrayOf(key))
            .use { if (it.moveToFirst()) it.getString(0) else null }

    private fun SQLiteDatabase.quickCheck(): String? =
        rawQuery("PRAGMA quick_check", null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun assertFails(block: () -> Unit) {
        assertTrue("expected failure but succeeded", runCatching(block).isFailure)
    }

    private fun makeZip(): Pair<File, Map<String, BackupManager.ExpectedEntry>> {
        val snap = File(outDir, AppDatabase.DB_NAME).apply { writeBytes(Random(1).nextBytes(20_000)) }
        File(rxDir, "rx_1.jpg").writeBytes(Random(2).nextBytes(5_000))
        File(rxDir, "rx_2.jpg").writeBytes(Random(3).nextBytes(7_000))
        val zip = File(outDir, "fixture.zip")
        val expected = runBlocking { BackupManager.writeZip(snap, rxDir, zip) }
        return zip to expected
    }

    // ───────────── 1) تفسير نتيجة checkpoint من Cursor ─────────────
    @Test
    fun readCheckpointRow_handlesRowMissingRowAndShortRow() {
        val ok = MatrixCursor(arrayOf("busy", "log", "checkpointed")).apply { addRow(arrayOf(0, 0, 0)) }
        assertEquals(listOf(0, 0, 0), BackupManager.readCheckpointRow(ok)!!.toList())

        val empty = MatrixCursor(arrayOf("busy", "log", "checkpointed"))
        assertNull(BackupManager.readCheckpointRow(empty))

        val short = MatrixCursor(arrayOf("busy", "log")).apply { addRow(arrayOf(0, 0)) }
        assertNull(BackupManager.readCheckpointRow(short))
    }

    // ───────────── 3) بيانات WAL تظهر داخل النسخة ─────────────
    @Test
    fun walOnlyData_isPresentInBackup() = runBlocking {
        repeat(20) { upsert("wal_$it", "$it") }
        assumeTrue(
            "WAL is empty/absent on this device, test is not meaningful",
            File(dbFile.path + "-wal").let { it.exists() && it.length() > 0L }
        )
        val uri = backup()
        assertNotNull("backup failed", uri)
        openBackedUpDb(uri!!).use { sdb ->
            assertEquals("ok", sdb.quickCheck())
            assertEquals("19", sdb.value("wal_19"))
            val n = sdb.rawQuery("SELECT COUNT(*) FROM settings WHERE key LIKE 'wal\\_%' ESCAPE '\\'", null)
                .use { it.moveToFirst(); it.getInt(0) }
            assertEquals(20, n)
        }
    }

    // ───────────── 2) كتابة متزامنة تنتظر ثم تنجح (شرط الاعتماد) ─────────────
    @Test
    fun concurrentWrite_waitsForSnapshot_thenSucceeds() = runBlocking {
        val holdMs = 1500L
        upsert("base", "1")
        val inside = CountDownLatch(1)
        BackupManager.testHookInsideSnapshotLock = { inside.countDown(); Thread.sleep(holdMs) }

        val backupJob = async(Dispatchers.IO) { backup() }
        assertTrue("snapshot lock never reached", inside.await(10, TimeUnit.SECONDS))

        val t0 = SystemClock.elapsedRealtime()
        val writer = async(Dispatchers.IO) {
            runCatching { upsert("during_snapshot", "x") }.map { SystemClock.elapsedRealtime() - t0 }
        }
        val uri = backupJob.await()
        val writeResult = writer.await()

        assertNotNull("backup failed", uri)
        assertTrue("write failed while snapshot held: ${writeResult.exceptionOrNull()}", writeResult.isSuccess)
        assertTrue(
            "write did NOT wait for the snapshot (${writeResult.getOrNull()}ms) => lock ineffective",
            writeResult.getOrThrow() >= (holdMs * 0.7).toLong()
        )

        // اللقطة تحتوي base فقط، والكتابة المتأخرة موجودة في القاعدة الحية (لا فقد)
        openBackedUpDb(uri!!).use { sdb ->
            assertEquals("1", sdb.value("base"))
            assertNull("write must not be inside the snapshot", sdb.value("during_snapshot"))
        }
        assertEquals("x", liveValue("during_snapshot"))

        BackupManager.testHookInsideSnapshotLock = null
        val uri2 = backup()
        assertNotNull(uri2)
        openBackedUpDb(uri2!!).use { assertEquals("x", it.value("during_snapshot")) }
    }

    // ───────────── 4) 50 نسخة أثناء كتابات متكررة ─────────────
    @Test
    fun fiftyBackups_underConstantWrites_areAllConsistent() = runBlocking {
        upsert("seed", "0")
        val stop = AtomicBoolean(false)
        val writerErrors = CopyOnWriteArrayList<Throwable>()
        val writer = launch(Dispatchers.IO) {
            var i = 0
            while (!stop.get()) {
                try {
                    db.withTransaction {
                        upsert("seq_$i", "$i")
                        upsert("pair_a", "$i")
                        upsert("pair_b", "$i")
                    }
                    i++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    writerErrors += e
                    break
                }
            }
        }

        val failures = mutableListOf<String>()
        var maxMs = 0L
        repeat(50) { n ->
            val t = SystemClock.elapsedRealtime()
            val uri = backup()
            maxMs = maxOf(maxMs, SystemClock.elapsedRealtime() - t)
            if (uri == null) { failures += "backup #$n returned null"; return@repeat }
            openBackedUpDb(uri).use { sdb ->
                if (sdb.quickCheck() != "ok") failures += "backup #$n quick_check failed"
                val a = sdb.value("pair_a"); val b = sdb.value("pair_b")
                if (a != b) failures += "backup #$n torn transaction: pair_a=$a pair_b=$b"
                sdb.rawQuery(
                    "SELECT COUNT(*), MAX(CAST(substr(key,5) AS INTEGER)) FROM settings WHERE substr(key,1,4)='seq_'",
                    null
                ).use { c ->
                    c.moveToFirst()
                    val count = c.getInt(0)
                    val max = if (c.isNull(1)) -1 else c.getInt(1)
                    if (count != max + 1) failures += "backup #$n gap: count=$count max=$max"
                }
            }
        }
        stop.set(true)
        writer.join()

        assertTrue("writer errors: $writerErrors", writerErrors.isEmpty())
        assertTrue("failures: $failures", failures.isEmpty())
        println("BackupManagerTest: slowest backup under writes = ${maxMs}ms")
    }

    // ───────────── 5) منع تداخل النسختين (والاستعادة) ─────────────
    @Test
    fun overlappingBackupAndRestore_areRejected_withoutTouchingFirstOne() = runBlocking {
        upsert("a", "1")
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        BackupManager.testHookInsideSnapshotLock = { inside.countDown(); release.await(10, TimeUnit.SECONDS) }

        val first = async(Dispatchers.IO) { backup() }
        assertTrue(inside.await(10, TimeUnit.SECONDS))

        assertNull("second backup must be rejected immediately", backup())
        assertFalse("restore must be rejected while a backup runs", BackupManager.restoreBackup(context, Uri.EMPTY))

        release.countDown()
        assertNotNull("first backup must be unaffected by the rejected ones", first.await())
        assertFalse("work dir must be cleaned", workDir.exists())

        BackupManager.testHookInsideSnapshotLock = null
        assertNotNull("lock must be released afterwards", backup())
    }

    // ───────────── 6) فشل التحقق: ZIP ─────────────
    @Test fun verifyZip_acceptsGoodZip() {
        val (zip, expected) = makeZip()
        BackupManager.verifyZip(zip, expected)
    }

    @Test fun verifyZip_rejectsCorruptedBytes() {
        val (zip, expected) = makeZip()
        val bytes = zip.readBytes()
        bytes[bytes.size / 3] = (bytes[bytes.size / 3].toInt() xor 0xFF).toByte()
        val bad = File(outDir, "bad.zip").apply { writeBytes(bytes) }
        assertFails { BackupManager.verifyZip(bad, expected) }
    }

    @Test fun verifyZip_rejectsTruncatedZip() {
        val (zip, expected) = makeZip()
        val bad = File(outDir, "trunc.zip").apply { writeBytes(zip.readBytes().copyOf((zip.length() / 2).toInt())) }
        assertFails { BackupManager.verifyZip(bad, expected) }
    }

    @Test fun verifyZip_rejectsMissingPrescriptionEntry() {
        val (zip, expected) = makeZip()
        val withMissing = expected + ("prescriptions/rx_3.jpg" to BackupManager.ExpectedEntry(1, ByteArray(32)))
        assertFails { BackupManager.verifyZip(zip, withMissing) }
    }

    @Test fun verifyZip_rejectsUnexpectedEntry() {
        val (zip, expected) = makeZip()
        val withoutOne = expected.filterKeys { it != "prescriptions/rx_2.jpg" }
        assertFails { BackupManager.verifyZip(zip, withoutOne) }
    }

    @Test fun verifyZip_rejectsEmptyOrMissingFile() {
        val (_, expected) = makeZip()
        assertFails { BackupManager.verifyZip(File(outDir, "nope.zip"), expected) }
    }

    // ───────────── 6) فشل التحقق: اللقطة ─────────────
    @Test fun finalizeSnapshot_rejectsNonSqliteFile() {
        val f = File(outDir, "junk.db").apply { writeText("not a database") }
        assertFails { BackupManager.finalizeSnapshot(f) }
    }

    @Test fun finalizeSnapshot_rejectsWrongVersion() {
        val f = File(outDir, "wrongver.db")
        SQLiteDatabase.openOrCreateDatabase(f, null).use { it.version = 3 }
        assertFails { BackupManager.finalizeSnapshot(f) }
    }

    // ───────────── 6) فشل النشر / الإلغاء: لا نجاح كاذب وتنظيف وتحرير القفل ─────────────
    @Test
    fun publishFailure_returnsNull_cleansUp_andReleasesLock() = runBlocking {
        upsert("a", "1")
        val result = backup { _, _ -> throw IOException("boom") }
        assertNull(result)
        assertFalse(workDir.exists())
        assertNotNull("lock must be released after failure", backup())
    }

    @Test
    fun cancellation_cleansUp_andReleasesLock() = runBlocking {
        upsert("a", "1")
        val entered = CompletableDeferred<Unit>()
        val outcome = async(Dispatchers.IO) {
            try {
                backup { _, _ -> entered.complete(Unit); awaitCancellation() }
                "returned"
            } catch (e: CancellationException) {
                "cancelled"
            }
        }
        withTimeout(10_000) { entered.await() }
        outcome.cancel()
        outcome.join()
        assertFalse("work dir must be cleaned after cancellation", workDir.exists())
        assertNotNull("lock must be released after cancellation", backup())
    }

    // ───────────── 3 من الشروط: saveToDownloads لا يعيد Uri عند الفشل وينظف ─────────────
    /**
     * مزوّد محتوى وهمي عادي (ContentProvider من SDK العام، بلا android.test.mock).
     * يُغلَّف عبر ContentResolver.wrap(...) فتُمرَّر كل استدعاءات
     * insert/openOutputStream/openInputStream/update/delete إليه مباشرة داخل العملية،
     * دون تسجيل في Manifest ودون subclass لدوال ContentResolver النهائية.
     * out/input يُعيدان ParcelFileDescriptor (أو null لمحاكاة فشل الفتح).
     */
    private class FakeProvider(
        private val out: () -> ParcelFileDescriptor?,
        private val input: () -> ParcelFileDescriptor?
    ) : ContentProvider() {
        val deleted = CopyOnWriteArrayList<Uri>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<String>?,
            selection: String?,
            selectionArgs: Array<String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = Uri.parse(ITEM_URI)

        // openAssetFile الافتراضي في ContentProvider يمرّ عبر openFile
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
            if (mode.contains('w')) out() else input()

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<String>?
        ): Int = 1

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
            deleted += uri
            return 1
        }

        companion object {
            const val ITEM_URI = "content://com.example.myapplication.backuptest.fake/item/1"
        }
    }

    private fun resolverFor(provider: FakeProvider): ContentResolver = ContentResolver.wrap(provider)

    private fun contextWith(resolver: ContentResolver) = object : ContextWrapper(context) {
        override fun getContentResolver(): ContentResolver = resolver
    }

    /** يفتح ملفاً واحداً للكتابة؛ يمكن فتح الملف نفسه لاحقاً للقراءة للتحقق من البايتات الفعلية. */
    private fun sinkFd(file: File = File(outDir, "sink_${System.nanoTime()}.bin")): ParcelFileDescriptor =
        ParcelFileDescriptor.open(
            file,
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        )

    /** مصدر قراءة يعيد البايتات المعطاة (ملف مؤقت جديد في كل فتح). */
    private fun readFd(bytes: ByteArray): ParcelFileDescriptor {
        val f = File(outDir, "readback_${System.nanoTime()}.bin").apply { writeBytes(bytes) }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    @Test
    fun saveToDownloads_nullOutputStream_throwsAndDeletesItem() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val src = File(outDir, "src.zip").apply { writeBytes(Random(5).nextBytes(1000)) }
        val provider = FakeProvider({ null }, { null })
        assertFails { BackupManager.saveToDownloads(contextWith(resolverFor(provider)), src, "x.zip") }
        assertEquals(1, provider.deleted.size)
    }

    @Test
    fun saveToDownloads_readBackMismatch_throwsAndDeletesItem() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val src = File(outDir, "src.zip").apply { writeBytes(Random(5).nextBytes(1000)) }
        val provider = FakeProvider(
            out = { sinkFd() },                  // يبتلع البيانات
            input = { readFd(ByteArray(10)) }    // يعيد بيانات مختلفة
        )
        assertFails { BackupManager.saveToDownloads(contextWith(resolverFor(provider)), src, "x.zip") }
        assertEquals(1, provider.deleted.size)
    }

    @Test
    fun saveToDownloads_matchingReadBack_returnsUriAndKeepsItem() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val bytes = Random(6).nextBytes(1000)
        val src = File(outDir, "src.zip").apply { writeBytes(bytes) }
        val actualWrittenFile = File(outDir, "matching_readback_sink.zip")
        val provider = FakeProvider(
            out = { sinkFd(actualWrittenFile) },
            input = { ParcelFileDescriptor.open(actualWrittenFile, ParcelFileDescriptor.MODE_READ_ONLY) }
        )
        val uri = BackupManager.saveToDownloads(contextWith(resolverFor(provider)), src, "x.zip")
        assertNotNull(uri)
        assertArrayEquals("provider readback must be the bytes actually written", bytes, actualWrittenFile.readBytes())
        assertTrue(provider.deleted.isEmpty())
    }

    // ───────────── 7) الاستعادة: قاعدة + صور بصورة متسقة وقابلة للتراجع ─────────────
    // تعمل على مجلدات مؤقتة داخل outDir فقط؛ لا تلمس قاعدة التطبيق ولا مجلد وصفاته الحقيقيين.
    private class RestoreFx(root: File) {
        val dbFile = File(root, "live/app.db")
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        val bakFile = File(dbFile.path + ".bak")
        val stagedDb = File(root, "staging/db.sqlite")
        val stagedRx = File(root, "staging/prescriptions")
        val rxDir = File(root, "live/prescriptions")
        val undoDir = File(root, "live/restore_img_undo")

        val oldDb = Random(11).nextBytes(3_000)
        val newDb = Random(12).nextBytes(3_500)
        val oldRx1 = Random(13).nextBytes(2_000)   // سيُستبدل
        val oldKeep = Random(14).nextBytes(1_500)  // غير موجود في النسخة => يبقى
        val newRx1 = Random(15).nextBytes(2_500)
        val newRx2 = Random(16).nextBytes(1_800)   // جديد => يُضاف

        init {
            dbFile.parentFile!!.mkdirs()
            rxDir.mkdirs()
            stagedRx.mkdirs()
            dbFile.writeBytes(oldDb)
            stagedDb.writeBytes(newDb)
            File(rxDir, "rx_1.jpg").writeBytes(oldRx1)
            File(rxDir, "rx_keep.jpg").writeBytes(oldKeep)
            File(stagedRx, "rx_1.jpg").writeBytes(newRx1)
            File(stagedRx, "rx_2.jpg").writeBytes(newRx2)
        }
    }

    private fun RestoreFx.swap(
        prepareSwap: () -> Unit = {},
        verifyDb: () -> Boolean = { true },
        afterImagesApplied: () -> Unit = {}
    ): Boolean = BackupManager.swapDatabaseAndImages(
        stagedDb = stagedDb,
        stagedPrescriptions = stagedRx,
        dbFile = dbFile,
        walFile = walFile,
        shmFile = shmFile,
        bakFile = bakFile,
        prescriptionsDir = rxDir,
        imageUndoDir = undoDir,
        prepareSwap = prepareSwap,
        closeDb = {},
        verifyDb = verifyDb,
        afterImagesApplied = afterImagesApplied
    )

    private fun RestoreFx.assertPreviousStateRestored() {
        assertArrayEquals("database must be the old one", oldDb, dbFile.readBytes())
        assertArrayEquals("replaced image must be restored", oldRx1, File(rxDir, "rx_1.jpg").readBytes())
        assertArrayEquals("untouched image must stay", oldKeep, File(rxDir, "rx_keep.jpg").readBytes())
        assertFalse("image added by the restore must be removed", File(rxDir, "rx_2.jpg").exists())
        assertEquals(setOf("rx_1.jpg", "rx_keep.jpg"), rxDir.list()!!.toSet())
        assertFalse("bak must not linger", bakFile.exists())
        assertFalse("undo dir must be cleaned after a successful rollback", undoDir.exists())
    }

    @Test
    fun restore_success_swapsDatabaseAndImages_andCleansUp() {
        val fx = RestoreFx(File(outDir, "rs_ok"))
        assertTrue(fx.swap())
        assertArrayEquals(fx.newDb, fx.dbFile.readBytes())
        assertArrayEquals(fx.newRx1, File(fx.rxDir, "rx_1.jpg").readBytes())
        assertArrayEquals(fx.newRx2, File(fx.rxDir, "rx_2.jpg").readBytes())
        assertArrayEquals(fx.oldKeep, File(fx.rxDir, "rx_keep.jpg").readBytes())
        assertFalse(fx.bakFile.exists())
        assertFalse(fx.undoDir.exists())
    }

    @Test
    fun restore_failureAfterImagesMoved_rollsBackDatabaseAndImages() {
        val fx = RestoreFx(File(outDir, "rs_after_images"))
        var imagesWereMoved = false
        val r = runCatching {
            fx.swap(afterImagesApplied = {
                imagesWereMoved = File(fx.rxDir, "rx_2.jpg").exists() &&
                        File(fx.rxDir, "rx_1.jpg").readBytes().contentEquals(fx.newRx1) &&
                        fx.dbFile.readBytes().contentEquals(fx.newDb)
                throw IOException("simulated failure after images moved")
            })
        }
        assertTrue("restore must not report success", r.isFailure)
        assertTrue("precondition: images and db were already switched when the failure hit", imagesWereMoved)
        fx.assertPreviousStateRestored()
    }

    @Test
    fun restore_imageVerificationFails_rollsBackDatabaseAndImages() {
        val fx = RestoreFx(File(outDir, "rs_img_verify"))
        val r = runCatching {
            fx.swap(afterImagesApplied = {
                // نفس الحجم، محتوى مختلف => يجب أن يكشفه SHA-256
                File(fx.rxDir, "rx_2.jpg").writeBytes(Random(99).nextBytes(fx.newRx2.size))
            })
        }
        assertTrue("restore must not report success", r.isFailure)
        fx.assertPreviousStateRestored()
    }

    @Test
    fun restore_databaseVerificationFails_returnsFalse_andNeverTouchesImages() {
        val fx = RestoreFx(File(outDir, "rs_db_verify"))
        assertFalse(fx.swap(verifyDb = { false }))
        fx.assertPreviousStateRestored()
    }

    @Test
    fun restore_prepareSwapFails_leavesEverythingUntouched() {
        val fx = RestoreFx(File(outDir, "rs_prepare"))
        assertFails { fx.swap(prepareSwap = { throw IOException("cannot close db") }) }
        fx.assertPreviousStateRestored()
    }

    @Test
    fun restore_refusesUnresolvedPreviousBackup_andPreservesIt() {
        val fx = RestoreFx(File(outDir, "rs_stale_bak"))
        fx.bakFile.writeBytes(byteArrayOf(9, 8, 7))
        val oldDbBefore = fx.dbFile.readBytes()
        val oldImageBefore = File(fx.rxDir, "rx_1.jpg").readBytes()
        assertFails { fx.swap() }
        assertArrayEquals(oldDbBefore, fx.dbFile.readBytes())
        assertArrayEquals(oldImageBefore, File(fx.rxDir, "rx_1.jpg").readBytes())
        assertArrayEquals(byteArrayOf(9, 8, 7), fx.bakFile.readBytes())
    }

    // ───────────── 8) Android < Q: النسخة السابقة في Downloads لا تضيع ─────────────
    private fun downloadsFx(tag: String): Triple<File, File, ByteArray> {
        val dir = File(outDir, "dl_$tag").apply { mkdirs() }
        val previous = Random(21).nextBytes(500)
        File(dir, "b.zip").writeBytes(previous)
        val src = File(outDir, "new_$tag.zip").apply { writeBytes(Random(22).nextBytes(900)) }
        return Triple(dir, src, previous)
    }

    @Test
    fun publishToDirectory_success_replacesPreviousAndLeavesNoTemp() {
        val (dir, src, _) = downloadsFx("ok")
        val out = BackupManager.publishToDirectory(src, dir, "b.zip")
        assertEquals(File(dir, "b.zip").path, out.path)
        assertArrayEquals(src.readBytes(), out.readBytes())
        assertEquals(listOf("b.zip"), dir.list()!!.toList())
    }

    @Test
    fun publishToDirectory_copyFailure_keepsPreviousBackup() {
        val (dir, src, previous) = downloadsFx("copy_fail")
        val r = runCatching {
            BackupManager.publishToDirectory(src, dir, "b.zip", copy = { s, d ->
                d.writeBytes(s.readBytes().copyOf(100)) // كتابة جزئية ثم فشل
                throw IOException("disk full")
            })
        }
        assertTrue(r.isFailure)
        assertArrayEquals("previous backup must survive", previous, File(dir, "b.zip").readBytes())
        assertEquals("temp file must be cleaned", listOf("b.zip"), dir.list()!!.toList())
    }

    @Test
    fun publishToDirectory_finalRenameFailure_restoresPreviousBackup() {
        val (dir, src, previous) = downloadsFx("rename_fail")
        val r = runCatching {
            BackupManager.publishToDirectory(
                src, dir, "b.zip",
                rename = { from, to ->
                    if (from.name.endsWith(".tmp")) false else from.renameTo(to)
                }
            )
        }
        assertTrue("final publication must fail", r.isFailure)
        assertArrayEquals("previous backup must be restored", previous, File(dir, "b.zip").readBytes())
        assertEquals("temporary and recovery files should be cleaned after successful rollback", listOf("b.zip"), dir.list()!!.toList())
    }

    @Test
    fun publishToDirectory_verificationFailure_keepsPreviousBackup() {
        val (dir, src, previous) = downloadsFx("verify_fail")
        // (أ) نفس الحجم لكن محتوى مختلف => SHA-256
        val sameLen = runCatching {
            BackupManager.publishToDirectory(src, dir, "b.zip", copy = { s, d ->
                d.writeBytes(Random(23).nextBytes(s.length().toInt()))
            })
        }
        assertTrue(sameLen.isFailure)
        assertArrayEquals(previous, File(dir, "b.zip").readBytes())
        assertEquals(listOf("b.zip"), dir.list()!!.toList())
        // (ب) نسخة مبتورة => الحجم
        val truncated = runCatching {
            BackupManager.publishToDirectory(src, dir, "b.zip", copy = { s, d ->
                d.writeBytes(s.readBytes().copyOf(10))
            })
        }
        assertTrue(truncated.isFailure)
        assertArrayEquals(previous, File(dir, "b.zip").readBytes())
        assertEquals(listOf("b.zip"), dir.list()!!.toList())
    }
}
