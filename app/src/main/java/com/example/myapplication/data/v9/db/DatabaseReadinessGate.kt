package com.example.myapplication.data.v9.db

import androidx.room.withTransaction

enum class DatabaseReadinessStateV9 {
    NOT_READY,
    READY,
    SAFE_MODE
}

class SafeModeException internal constructor(
    val reason: String,
    cause: Throwable? = null
) : IllegalStateException("E_SAFE_MODE: $reason", cause) {
    val code: String = "E_SAFE_MODE"
}

object DatabaseReadinessGate {
    @Volatile
    private var currentState = DatabaseReadinessStateV9.NOT_READY

    @Volatile
    private var currentReason: String? = null

    val state: DatabaseReadinessStateV9
        get() = currentState

    val isReady: Boolean
        get() = currentState == DatabaseReadinessStateV9.READY

    val isSafeMode: Boolean
        get() = currentState == DatabaseReadinessStateV9.SAFE_MODE

    val reason: String?
        get() = currentReason

    @Synchronized
    internal fun beginStartup() {
        currentReason = null
        currentState = DatabaseReadinessStateV9.NOT_READY
    }

    @Synchronized
    internal fun markReady() {
        currentReason = null
        currentState = DatabaseReadinessStateV9.READY
    }

    @Synchronized
    internal fun markNotReady() {
        currentReason = null
        currentState = DatabaseReadinessStateV9.NOT_READY
    }

    @Synchronized
    internal fun enterSafeMode(reason: String) {
        if (currentState != DatabaseReadinessStateV9.SAFE_MODE) {
            currentReason = reason.ifBlank { "V9 database is unavailable" }
        }
        currentState = DatabaseReadinessStateV9.SAFE_MODE
    }

    internal fun requireReady() {
        if (!isReady) {
            val detail = currentReason ?: when (currentState) {
                DatabaseReadinessStateV9.NOT_READY ->
                    "V9 database has not completed protected startup"
                DatabaseReadinessStateV9.SAFE_MODE ->
                    "V9 database is in safe mode"
                DatabaseReadinessStateV9.READY -> return
            }
            throw SafeModeException(detail)
        }
    }

    internal fun markReadyForTests() = markReady()

    internal fun resetForTests() = markNotReady()
}

internal suspend fun <T> PharmacyDatabaseV9.withReadyTransaction(
    block: suspend () -> T
): T {
    DatabaseReadinessGate.requireReady()
    return withTransaction {
        DatabaseReadinessGate.requireReady()
        block()
    }
}
