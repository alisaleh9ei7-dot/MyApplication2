package com.example.myapplication.utils

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.myapplication.data.v9.db.DatabaseTriggersV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class BackupManagerV9Test {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "backup_manager_v9_test.db"
    private var database: PharmacyDatabaseV9? = null
    private var publishedCopy: File? = null

    @After
    fun tearDown() {
        database?.close()
        database = null
        publishedCopy?.delete()
        publishedCopy = null
        context.deleteDatabase(dbName)
    }

    @Test
    fun createBackupV9_publishesVerifiedArchiveContainingOnlyV9Database() = runBlocking {
        context.deleteDatabase(dbName)
        val db = Room.databaseBuilder(context, PharmacyDatabaseV9::class.java, dbName)
            .allowMainThreadQueries()
            .build()
            .also { database = it }
        DatabaseTriggersV9.ensureTriggers(db.openHelper.writableDatabase)
        val dbFile = context.getDatabasePath(dbName)

        val result = BackupManager.createBackupFromV9(
            appContext = context,
            db = db,
            dbFile = dbFile,
            publish = { zip, name ->
                val copy = File(context.cacheDir, "published_$name")
                zip.copyTo(copy, overwrite = true)
                publishedCopy = copy
                Uri.parse("content://backup-test/$name")
            }
        )

        assertNotNull(result)
        val archive = requireNotNull(publishedCopy)
        assertTrue(archive.isFile && archive.length() > 0L)
        ZipFile(archive).use { zip ->
            val entries = mutableListOf<java.util.zip.ZipEntry>()
            val iterator = zip.entries()
            while (iterator.hasMoreElements()) entries += iterator.nextElement()
            assertEquals(1, entries.size)
            assertEquals(PharmacyDatabaseV9.DATABASE_NAME, entries.single().name)
            assertTrue(entries.single().size > 0L)
        }
    }
}
