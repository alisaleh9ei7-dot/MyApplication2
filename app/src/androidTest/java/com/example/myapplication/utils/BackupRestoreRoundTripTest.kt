package com.example.myapplication.utils

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.local.AppDatabase
import com.example.myapplication.data.local.entity.SettingEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Backup ثم Restore عبر المسارين الحاليين دون أي تغيير.
 *
 * تحذير: هذا الاختبار يستخدم قاعدة التطبيق الحقيقية (my_pharmacy_db) ومجلد الوصفات الحقيقي
 * ويحذفهما، تماماً كما يفعل DatabaseMigrationTest الحالي. شغّله على جهاز/محاكي اختبار فقط.
 * كما يكتب ملف نسخة في Downloads ويحذفه في النهاية.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreRoundTripTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rxFile get() = File(PrescriptionStorage.dir(context), "rt_test_rx.bin")
    private var backupUri: Uri? = null

    @Before fun setUp() {
        AppDatabase.closeAndReset()
        context.deleteDatabase(AppDatabase.DB_NAME)
        rxFile.delete()
    }

    @After fun tearDown() {
        backupUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
        AppDatabase.closeAndReset()
        context.deleteDatabase(AppDatabase.DB_NAME)
        rxFile.delete()
    }

    @Test
    fun backupThenRestore_restoresDatabaseAndPrescriptionImages() = runBlocking {
        val rxBytes = ByteArray(4096) { (it % 251).toByte() }
        rxFile.writeBytes(rxBytes)
        val dao = AppDatabase.getDatabase(context).settingDao()
        dao.upsert(SettingEntity("rt_key", "before", "t"))

        val uri = BackupManager.createBackup(context)
        assertNotNull("createBackup failed", uri)
        backupUri = uri

        dao.upsert(SettingEntity("rt_key", "after", "t"))
        dao.upsert(SettingEntity("rt_extra", "x", "t"))
        rxFile.delete()

        assertTrue("restore failed", BackupManager.restoreBackup(context, uri!!))

        AppDatabase.closeAndReset()
        val settings = AppDatabase.getDatabase(context).settingDao().observeAll().first()
        assertEquals("before", settings.first { it.key == "rt_key" }.value)
        assertNull(settings.find { it.key == "rt_extra" })
        assertTrue("prescription image not restored", rxFile.exists())
        assertTrue(rxBytes.contentEquals(rxFile.readBytes()))
    }
}
