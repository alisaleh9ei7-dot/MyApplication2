package com.example.myapplication.utils

import android.content.SharedPreferences

internal data class DailyBackupStatusSnapshot(
    val lastAttemptAt: Long,
    val lastSuccessAt: Long,
    val lastAttemptSucceeded: Boolean?
)

internal object DailyBackupStatus {
    const val PREFERENCES_NAME = "daily_backup_status"

    private const val KEY_LAST_ATTEMPT_AT = "last_attempt_at"
    private const val KEY_LAST_SUCCESS_AT = "last_success_at"
    private const val KEY_LAST_ATTEMPT_SUCCEEDED = "last_attempt_succeeded"

    fun read(preferences: SharedPreferences): DailyBackupStatusSnapshot =
        DailyBackupStatusSnapshot(
            lastAttemptAt = preferences.getLong(KEY_LAST_ATTEMPT_AT, 0L),
            lastSuccessAt = preferences.getLong(KEY_LAST_SUCCESS_AT, 0L),
            lastAttemptSucceeded = if (preferences.contains(KEY_LAST_ATTEMPT_SUCCEEDED)) {
                preferences.getBoolean(KEY_LAST_ATTEMPT_SUCCEEDED, false)
            } else {
                null
            }
        )

    fun recordSuccess(preferences: SharedPreferences, completedAt: Long = System.currentTimeMillis()) {
        preferences.edit()
            .putLong(KEY_LAST_ATTEMPT_AT, completedAt)
            .putLong(KEY_LAST_SUCCESS_AT, completedAt)
            .putBoolean(KEY_LAST_ATTEMPT_SUCCEEDED, true)
            .apply()
    }

    fun recordFailure(preferences: SharedPreferences, completedAt: Long = System.currentTimeMillis()) {
        preferences.edit()
            .putLong(KEY_LAST_ATTEMPT_AT, completedAt)
            .putBoolean(KEY_LAST_ATTEMPT_SUCCEEDED, false)
            .apply()
    }
}
