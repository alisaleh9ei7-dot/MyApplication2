package com.example.myapplication.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبار وحدة (JVM) لتفسير نتيجة PRAGMA wal_checkpoint. */
class BackupCheckpointTest {

    @Test fun truncateSuccess_isComplete() =
        assertTrue(BackupManager.isCheckpointComplete(intArrayOf(0, 0, 0)))

    @Test fun nonWalDatabase_isComplete() =
        assertTrue(BackupManager.isCheckpointComplete(intArrayOf(0, -1, -1)))

    @Test fun busyBlocked_isNotComplete() =
        assertFalse(BackupManager.isCheckpointComplete(intArrayOf(1, 103, 102)))

    @Test fun busyEvenWhenCountsMatch_isNotComplete() =
        assertFalse(BackupManager.isCheckpointComplete(intArrayOf(1, 5, 5)))

    @Test fun framesNotAllMovedBack_isNotComplete() =
        assertFalse(BackupManager.isCheckpointComplete(intArrayOf(0, 5, 3)))

    @Test fun noResultRow_isNotComplete() =
        assertFalse(BackupManager.isCheckpointComplete(null))

    @Test fun tooFewColumns_isNotComplete() =
        assertFalse(BackupManager.isCheckpointComplete(intArrayOf(0, 0)))
}
