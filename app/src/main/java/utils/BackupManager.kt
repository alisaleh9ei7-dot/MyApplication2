package com.example.myapplication.utils

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.example.myapplication.data.local.AppDatabase
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabasePreflightV9
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.V9RestoreJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

object BackupManager {

    private const val DB_ENTRY = AppDatabase.DB_NAME
    private const val V9_DB_ENTRY = PharmacyDatabaseV9.DATABASE_NAME
    private const val PRESCRIPTIONS_PREFIX = PrescriptionStorage.DIR_NAME + "/"
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024 // سقف حجم الاستعادة (ضد Zip Bomb)
    private const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 16L * 1024 * 1024 // حد ملف ZIP مع هامش لرؤوس الأرشيف
    private const val BUFFER_SIZE = 8 * 1024

    /** مجلد تراجع صور الوصفات أثناء الاستعادة (داخل filesDir كي لا يُمسح كـ cache أثناء العملية). */
    private const val IMAGE_UNDO_DIR = "restore_img_undo"

    // أقل إصدار مسموح باستعادته. اخفضه فقط بعد كتابة Migrations للإصدارات الأقدم.
    private const val MIN_SUPPORTED_DB_VERSION = 6

    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /** مجلد العمل المؤقت للنسخ الاحتياطي (داخل cacheDir). يُمسح عند بداية كل نسخة وفي finally. */
    internal const val WORK_DIR = "backup_work"

    /**
     * قفل واحد مشترك بين النسخ والاستعادة: لا يعمل أي منهما أثناء الآخر ولا تعمل نسختان معاً.
     * يُؤخذ بـ tryLock: إن كانت عملية أخرى جارية تُرفض هذه فوراً (null / false) ولا تنتظر.
     */
    private val opMutex = Mutex()

    /**
     * للاختبار فقط (androidTest): يُستدعى داخل قفل الكتابة بعد نسخ الملفات مباشرة،
     * ليتمكن الاختبار من إبقاء القفل مفتوحاً مدة معروفة. يجب أن يبقى null في الإنتاج.
     */
    @Volatile
    internal var testHookInsideSnapshotLock: (() -> Unit)? = null

    /**
     * Test-only publisher override for raw recovery export. Null in production.
     */
    @Volatile
    internal var rawRecoveryPublishForTest: (suspend (File, String) -> Uri)? = null

    /** إنشاء نسخة مستقلة لقاعدة V9 فقط؛ لا تخلطها مع ملف V7 أو صور الوصفات. */
    suspend fun createBackupV9(context: Context): Uri? {
        val appContext = context.applicationContext
        val dbFile = appContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        if (!dbFile.exists()) return null
        val db = PharmacyDatabaseV9.getDatabase(appContext)
        return createBackupFromV9(appContext, db, dbFile)
    }

    internal suspend fun createBackupFromV9(
        appContext: Context,
        db: PharmacyDatabaseV9,
        dbFile: File,
        publish: suspend (zip: File, name: String) -> Uri = { zip, name -> saveToDownloads(appContext, zip, name) }
    ): Uri? = withContext(Dispatchers.IO) {
        if (!opMutex.tryLock()) return@withContext null
        val work = File(appContext.cacheDir, "backup_work_v9")
        try {
            if (!dbFile.exists()) return@withContext null
            work.deleteRecursively()
            if (!work.mkdirs()) throw IOException("Cannot create V9 backup work dir")
            val snap = File(work, V9_DB_ENTRY)
            takeSnapshotV9(db, dbFile, snap)
            finalizeSnapshotV9(snap)
            val zipName = "Pharmacy_POS_V9_Backup_${System.currentTimeMillis()}.zip"
            val zipFile = File(work, zipName)
            val expected = writeV9Zip(snap, zipFile)
            verifyZip(zipFile, expected)
            publish(zipFile, zipName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        } finally {
            work.deleteRecursively()
            opMutex.unlock()
        }
    }

    private suspend fun takeSnapshotV9(db: PharmacyDatabaseV9, dbFile: File, snap: File) {
        val walFile = File(dbFile.path + "-wal")
        val snapWal = File(snap.path + "-wal")
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                val mainLen = dbFile.length()
                val walLen = if (walFile.exists()) walFile.length() else 0L
                dbFile.copyTo(snap, overwrite = true)
                if (walLen > 0L) walFile.copyTo(snapWal, overwrite = true)
                val walLenAfter = if (walFile.exists()) walFile.length() else 0L
                check(dbFile.length() == mainLen && snap.length() == mainLen && walLenAfter == walLen) {
                    "V9 database files changed during snapshot"
                }
                if (walLen > 0L) check(snapWal.length() == walLen) { "V9 WAL copy incomplete" }
                Unit
            }
        }
    }

    private fun finalizeSnapshotV9(snap: File) {
        SQLiteDatabase.openDatabase(snap.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val row = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { readCheckpointRow(it) }
            if (!isCheckpointComplete(row)) throw IOException("V9 snapshot checkpoint failed")
            val quick = db.rawQuery("PRAGMA quick_check", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            if (quick != "ok" || db.version != 16 || !DatabaseVerifierV9.verify(db).isValid) {
                throw IOException("V9 snapshot verification failed")
            }
        }
        val wal = File(snap.path + "-wal")
        if (wal.exists() && wal.length() != 0L) throw IOException("V9 snapshot WAL not empty after checkpoint")
    }

    private fun writeV9Zip(snap: File, zipFile: File): Map<String, ExpectedEntry> {
        val expected = LinkedHashMap<String, ExpectedEntry>()
        ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zip ->
            expected[V9_DB_ENTRY] = addZipEntry(zip, V9_DB_ENTRY, snap)
        }
        return expected
    }

    /**
     * Exports the raw V9 SQLite files without opening Room or SQLite.
     * This is a recovery copy only: it is not validated and must not be restored
     * through the normal V9 restore flow. The database and any WAL/SHM sidecars
     * are copied as-is, and the source files are never modified.
     */
    suspend fun exportRawV9RecoveryCopy(context: Context): Uri? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (!opMutex.tryLock()) return@withContext null
        val work = File(appContext.cacheDir, "raw_v9_recovery_work")
        try {
            val dbFile = appContext.getDatabasePath(V9_DB_ENTRY)
            if (!dbFile.isFile) return@withContext null
            work.deleteRecursively()
            if (!work.mkdirs()) throw IOException("Cannot create raw V9 recovery work dir")

            val sourceFiles = listOf(
                dbFile,
                File(dbFile.path + "-wal"),
                File(dbFile.path + "-shm")
            ).filter { it.isFile }
            if (sourceFiles.isEmpty()) return@withContext null

            val snapshots = sourceFiles.map { source ->
                val beforeLength = source.length()
                val beforeModified = source.lastModified()
                val copy = File(work, source.name)
                source.copyTo(copy, overwrite = true)
                if (source.length() != beforeLength ||
                    source.lastModified() != beforeModified ||
                    copy.length() != beforeLength
                ) {
                    throw IOException("V9 recovery file changed while being copied: ${source.name}")
                }
                copy
            }

            val note = File(work, "RECOVERY_COPY_README.txt").apply {
                writeText(
                    "RAW V9 RECOVERY COPY\n" +
                        "This archive contains unvalidated copies of the V9 SQLite database files.\n" +
                        "It may be incomplete or inconsistent if SQLite was writing during export.\n" +
                        "Do not import this archive using the normal V9 restore function.\n" +
                        "Preserve the original archive and seek technical review before recovery.\n",
                    Charsets.UTF_8
                )
            }
            val zipName = "Pharmacy_POS_V9_Raw_Recovery_${System.currentTimeMillis()}.zip"
            val zipFile = File(work, zipName)
            ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zip ->
                (snapshots + note).forEach { file ->
                    zip.putNextEntry(ZipEntry(file.name))
                    FileInputStream(file).use { input -> input.copyTo(zip, BUFFER_SIZE) }
                    zip.closeEntry()
                }
            }
            rawRecoveryPublishForTest?.invoke(zipFile, zipName)
                ?: saveToDownloads(appContext, zipFile, zipName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        } finally {
            work.deleteRecursively()
            opMutex.unlock()
        }
    }

    /** استعادة نسخة V9 فقط. لا تُقبل نسخة V7 ولا يُفتح Room قبل تحقق الملف المرحلي. */
    suspend fun restoreBackupV9(context: Context, backupUri: Uri): Boolean =
        restoreBackupV9WithArchiveLimit(context, backupUri, MAX_ARCHIVE_BYTES)

    /** Test seam: exercises the same restore path with a small archive-copy limit. */
    internal suspend fun restoreBackupV9WithArchiveLimitForTest(
        context: Context,
        backupUri: Uri,
        maxArchiveBytes: Long
    ): Boolean {
        require(maxArchiveBytes > 0L)
        return restoreBackupV9WithArchiveLimit(context, backupUri, maxArchiveBytes)
    }

    private suspend fun restoreBackupV9WithArchiveLimit(
        context: Context,
        backupUri: Uri,
        maxArchiveBytes: Long
    ): Boolean = withContext(Dispatchers.IO) {
        if (!opMutex.tryLock()) return@withContext false
        try {
            restoreV9Locked(context.applicationContext, backupUri, maxArchiveBytes)
        } finally {
            opMutex.unlock()
        }
    }

    private fun restoreV9Locked(
        appContext: Context,
        backupUri: Uri,
        maxArchiveBytes: Long
    ): Boolean {
        val tempZip = File(appContext.cacheDir, "temp_restore_v9.zip")
        val staging = File(appContext.cacheDir, "restore_staging_v9")
        val dbFile = appContext.getDatabasePath(PharmacyDatabaseV9.DATABASE_NAME)
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        val bakFile = File(dbFile.path + ".bak")
        return try {
            if (bakFile.exists() || File(dbFile.path + ".restore_failed").exists()) {
                throw IOException("Unresolved previous V9 restore state; preserve recovery files")
            }
            if (tempZip.exists() && !tempZip.delete()) throw IOException("Cannot clear V9 restore zip")
            if (staging.exists() && !staging.deleteRecursively()) throw IOException("Cannot clear V9 staging")
            if (!staging.mkdirs() && !staging.isDirectory) throw IOException("Cannot create V9 staging")
            val input = appContext.contentResolver.openInputStream(backupUri) ?: return false
            input.use { source -> copyLimited(source, tempZip, maxArchiveBytes) }
            val stagedDb = File(staging, V9_DB_ENTRY)
            var foundDb = false
            var total = 0L
            ZipInputStream(FileInputStream(tempZip).buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (isUnsafeEntryName(name)) throw SecurityException("Unsafe V9 ZIP entry")
                    if (!entry.isDirectory) {
                        if (name != V9_DB_ENTRY || foundDb) throw IOException("Unexpected or duplicate V9 ZIP entry: $name")
                        total += copyLimited(zis, stagedDb, MAX_TOTAL_BYTES - total)
                        foundDb = true
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
            if (!foundDb || !isCompatibleV9Database(appContext, stagedDb)) return false
            val emptyImages = File(staging, "empty_images").apply { mkdirs() }
            val emptyTarget = File(staging, "empty_target")
            val emptyUndo = File(staging, "empty_undo")
            swapDatabaseAndImages(
                stagedDb = stagedDb,
                stagedPrescriptions = emptyImages,
                dbFile = dbFile,
                walFile = walFile,
                shmFile = shmFile,
                bakFile = bakFile,
                prescriptionsDir = emptyTarget,
                imageUndoDir = emptyUndo,
                beforeSwap = { V9RestoreJournal.begin(dbFile) },
                prepareSwap = {
                    val live = runCatching { PharmacyDatabaseV9.getDatabase(appContext) }.getOrNull()
                    val liveHeaderValid = !dbFile.isFile || DatabasePreflightV9.hasValidSqliteHeader(dbFile)
                    val checkpoint = when {
                        live != null -> live.openHelper.writableDatabase
                            .query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                                if (cursor.moveToFirst() && cursor.columnCount >= 3) intArrayOf(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2)) else null
                            }
                        dbFile.isFile && liveHeaderValid -> {
                            // Safe-mode restore checkpoints a readable SQLite file directly before preserving it.
                            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { sqlite ->
                                sqlite.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { readCheckpointRow(it) }
                            }
                        }
                        else -> null // Missing or invalid-header live DB: it cannot be checkpointed; preserve the main file during swap.
                    }
                    if (dbFile.isFile && liveHeaderValid && !isCheckpointComplete(checkpoint)) {
                        throw IOException("V9 live database checkpoint failed")
                    }
                    PharmacyDatabaseV9.closeAndReset()
                },
                closeDb = { PharmacyDatabaseV9.closeAndReset() },
                verifyDb = {
                    try {
                        val migratedVersion = PharmacyDatabaseV9.migrateRestoredDatabaseAndVerify(appContext)
                        PharmacyDatabaseV9.markRestoredDatabaseVerified(appContext)
                        migratedVersion == 16 &&
                            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { restored ->
                                val checkpoint = restored.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { readCheckpointRow(it) }
                                isCheckpointComplete(checkpoint) &&
                                    restored.rawQuery("PRAGMA quick_check", null).use { c ->
                                        c.moveToFirst() && c.getString(0) == "ok"
                                    } &&
                                    DatabaseVerifierV9.verify(restored).isValid
                            }
                    } catch (failure: Exception) {
                        failure.printStackTrace()
                        false
                    }
                },
                commitRestore = { V9RestoreJournal.markCommitted(dbFile) },
                rollbackRestore = {
                    V9RestoreJournal.recover(dbFile) { candidate ->
                        isCompatibleV9Database(appContext, candidate)
                    }
                    if (dbFile.isFile) PharmacyDatabaseV9.markRestoredDatabaseVerified(appContext)
                },
                finishRestore = { V9RestoreJournal.finishCommitted(dbFile) }
            )
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            tempZip.delete()
            staging.deleteRecursively()
        }
    }

    /**
     * Checks a staged or rollback V9 database without changing it.
     * Room performs schema migrations only after the candidate is installed; the normal
     * Room callback reconciles the current trigger set after those migrations complete.
     */
    private fun isCompatibleV9Database(context: Context, file: File): Boolean {
        if (!DatabasePreflightV9.hasValidSqliteHeader(file)) return false
        val preflight = DatabasePreflightV9.verify(context, file)
            as? DatabasePreflightV9.Result.VerifiedExisting ?: return false
        if (preflight.schemaVersion !in 11..16) return false
        return try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                DatabaseVerifierV9.verify(db).isValid
            }
        } catch (failure: Exception) {
            failure.printStackTrace()
            false
        }
    }

    // ───────────────────────── إنشاء النسخة ─────────────────────────
    suspend fun createBackup(context: Context): Uri? {
        val appContext = context.applicationContext
        val dbFile = appContext.getDatabasePath(AppDatabase.DB_NAME)
        if (!dbFile.exists()) return null
        return createBackupFrom(
            appContext = appContext,
            db = AppDatabase.getDatabase(appContext),
            dbFile = dbFile,
            prescriptionsDir = File(appContext.filesDir, PrescriptionStorage.DIR_NAME)
        )
    }

    /**
     * الاتساق: (1) لقطة تُؤخذ تحت قفل كتابة قصير جداً (نسخ db و-wal فقط)،
     * (2) checkpoint والتحقق على النسخة لا على القاعدة الحية، (3) ZIP يُبنى من اللقطة ثم يُقرأ ويُقارن.
     * أي فشل => null ولا يُعلن نجاح، والملفات المؤقتة تُحذف دائماً.
     */
    internal suspend fun createBackupFrom(
        appContext: Context,
        db: AppDatabase,
        dbFile: File,
        prescriptionsDir: File,
        publish: suspend (zip: File, name: String) -> Uri = { zip, name ->
            saveToDownloads(appContext, zip, name)
        }
    ): Uri? = withContext(Dispatchers.IO) {
        if (!opMutex.tryLock()) return@withContext null
        val work = File(appContext.cacheDir, WORK_DIR)
        try {
            if (!dbFile.exists()) return@withContext null

            // بقايا نسخ سابقة قُتلت عمليتها (الإصدار القديم كان يضع الـ ZIP في جذر cacheDir)
            appContext.cacheDir.listFiles { f -> f.name.startsWith("Pharmacy_Backup_") }
                ?.forEach { it.delete() }
            work.deleteRecursively()
            if (!work.mkdirs()) throw IOException("Cannot create work dir")

            val snap = File(work, DB_ENTRY)
            takeSnapshot(db, dbFile, snap)       // قفل كتابة قصير
            finalizeSnapshot(snap)               // checkpoint + quick_check + version على النسخة

            val zipName = "Pharmacy_Backup_${System.currentTimeMillis()}.zip"
            val zipFile = File(work, zipName)
            val expected = writeZip(snap, prescriptionsDir, zipFile)
            verifyZip(zipFile, expected)         // قراءة كاملة + مقارنة SHA-256 لكل إدخال

            publish(zipFile, zipName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        } finally {
            work.deleteRecursively()
            opMutex.unlock()
        }
    }

    /**
     * ينسخ db و-wal تحت قفل كتابة صريح (BEGIN IMMEDIATE عبر Room 2.8). لا يوجد checkpoint هنا:
     * checkpoint داخل معاملة مفتوحة يفشل أصلاً، والنسخة (db + wal) متسقة لأن لا كاتب ولا checkpoint أثناء القفل.
     * يجب أن يبقى القفل قصيراً: لا ضغط ولا فحص هنا.
     */
    private suspend fun takeSnapshot(db: AppDatabase, dbFile: File, snap: File) {
        val walFile = File(dbFile.path + "-wal")
        val snapWal = File(snap.path + "-wal")
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                val mainLen = dbFile.length()
                val walLen = if (walFile.exists()) walFile.length() else 0L

                dbFile.copyTo(snap, overwrite = true)
                if (walLen > 0L) walFile.copyTo(snapWal, overwrite = true)

                testHookInsideSnapshotLock?.invoke()

                // فحص دفاعي: أي تغيّر في الأحجام أثناء القفل يعني أن القفل لم يعمل => اللقطة مرفوضة
                val walLenAfter = if (walFile.exists()) walFile.length() else 0L
                check(dbFile.length() == mainLen && snap.length() == mainLen && walLenAfter == walLen) {
                    "Database files changed during snapshot"
                }
                if (walLen > 0L) check(snapWal.length() == walLen) { "WAL copy incomplete" }
                Unit
            }
        }
    }

    /** يقرأ صف نتيجة PRAGMA wal_checkpoint: (busy, log, checkpointed) أو null إن لم يوجد صف صالح. */
    internal fun readCheckpointRow(c: Cursor): IntArray? {
        if (!c.moveToFirst() || c.columnCount < 3) return null
        return intArrayOf(c.getInt(0), c.getInt(1), c.getInt(2))
    }

    /**
     * نجاح checkpoint: busy == 0 و log == checkpointed.
     * TRUNCATE الناجح يعطي (0,0,0)؛ وقاعدة غير WAL تعطي (0,-1,-1). أي صف مفقود أو ناقص = فشل.
     */
    internal fun isCheckpointComplete(row: IntArray?): Boolean =
        row != null && row.size >= 3 && row[0] == 0 && row[1] == row[2]

    /** يثبّت اللقطة ويتحقق منها. يرمي استثناء عند أي فشل. */
    internal fun finalizeSnapshot(snap: File) {
        SQLiteDatabase.openDatabase(snap.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val row = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { readCheckpointRow(it) }
            if (!isCheckpointComplete(row)) {
                throw IOException("Snapshot checkpoint failed: ${row?.joinToString(prefix = "[", postfix = "]")}")
            }
            val quick = db.rawQuery("PRAGMA quick_check", null)
                .use { c -> if (c.moveToFirst()) c.getString(0) else null }
            if (quick != "ok") throw IOException("Snapshot quick_check failed: $quick")
            if (db.version != AppDatabase.DB_VERSION) {
                throw IOException("Snapshot version ${db.version} != ${AppDatabase.DB_VERSION}")
            }
        }
        val wal = File(snap.path + "-wal")
        if (wal.exists() && wal.length() != 0L) throw IOException("Snapshot WAL not empty after checkpoint")
    }

    internal class ExpectedEntry(val size: Long, val sha256: ByteArray)

    /** يبني الـ ZIP من اللقطة وصور الوصفات، ويعيد الحجم وSHA-256 المتوقعين لكل إدخال. */
    internal suspend fun writeZip(
        snap: File,
        prescriptionsDir: File,
        zipFile: File
    ): Map<String, ExpectedEntry> {
        val expected = LinkedHashMap<String, ExpectedEntry>()
        ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zip ->
            expected[DB_ENTRY] = addZipEntry(zip, DB_ENTRY, snap)
            val files = prescriptionsDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
            for (file in files) {
                currentCoroutineContext().ensureActive()
                val name = PRESCRIPTIONS_PREFIX + file.name
                expected[name] = addZipEntry(zip, name, file)
            }
        }
        return expected
    }

    private fun addZipEntry(zip: ZipOutputStream, name: String, source: File): ExpectedEntry {
        val sizeBefore = source.length()
        val md = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        zip.putNextEntry(ZipEntry(name))
        FileInputStream(source).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                zip.write(buffer, 0, n)
                md.update(buffer, 0, n)
                copied += n
            }
        }
        zip.closeEntry()
        // ملف تغيّر أثناء قراءته (مثلاً صورة قيد الكتابة) => تفشل النسخة كلها ويُعاد المحاولة
        if (copied != sizeBefore || source.length() != copied) {
            throw IOException("File changed while being backed up: ${source.name}")
        }
        return ExpectedEntry(copied, md.digest())
    }

    /**
     * يقرأ الـ ZIP كاملاً (java.util.zip يتحقق من CRC عند نهاية كل إدخال)
     * ويطابق مجموعة الإدخالات بالضبط (لا ناقص ولا زائد ولا مكرر) مع الحجم وSHA-256 لكل إدخال،
     * بما فيه قاعدة البيانات وكل صور الوصفات.
     */
    internal fun verifyZip(zipFile: File, expected: Map<String, ExpectedEntry>) {
        if (!zipFile.exists() || zipFile.length() == 0L) throw IOException("ZIP missing or empty")
        val seen = HashSet<String>()
        ZipInputStream(FileInputStream(zipFile).buffered()).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                val exp = expected[name] ?: throw IOException("Unexpected ZIP entry: $name")
                if (!seen.add(name)) throw IOException("Duplicate ZIP entry: $name")
                val (size, sha) = digestStream(zis)
                if (size != exp.size || !sha.contentEquals(exp.sha256)) {
                    throw IOException("ZIP entry mismatch: $name")
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (seen.size != expected.size) throw IOException("ZIP is missing entries")
    }

    private fun digestStream(input: InputStream): Pair<Long, ByteArray> {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            md.update(buffer, 0, n)
            total += n
        }
        return total to md.digest()
    }

    private fun sha256(file: File): ByteArray = FileInputStream(file).use { digestStream(it).second }

    // ───────────────────────── الاستعادة ─────────────────────────
    /**
     * تعيد true عند النجاح. بعد النجاح يجب إعادة تشغيل التطبيق (استدعِ restartApp)
     * لأن الـ DAOs الموجودة في الـ ViewModels كانت مرتبطة بالقاعدة القديمة المغلقة.
     * تُرفض فوراً (false) إن كانت نسخة احتياطية أو استعادة أخرى جارية.
     */
    suspend fun restoreBackup(context: Context, backupUri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (!opMutex.tryLock()) return@withContext false
        try {
            restoreLocked(context.applicationContext, backupUri)
        } finally {
            opMutex.unlock()
        }
    }

    // مراحل الاستعادة: نسخ ثم فك إلى staging ثم تحقق، ثم swapDatabaseAndImages (قاعدة + صور قابلة للتراجع)
    private fun restoreLocked(appContext: Context, backupUri: Uri): Boolean {
        val tempZip = File(appContext.cacheDir, "temp_restore.zip")
        val staging = File(appContext.cacheDir, "restore_staging")
        val dbFile = appContext.getDatabasePath(AppDatabase.DB_NAME)
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        val bakFile = File(dbFile.path + ".bak")

        return try {
            // لا تبدأ استعادة جديدة فوق بقايا استعادة سابقة؛ قد تحتوي النسخ الوحيدة للملفات القديمة.
            val imageUndoDir = File(appContext.filesDir, IMAGE_UNDO_DIR)
            val failedDbFile = File(dbFile.path + ".restore_failed")
            if (bakFile.exists() || imageUndoDir.exists() || failedDbFile.exists()) {
                throw IOException("Unresolved previous restore state; preserve .bak/undo/failed files")
            }
            if (tempZip.exists() && !tempZip.delete()) throw IOException("Cannot clear restore zip")
            if (staging.exists() && !staging.deleteRecursively()) throw IOException("Cannot clear restore staging")
            if (!staging.mkdirs() && !staging.isDirectory) throw IOException("Cannot create restore staging")

            // 1. نسخ الملف المختار إلى مكان مؤقت
            val input = appContext.contentResolver.openInputStream(backupUri)
                ?: return false
            input.use { i -> FileOutputStream(tempZip).use { o -> i.copyTo(o) } }

            // 2. فك الضغط إلى مجلد مؤقت مع حماية Zip Slip وحد الحجم
            val stagedDb = File(staging, "db.sqlite")
            val stagedPrescriptions = File(staging, PrescriptionStorage.DIR_NAME).apply { mkdirs() }
            var foundDb = false
            var total = 0L

            ZipInputStream(FileInputStream(tempZip).buffered()).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (isUnsafeEntryName(name)) {
                        throw SecurityException("Unsafe zip entry: $name")
                    }
                    if (!entry.isDirectory) {
                        when {
                            name == DB_ENTRY -> {
                                total += copyLimited(zis, stagedDb, MAX_TOTAL_BYTES - total)
                                foundDb = true
                            }
                            name.startsWith(PRESCRIPTIONS_PREFIX) -> {
                                val fileName = name.removePrefix(PRESCRIPTIONS_PREFIX)
                                val target = safeChild(stagedPrescriptions, fileName)
                                    ?: throw SecurityException("Unsafe zip entry: $name")
                                total += copyLimited(zis, target, MAX_TOTAL_BYTES - total)
                            }
                            // أي ملف آخر يُتجاهل
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            // 3. التحقق من القاعدة المُستخرجة قبل لمس القاعدة الحالية
            if (!foundDb) return false
            if (!hasSqliteHeader(stagedDb)) return false
            if (!isCompatibleDatabase(stagedDb)) return false

            // 4–6. تبديل القاعدة ثم نقل الصور ضمن عملية واحدة قابلة للتراجع (قاعدة + صور).
            // الصور تُنقل بعد نجاح تبديل القاعدة والتحقق منها، ويُتحقق منها بدورها قبل إعلان النجاح.
            swapDatabaseAndImages(
                stagedDb = stagedDb,
                stagedPrescriptions = stagedPrescriptions,
                dbFile = dbFile,
                walFile = walFile,
                shmFile = shmFile,
                bakFile = bakFile,
                prescriptionsDir = PrescriptionStorage.dir(appContext),
                imageUndoDir = File(appContext.filesDir, IMAGE_UNDO_DIR),
                prepareSwap = {
                    AppDatabase.getDatabase(appContext).openHelper.writableDatabase
                        .query("PRAGMA wal_checkpoint(TRUNCATE)")
                        .use { it.moveToFirst() }
                    AppDatabase.closeAndReset()
                },
                closeDb = { AppDatabase.closeAndReset() },
                // التحقق عبر Room نفسه (يفحص المخطط والسلامة)
                verifyDb = {
                    try {
                        AppDatabase.getDatabase(appContext).openHelper.writableDatabase
                            .query("PRAGMA quick_check")
                            .use { c -> c.moveToFirst() && c.getString(0) == "ok" }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        false
                    }
                }
            )
        } catch (e: Exception) {
            // أي تراجع للقاعدة/الصور تمّ داخل swapDatabaseAndImages قبل وصول الاستثناء إلى هنا
            e.printStackTrace()
            false
        } finally {
            tempZip.delete()
            staging.deleteRecursively()
        }
    }

    /** سجل تراجع نقل الصور: ما استُبدل (له نسخة قديمة في undoDir) وما أُضيف (يُحذف عند التراجع). */
    private class ImageUndo(val targetDir: File, val undoDir: File) {
        val replaced = ArrayList<String>()
        val added = ArrayList<String>()
    }

    /**
     * تبديل القاعدة ثم نقل الصور كوحدة واحدة:
     *  1) prepareSwap (checkpoint ثم إغلاق القاعدة)، حفظ القديمة .bak، وضع الجديدة، verifyDb.
     *     إن فشل أي شيء هنا لا تُلمس الصور أصلاً.
     *  2) نقل الصور مع حفظ نسخة من كل ملف سيُستبدل، ثم التحقق من كل صورة (الحجم + SHA-256).
     *  3) النجاح يُعلن فقط بعد (1) و(2). عند أي فشل أو استثناء بعد بدء (2): تُعاد الصور السابقة
     *     (ما أُضيف يُحذف وما استُبدل يُسترجع) ثم تُعاد القاعدة القديمة. false = رُفضت دون تغيير،
     *     واستثناء = فشل بعد التراجع (يلتقطه المستدعي).
     * مسار V9 يمرر سجل استرداد دائم ويعالجه قبل فتح Room عند التشغيل التالي؛ مسار V7 القديم لا يستخدم هذا السجل.
     */
    fun swapDatabaseAndImages(
        stagedDb: File,
        stagedPrescriptions: File,
        dbFile: File,
        walFile: File,
        shmFile: File,
        bakFile: File,
        prescriptionsDir: File,
        imageUndoDir: File,
        prepareSwap: () -> Unit,
        closeDb: () -> Unit,
        verifyDb: () -> Boolean,
        beforeSwap: () -> Unit = {},
        commitRestore: () -> Unit = {},
        rollbackRestore: (() -> Unit)? = null,
        finishRestore: (() -> Unit)? = null,
        afterImagesApplied: () -> Unit = {} // نقطة حقن فشل للاختبار فقط
    ): Boolean {
        var databaseSwapStarted = false
        var restoreJournalStarted = false
        var imagesStarted = false
        var committed = false
        var databaseVerificationRejected = false
        val undo = ImageUndo(prescriptionsDir, imageUndoDir)

        // بقايا العملية السابقة لا تُحذف؛ رفض الاستعادة أكثر أماناً من فقدان سجل التراجع.
        if (bakFile.exists() || imageUndoDir.exists() || File(dbFile.path + ".restore_failed").exists()) {
            throw IOException("Unresolved previous restore state")
        }

        try {
            prepareSwap()
            beforeSwap() // Durable journal is in place immediately before the first file swap.
            restoreJournalStarted = rollbackRestore != null

            if (dbFile.exists()) {
                if (!dbFile.renameTo(bakFile)) throw IOException("Cannot preserve old database")
            }
            databaseSwapStarted = true

            if (walFile.exists() && !walFile.delete()) throw IOException("Cannot remove database WAL")
            if (shmFile.exists() && !shmFile.delete()) throw IOException("Cannot remove database SHM")
            stagedDb.copyTo(dbFile, overwrite = false)

            if (!verifyDb()) {
                databaseVerificationRejected = true
                throw IOException("Restored database verification failed")
            }

            imagesStarted = true
            applyImages(undo, stagedPrescriptions)
            afterImagesApplied()
            verifyImages(undo, stagedPrescriptions)
            commitRestore()
            committed = true
        } catch (failure: Exception) {
            var rollbackFailure: Exception? = null
            if (imagesStarted) {
                try {
                    rollbackImages(undo)
                } catch (e: Exception) {
                    rollbackFailure = e
                }
            }
            if (rollbackRestore != null && restoreJournalStarted) {
                try {
                    closeDb()
                    rollbackRestore()
                } catch (e: Exception) {
                    if (rollbackFailure == null) rollbackFailure = e else rollbackFailure.addSuppressed(e)
                }
            } else if (databaseSwapStarted) {
                try {
                    rollbackDatabase(dbFile, walFile, shmFile, bakFile, closeDb)
                } catch (e: Exception) {
                    if (rollbackFailure == null) rollbackFailure = e else rollbackFailure.addSuppressed(e)
                }
            }
            if (rollbackFailure != null) {
                rollbackFailure.addSuppressed(failure)
                throw IOException("Restore failed and rollback was incomplete; preserve recovery files", rollbackFailure)
            }
            if (databaseVerificationRejected) return false
            throw failure
        }

        if (committed) {
            // A V9 journal owns its database backup cleanup; failures remain recoverable at startup.
            if (finishRestore != null) {
                try {
                    finishRestore()
                } catch (cleanupFailure: Exception) {
                    cleanupFailure.printStackTrace()
                }
            } else if (bakFile.exists() && !bakFile.delete()) {
                IOException("Restore committed; old database backup remains at ${bakFile.path}").printStackTrace()
            }
            if (imageUndoDir.exists() && !imageUndoDir.deleteRecursively()) {
                IOException("Restore committed; image undo directory remains at ${imageUndoDir.path}").printStackTrace()
            }
        }
        return true
    }

    /** إضافة/استبدال بنفس الاسم فقط (لا يحذف شيئاً). يحفظ نسخة موثقة قبل استبدال أي ملف. */
    private fun applyImages(undo: ImageUndo, stagedDir: File) {
        if (undo.undoDir.exists()) throw IOException("Image undo directory already exists")
        if (!undo.undoDir.mkdirs()) throw IOException("Cannot create image undo dir")
        if (!undo.targetDir.exists() && !undo.targetDir.mkdirs()) throw IOException("Cannot create prescription dir")
        val staged = stagedDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        for (src in staged) {
            val target = File(undo.targetDir, src.name)
            if (target.exists()) {
                val saved = File(undo.undoDir, src.name)
                target.copyTo(saved, overwrite = false)
                if (saved.length() != target.length() || !sha256(saved).contentEquals(sha256(target))) {
                    throw IOException("Image undo copy verification failed: ${src.name}")
                }
                undo.replaced += src.name
            } else {
                undo.added += src.name // قبل النسخ: ملف ناقص يُحذف عند التراجع
            }
            src.copyTo(target, overwrite = true)
        }
    }

    private fun verifyImages(undo: ImageUndo, stagedDir: File) {
        val staged = stagedDir.listFiles()?.filter { it.isFile }.orEmpty()
        for (src in staged) {
            val target = File(undo.targetDir, src.name)
            if (!target.isFile || target.length() != src.length() ||
                !sha256(target).contentEquals(sha256(src))
            ) {
                throw IOException("Restored image mismatch: ${src.name}")
            }
        }
    }

    /** يعيد الصور القديمة ويتحقق منها؛ يحتفظ بمجلد التراجع عند أي فشل. */
    private fun rollbackImages(undo: ImageUndo) {
        var failure: Exception? = null
        for (name in undo.added) {
            val f = File(undo.targetDir, name)
            if (f.exists() && !f.delete() && failure == null) failure = IOException("Cannot remove added image: $name")
        }
        for (name in undo.replaced) {
            try {
                val saved = File(undo.undoDir, name)
                val target = File(undo.targetDir, name)
                if (!saved.isFile) throw IOException("Missing image undo file: $name")
                target.parentFile?.mkdirs()
                saved.copyTo(target, overwrite = true)
                if (target.length() != saved.length() || !sha256(target).contentEquals(sha256(saved))) {
                    throw IOException("Image rollback verification failed: $name")
                }
            } catch (e: Exception) {
                if (failure == null) failure = e else failure.addSuppressed(e)
            }
        }
        failure?.let { throw it }
        if (undo.undoDir.exists() && !undo.undoDir.deleteRecursively()) {
            throw IOException("Cannot remove image undo directory after rollback")
        }
    }

    /** يعيد تشغيل التطبيق بعد استعادة ناجحة. */
    fun restartApp(context: Context) {
        val appContext = context.applicationContext
        val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) }
        if (intent != null) appContext.startActivity(intent)
        exitProcess(0)
    }

    // ───────────────────────── دوال مساعدة ─────────────────────────
    private fun rollbackDatabase(
        dbFile: File,
        walFile: File,
        shmFile: File,
        bakFile: File,
        closeDb: () -> Unit
    ) {
        closeDb()
        val failedDb = File(dbFile.path + ".restore_failed")
        if (failedDb.exists()) throw IOException("Previous failed database file exists; preserve it")

        if (dbFile.exists() && !dbFile.renameTo(failedDb)) {
            throw IOException("Cannot preserve failed database during rollback")
        }
        if (walFile.exists() && !walFile.delete()) throw IOException("Cannot remove WAL during rollback")
        if (shmFile.exists() && !shmFile.delete()) throw IOException("Cannot remove SHM during rollback")

        if (bakFile.exists()) {
            if (!bakFile.renameTo(dbFile)) {
                if (failedDb.exists() && !failedDb.renameTo(dbFile)) {
                    throw IOException("Cannot restore old database or put failed database back; recovery files preserved")
                }
                throw IOException("Cannot restore old database; backup preserved")
            }
        } else if (failedDb.exists()) {
            // كانت القاعدة غير موجودة قبل العملية؛ أبقها غير موجودة بعد التراجع.
            if (!failedDb.delete()) throw IOException("Cannot remove failed database after rollback")
        }

        if (failedDb.exists() && !failedDb.delete()) {
            throw IOException("Old database restored but failed database cleanup failed")
        }
    }

    private fun isUnsafeEntryName(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("/") || name.startsWith("\\") || name.contains('\u0000')) {
            return true
        }
        return name.replace('\\', '/').split('/').any { it == ".." }
    }

    /** يعيد ملفاً مسطحاً داخل baseDir فقط، أو null إن كان الاسم خطراً. */
    private fun safeChild(baseDir: File, fileName: String): File? {
        if (fileName.isEmpty() || fileName != File(fileName).name) return null
        val base = baseDir.canonicalFile
        val target = File(base, fileName).canonicalFile
        return if (target.path.startsWith(base.path + File.separator)) target else null
    }

    private fun copyLimited(input: InputStream, dest: File, remaining: Long): Long {
        if (remaining <= 0) throw IOException("Backup too large")
        var written = 0L
        FileOutputStream(dest).use { out ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                written += n
                if (written > remaining) throw IOException("Backup too large")
                out.write(buffer, 0, n)
            }
        }
        return written
    }

    private fun hasSqliteHeader(file: File): Boolean = try {
        FileInputStream(file).use { fis ->
            val header = ByteArray(SQLITE_MAGIC.size)
            var read = 0
            while (read < header.size) {
                val n = fis.read(header, read, header.size - read)
                if (n < 0) break
                read += n
            }
            read == header.size && header.contentEquals(SQLITE_MAGIC)
        }
    } catch (e: Exception) {
        false
    }

    /** يفتح النسخة المؤقتة ويفحص السلامة والإصدار. */
    private fun isCompatibleDatabase(file: File): Boolean = try {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val intact = db.rawQuery("PRAGMA quick_check", null)
                .use { c -> c.moveToFirst() && c.getString(0) == "ok" }
            val version = db.version
            intact && version in MIN_SUPPORTED_DB_VERSION..AppDatabase.DB_VERSION
        }
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }

    // ───────────────────────── الحفظ في Downloads ─────────────────────────
    /**
     * يعيد Uri فقط بعد التأكد من أن الملف كُتب كاملاً (الحجم + SHA-256 بقراءة عكسية).
     * عند أي فشل يحذف الإدخال/الملف غير المكتمل ويرمي استثناء.
     */
    internal fun saveToDownloads(context: Context, file: File, fileName: String): Uri {
        val expectedLen = file.length()
        val expectedSha = sha256(file)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore insert failed")
            try {
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("openOutputStream returned null")
                out.use { o -> file.inputStream().use { it.copyTo(o) } }

                val readBack = resolver.openInputStream(uri)
                    ?: throw IOException("openInputStream returned null")
                val (len, sha) = readBack.use { digestStream(it) }
                if (len != expectedLen || !sha.contentEquals(expectedSha)) {
                    throw IOException("Saved backup does not match source")
                }

                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                if (resolver.update(uri, values, null, null) < 1) {
                    throw IOException("Could not publish MediaStore item")
                }
                uri
            } catch (e: Exception) {
                try { resolver.delete(uri, null, null) } catch (ignored: Exception) { }
                throw e
            }
        } else {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val destFile = publishToDirectory(file, downloadsDir, fileName, expectedLen, expectedSha)
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
        }
    }

    /**
     * Android < Q: النسخ إلى ملف مؤقت والتحقق من الحجم وSHA-256، ثم نقل النسخة السابقة
     * إلى اسم احتياطي مؤقت قبل نشر الملف الجديد. عند فشل النشر يحاول استعادة النسخة السابقة؛
     * إذا فشل التراجع، يُترك ملف .previous ولا يُحذف كي يبقى قابلاً للاسترداد.
     * (copy وrename قابلتان للحقن للاختبار فقط.)
     */
    fun publishToDirectory(
        file: File,
        downloadsDir: File,
        fileName: String,
        expectedLen: Long = file.length(),
        expectedSha: ByteArray = sha256(file),
        copy: (src: File, dest: File) -> Unit = { s, d -> s.copyTo(d, overwrite = true) },
        rename: (src: File, dest: File) -> Boolean = { s, d -> s.renameTo(d) }
    ): File {
        if (!downloadsDir.isDirectory && !downloadsDir.mkdirs() && !downloadsDir.isDirectory) {
            throw IOException("Cannot create downloads dir")
        }
        val destFile = File(downloadsDir, fileName)
        val tmp = File(downloadsDir, ".$fileName.${System.nanoTime()}.tmp")
        val old = File(downloadsDir, ".$fileName.${System.nanoTime()}.previous")
        if (tmp.exists() || old.exists()) throw IOException("Temporary publish path already exists")
        var oldMoved = false
        var newPublished = false
        try {
            copy(file, tmp)
            if (!tmp.isFile || tmp.length() != expectedLen || !sha256(tmp).contentEquals(expectedSha)) {
                throw IOException("Saved backup does not match source")
            }

            if (destFile.exists()) {
                if (!rename(destFile, old)) throw IOException("Cannot preserve previous backup")
                oldMoved = true
            }

            if (!rename(tmp, destFile)) throw IOException("Could not publish backup file")
            newPublished = true

            if (oldMoved && old.exists() && !old.delete()) {
                // لا نعلن النجاح مع بقاء ملف الاسترجاع؛ نتركه محفوظاً ولا نمسح النسخة الجديدة.
                throw IOException("New backup published but previous backup cleanup failed")
            }
            return destFile
        } catch (failure: Exception) {
            var recoveryFailure: Exception? = null
            if (!newPublished && oldMoved && old.exists()) {
                try {
                    if (destFile.exists() && !destFile.delete()) throw IOException("Cannot remove failed published file")
                    if (!rename(old, destFile)) throw IOException("Cannot restore previous backup")
                } catch (e: Exception) {
                    recoveryFailure = e
                }
            }
            if (recoveryFailure != null) {
                recoveryFailure.addSuppressed(failure)
                throw IOException("Publish failed and previous backup recovery failed; preserve .previous file", recoveryFailure)
            }
            throw failure
        } finally {
            if (tmp.exists()) tmp.delete()
            // لا تحذف old هنا: إذا فشلت إعادة النسخة السابقة فهو ملف الاسترداد الوحيد.
        }
    }

}
