package com.example.myapplication.data.v9.db

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Durable, file-based recovery journal for V9 restore only.
 *
 * When an original database exists, it remains in .bak until the new database is
 * committed or the original is restored and verified. If no database existed before
 * restore, the journal records that fact; an interrupted, unverified install enters safe mode.
 */
internal object V9RestoreJournal {
    private const val JOURNAL_CONTENT = "PHARMACY_V9_RESTORE_1\n"
    private const val JOURNAL_MISSING_DATABASE_CONTENT = "PHARMACY_V9_RESTORE_1\nold=missing\n"
    private const val COMMITTED_CONTENT = "PHARMACY_V9_COMMITTED_1\n"
    private const val ROLLED_BACK_CONTENT = "PHARMACY_V9_ROLLED_BACK_1\n"

    private fun journal(db: File) = File(db.path + ".restore_journal")
    private fun committed(db: File) = File(db.path + ".restore_committed")
    private fun rolledBack(db: File) = File(db.path + ".restore_rolled_back")
    private fun backup(db: File) = File(db.path + ".bak")
    private fun failed(db: File) = File(db.path + ".restore_failed")
    private fun wal(db: File) = File(db.path + "-wal")
    private fun shm(db: File) = File(db.path + "-shm")
    private fun journalTemp(db: File) = File(db.path + ".restore_journal.tmp")
    private fun recoveryTemp(db: File) = File(db.path + ".restore_recovery.tmp")

    fun begin(dbFile: File) {
        if (dbFile.exists() && !dbFile.isFile) throw IOException("V9 database path is not a regular file")
        val artifacts = listOf(
            journal(dbFile), committed(dbFile), rolledBack(dbFile), backup(dbFile),
            failed(dbFile), journalTemp(dbFile), recoveryTemp(dbFile),
            File(dbFile.path + ".restore_committed.tmp"),
            File(dbFile.path + ".restore_rolled_back.tmp")
        )
        if (artifacts.any { it.exists() }) {
            throw IOException("Unresolved V9 restore artifacts; preserve all recovery files")
        }
        val content = if (dbFile.isFile) JOURNAL_CONTENT else JOURNAL_MISSING_DATABASE_CONTENT
        writeNewAtomically(journal(dbFile), journalTemp(dbFile), content)
    }

    fun markCommitted(dbFile: File) {
        if (journal(dbFile).readTextOrNull() !in setOf(JOURNAL_CONTENT, JOURNAL_MISSING_DATABASE_CONTENT)) {
            throw IOException("V9 restore journal is missing or invalid")
        }
        if (rolledBack(dbFile).exists()) throw IOException("V9 restore is already marked rolled back")
        syncFile(dbFile)
        writeNewAtomically(committed(dbFile), File(dbFile.path + ".restore_committed.tmp"), COMMITTED_CONTENT)
    }

    /** Called only after the new database passed all restore verification. Cleanup failure is recoverable. */
    fun finishCommitted(dbFile: File) {
        if (committed(dbFile).readTextOrNull() != COMMITTED_CONTENT) {
            throw IOException("V9 restore is not durably committed")
        }
        cleanup(dbFile)
    }

    /**
     * Run before Room opens V9. The verifier must perform direct-SQLite preflight and
     * DatabaseVerifierV9 checks; it must not open Room.
     */
    fun recover(dbFile: File, verify: (File) -> Boolean) {
        val journalFile = journal(dbFile)
        val commitFile = committed(dbFile)
        val rollbackFile = rolledBack(dbFile)
        val backupFile = backup(dbFile)

        if (commitFile.exists() && rollbackFile.exists()) {
            throw safeMode("both committed and rolled-back V9 restore markers exist")
        }
        if (commitFile.exists() && commitFile.readTextOrNull() != COMMITTED_CONTENT) {
            throw safeMode("V9 commit marker is malformed")
        }
        if (rollbackFile.exists() && rollbackFile.readTextOrNull() != ROLLED_BACK_CONTENT) {
            throw safeMode("V9 rollback marker is malformed")
        }
        if (failed(dbFile).exists()) {
            throw safeMode("legacy failed-restore file exists; preserve it")
        }

        if (!journalFile.exists()) {
            if (commitFile.exists() || rollbackFile.exists()) {
                if (rollbackFile.exists() && !dbFile.exists()) {
                    cleanup(dbFile)
                    return
                }
                if (!dbFile.isFile || !verify(dbFile)) {
                    if (backupFile.isFile && verify(backupFile)) {
                        rollbackToBackup(dbFile, verify)
                        return
                    }
                    throw safeMode("terminal V9 restore marker exists but no verified database is available")
                }
                cleanup(dbFile)
                return
            }

            if (backupFile.exists() || recoveryTemp(dbFile).exists()) {
                throw safeMode("V9 recovery files exist without a journal; preserve them")
            }
            val incompleteTemps = listOf(
                journalTemp(dbFile),
                File(dbFile.path + ".restore_committed.tmp"),
                File(dbFile.path + ".restore_rolled_back.tmp")
            ).filter { it.exists() }
            if (incompleteTemps.isNotEmpty()) {
                val onlyMissingDatabaseJournal = incompleteTemps.size == 1 &&
                    incompleteTemps.single() == journalTemp(dbFile) &&
                    journalTemp(dbFile).readTextOrNull() == JOURNAL_MISSING_DATABASE_CONTENT &&
                    !dbFile.exists()
                if (!onlyMissingDatabaseJournal && (!dbFile.isFile || !verify(dbFile))) {
                    throw safeMode("incomplete V9 journal artifacts exist and the previous database state is not verified")
                }
                for (temp in incompleteTemps) {
                    if (!temp.delete()) throw safeMode("could not clear incomplete V9 journal artifact: ${temp.name}")
                }
            }
            return
        }

        val journalContent = journalFile.readTextOrNull()
        if (journalContent !in setOf(JOURNAL_CONTENT, JOURNAL_MISSING_DATABASE_CONTENT)) {
            throw safeMode("V9 restore journal is malformed")
        }
        val previousDatabaseWasMissing = journalContent == JOURNAL_MISSING_DATABASE_CONTENT
        if (previousDatabaseWasMissing && backupFile.exists()) {
            throw safeMode("V9 restore journal says the previous database was missing but a backup file exists")
        }

        when {
            commitFile.exists() -> {
                if (dbFile.isFile && verify(dbFile)) {
                    cleanup(dbFile)
                } else if (backupFile.isFile && verify(backupFile)) {
                    if (!commitFile.delete()) throw safeMode("could not reset invalid commit marker")
                    rollbackToBackup(dbFile, verify)
                } else {
                    throw safeMode("committed V9 restore and previous database are both unverified")
                }
            }

            rollbackFile.exists() -> {
                if (previousDatabaseWasMissing && !dbFile.exists()) {
                    cleanup(dbFile)
                } else if (dbFile.isFile && verify(dbFile)) {
                    cleanup(dbFile)
                } else if (backupFile.isFile && verify(backupFile)) {
                    if (!rollbackFile.delete()) throw safeMode("could not reset rollback marker")
                    rollbackToBackup(dbFile, verify)
                } else {
                    throw safeMode("rolled-back V9 database is not verified and backup is unavailable")
                }
            }

            backupFile.exists() -> rollbackToBackup(dbFile, verify)

            previousDatabaseWasMissing -> rollbackToMissing(dbFile)

            dbFile.isFile && verify(dbFile) -> cleanup(dbFile) // crash before the old file was moved

            else -> throw safeMode("interrupted V9 restore has no verified live database or backup")
        }
    }

    private fun rollbackToMissing(dbFile: File) {
        if (dbFile.exists() && !dbFile.delete()) {
            throw safeMode("could not remove uncommitted V9 database when no previous database existed")
        }
        if (wal(dbFile).exists() && !wal(dbFile).delete()) {
            throw safeMode("could not remove V9 WAL while restoring the missing-database state")
        }
        if (shm(dbFile).exists() && !shm(dbFile).delete()) {
            throw safeMode("could not remove V9 SHM while restoring the missing-database state")
        }
        val rollbackTemp = File(dbFile.path + ".restore_rolled_back.tmp")
        if (rollbackTemp.exists() && !rollbackTemp.delete()) {
            throw safeMode("could not clear incomplete V9 rollback marker")
        }
        writeNewAtomically(rolledBack(dbFile), rollbackTemp, ROLLED_BACK_CONTENT)
        cleanup(dbFile)
    }

    private fun rollbackToBackup(dbFile: File, verify: (File) -> Boolean) {
        val backupFile = backup(dbFile)
        if (!backupFile.isFile || !verify(backupFile)) {
            throw safeMode("V9 restore backup is missing or failed verification")
        }

        val temp = recoveryTemp(dbFile)
        if (temp.exists() && !verify(temp)) {
            if (!temp.delete()) throw safeMode("could not remove incomplete V9 recovery copy")
        }
        if (!temp.exists()) {
            try {
                backupFile.copyTo(temp, overwrite = false)
            } catch (failure: Exception) {
                throw safeMode("could not prepare V9 recovery copy", failure)
            }
        }
        if (!verify(temp)) throw safeMode("prepared V9 recovery copy failed verification")

        if (wal(dbFile).exists() && !wal(dbFile).delete()) {
            throw safeMode("could not remove stale V9 WAL during recovery")
        }
        if (shm(dbFile).exists() && !shm(dbFile).delete()) {
            throw safeMode("could not remove stale V9 SHM during recovery")
        }

        // Android's filesystem rename is atomic. If replacement is refused, delete the
        // uncommitted live file; .bak and the verified recovery temp remain available.
        if (!temp.renameTo(dbFile)) {
            if (dbFile.exists() && !dbFile.delete()) {
                throw safeMode("could not replace interrupted V9 database")
            }
            if (!temp.renameTo(dbFile)) throw safeMode("could not install verified V9 recovery copy")
        }
        if (!verify(dbFile)) {
            throw safeMode("restored previous V9 database failed post-copy verification")
        }
        syncFile(dbFile)

        if (committed(dbFile).exists() && !committed(dbFile).delete()) {
            throw safeMode("could not clear stale V9 commit marker after rollback")
        }
        if (rolledBack(dbFile).exists() && !rolledBack(dbFile).delete()) {
            throw safeMode("could not reset V9 rollback marker")
        }
        val rollbackTemp = File(dbFile.path + ".restore_rolled_back.tmp")
        if (rollbackTemp.exists() && !rollbackTemp.delete()) {
            throw safeMode("could not clear incomplete V9 rollback marker")
        }
        writeNewAtomically(rolledBack(dbFile), rollbackTemp, ROLLED_BACK_CONTENT)
        cleanup(dbFile)
    }

    /** Terminal marker is durable before any recovery source is deleted. */
    private fun cleanup(dbFile: File) {
        val files = listOf(
            backup(dbFile),
            recoveryTemp(dbFile),
            journalTemp(dbFile),
            File(dbFile.path + ".restore_committed.tmp"),
            File(dbFile.path + ".restore_rolled_back.tmp")
        )
        for (file in files) {
            if (file.exists() && !file.delete()) throw safeMode("could not clean V9 restore artifact: ${file.name}")
        }

        if (journal(dbFile).exists() && !journal(dbFile).delete()) {
            throw safeMode("could not clear V9 restore journal")
        }
        // If the process stops here, the orphan terminal marker is verified on next startup.
        if (committed(dbFile).exists() && !committed(dbFile).delete()) {
            throw safeMode("could not clear V9 commit marker")
        }
        if (rolledBack(dbFile).exists() && !rolledBack(dbFile).delete()) {
            throw safeMode("could not clear V9 rollback marker")
        }
    }

    private fun syncFile(file: File) {
        try {
            RandomAccessFile(file, "rw").use { it.fd.sync() }
        } catch (failure: Exception) {
            throw safeMode("could not sync V9 database file: ${file.name}", failure)
        }
    }

    private fun writeNewAtomically(target: File, temp: File, content: String) {
        if (target.exists() || temp.exists()) throw IOException("V9 restore journal path already exists")
        try {
            FileOutputStream(temp).use { output ->
                output.write(content.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("Could not atomically publish V9 restore journal")
        } catch (failure: Exception) {
            // Keep any surviving temporary file as evidence; startup verifies the live DB before clearing it.
            throw failure
        }
    }

    private fun File.readTextOrNull(): String? = try {
        if (isFile) readText(Charsets.UTF_8) else null
    } catch (_: Exception) {
        null
    }

    private fun safeMode(message: String, cause: Throwable? = null): IllegalStateException =
        IllegalStateException("E_SAFE_MODE: $message", cause)
}
