package com.example.myapplication.ui

import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.myapplication.utils.BackupManager

class DailyBackupWorker(
    appContext: android.content.Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return try {
            if (BackupManager.createBackupV9(applicationContext) != null) {
                Result.success()
            } else {
                Result.retry()
            }
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
