package com.example.myapplication.data.v9.domain

import java.math.BigInteger

/**
 * Allocates the remaining batch cost proportionally to an outgoing quantity.
 * The final outgoing quantity receives every remaining minor currency unit.
 */
object BatchCostAllocatorV9 {
    fun allocate(costRemaining: Long, qtyRemaining: Long, qtyOut: Long): Long? {
        if (costRemaining < 0L || qtyRemaining <= 0L ||
            qtyOut <= 0L || qtyOut > qtyRemaining
        ) return null
        if (qtyOut == qtyRemaining) return costRemaining
        return BigInteger.valueOf(costRemaining)
            .multiply(BigInteger.valueOf(qtyOut))
            .divide(BigInteger.valueOf(qtyRemaining))
            .longValueExact()
    }
}
