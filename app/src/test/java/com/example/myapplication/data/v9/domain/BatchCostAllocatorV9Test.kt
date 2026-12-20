package com.example.myapplication.data.v9.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatchCostAllocatorV9Test {
    @Test
    fun allocatesProportionallyUsingFloor() {
        assertEquals(333L, BatchCostAllocatorV9.allocate(1_000L, 3L, 1L) ?: -1L)
        assertEquals(333L, BatchCostAllocatorV9.allocate(667L, 2L, 1L) ?: -1L)
    }

    @Test
    fun finalQuantityReceivesAllRemainingCost() {
        assertEquals(334L, BatchCostAllocatorV9.allocate(334L, 1L, 1L) ?: -1L)
        assertEquals(1_000L, BatchCostAllocatorV9.allocate(1_000L, 3L, 3L) ?: -1L)
    }

    @Test
    fun rejectsInvalidBalancesAndQuantities() {
        assertNull(BatchCostAllocatorV9.allocate(-1L, 3L, 1L))
        assertNull(BatchCostAllocatorV9.allocate(1L, 0L, 1L))
        assertNull(BatchCostAllocatorV9.allocate(1L, 3L, 0L))
        assertNull(BatchCostAllocatorV9.allocate(1L, 3L, 4L))
    }
}
