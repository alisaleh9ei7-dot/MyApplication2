package com.example.myapplication.utils

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DailyBackupStatusTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferences = context.getSharedPreferences(
        "daily_backup_status_test",
        Context.MODE_PRIVATE
    )

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun recordSuccessStoresAttemptAndLastSuccessfulBackupTimes() {
        DailyBackupStatus.recordSuccess(preferences, completedAt = 1_800_000_000_000L)

        val status = DailyBackupStatus.read(preferences)
        assertEquals(1_800_000_000_000L, status.lastAttemptAt)
        assertEquals(1_800_000_000_000L, status.lastSuccessAt)
        assertEquals(true, status.lastAttemptSucceeded)
    }

    @Test
    fun recordFailurePreservesPreviousSuccessfulBackupTime() {
        DailyBackupStatus.recordSuccess(preferences, completedAt = 1_800_000_000_000L)
        DailyBackupStatus.recordFailure(preferences, completedAt = 1_800_086_400_000L)

        val status = DailyBackupStatus.read(preferences)
        assertEquals(1_800_086_400_000L, status.lastAttemptAt)
        assertEquals(1_800_000_000_000L, status.lastSuccessAt)
        assertEquals(false, status.lastAttemptSucceeded)
    }

    @Test
    fun firstFailedAttemptDoesNotInventSuccessfulBackup() {
        DailyBackupStatus.recordFailure(preferences, completedAt = 1_800_000_000_000L)

        val status = DailyBackupStatus.read(preferences)
        assertEquals(1_800_000_000_000L, status.lastAttemptAt)
        assertEquals(0L, status.lastSuccessAt)
        assertFalse(status.lastAttemptSucceeded ?: true)
        assertTrue(status.lastSuccessAt == 0L)
    }

    @Test
    fun emptyPreferencesHaveNoRecordedAttemptOrResult() {
        val status = DailyBackupStatus.read(preferences)
        assertEquals(0L, status.lastAttemptAt)
        assertEquals(0L, status.lastSuccessAt)
        assertNull(status.lastAttemptSucceeded)
    }
}
