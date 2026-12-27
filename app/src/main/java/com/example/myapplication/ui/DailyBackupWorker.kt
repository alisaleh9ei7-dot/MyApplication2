package com.example.myapplication.ui

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.myapplication.utils.BackupManager
import com.example.myapplication.utils.DailyBackupStatus
import kotlinx.coroutines.CancellationException

class DailyBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val statusPreferences = applicationContext.getSharedPreferences(
            DailyBackupStatus.PREFERENCES_NAME,
            Context.MODE_PRIVATE
        )
        return try {
            if (BackupManager.createBackupV9(applicationContext) != null) {
                DailyBackupStatus.recordSuccess(statusPreferences)
                Result.success()
            } else {
                DailyBackupStatus.recordFailure(statusPreferences)
                Result.retry()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DailyBackupStatus.recordFailure(statusPreferences)
            Result.retry()
        }
    }
}
