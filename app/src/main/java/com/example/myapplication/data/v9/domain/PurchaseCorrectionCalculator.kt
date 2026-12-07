package com.example.myapplication.data.v9.domain

import java.math.BigInteger

data class PurchaseCorrectionCalculation(
    val correctedUnitCost: Long,
    val newQtyRemaining: Long,
    val qtyDeltaBase: Long,
    val lineSupplierAmountDelta: Long,
    val remainingCostDelta: Long,
    val soldCostAdjustment: Long,
    val roundingDelta: Long
)

object PurchaseCorrectionCalculator {

    fun calc(
        currentLineCost: Long,
        currentQty: Long,
        costRemaining: Long,
        qtyRemaining: Long,
        previousUnitCost: Long,
        correctedPaidBoxes: Long,
        correctedFreeBoxes: Long,
        correctedUnitPurchasePrice: Long,
        baseUnitsPerBox: Long
    ): PurchaseCorrectionCalculation {

        require(currentLineCost >= 0L) { "Current line cost must be non-negative" }
        require(currentQty > 0L) { "Current quantity must be positive" }
        // Cost remaining can exceed the supplier line total because unitCost is rounded
        // to Money.SCALE and the rounding difference is tracked separately.
        require(costRemaining >= 0L) { "Remaining cost must be non-negative" }
        require(qtyRemaining in 0..currentQty) { "Remaining quantity is out of range" }
        require(previousUnitCost >= 0L) { "Previous unit cost must be non-negative" }
        require(correctedPaidBoxes >= 0L) { "Paid boxes must be non-negative" }
        require(correctedFreeBoxes >= 0L) { "Free boxes must be non-negative" }
        require(correctedUnitPurchasePrice >= 0L) { "Purchase price must be non-negative" }
        require(baseUnitsPerBox > 0L) { "Base units per box must be positive" }

        val qCur = BigInteger.valueOf(currentQty)
        val lCur = BigInteger.valueOf(currentLineCost)
        val costRem = BigInteger.valueOf(costRemaining)
        val qtyRem = BigInteger.valueOf(qtyRemaining)
        val previousUnitCostValue = BigInteger.valueOf(previousUnitCost)

        // The current batch balance must agree with its fixed unit cost.
        // Use BigInteger for the multiplication so the validation itself cannot overflow.
        require(
            qtyRem.multiply(previousUnitCostValue) == costRem
        ) {
            "Remaining cost does not match remaining quantity × previous unit cost"
        }

        val paidBoxes = BigInteger.valueOf(correctedPaidBoxes)
        val freeBoxes = BigInteger.valueOf(correctedFreeBoxes)
        val unitPrice = BigInteger.valueOf(correctedUnitPurchasePrice)
        val unitsPerBox = BigInteger.valueOf(baseUnitsPerBox)

        // Net sold quantity after sales cancellations.
        val soldQty = qCur.subtract(qtyRem)

        // Corrected received quantity and supplier line total.
        val q1 = paidBoxes.add(freeBoxes).multiply(unitsPerBox)
        val l1 = paidBoxes.multiply(unitPrice)

        require(q1.signum() > 0) { "Corrected quantity must be positive" }
        require(q1 >= soldQty) { "Corrected quantity is less than net sold quantity" }

        // These are stored Long values in the correction line; reject overflow now.
        q1.longValueExact()
        l1.longValueExact()

        // Corrected unit cost in Money.SCALE=1000 using integer HALF_UP.
        val correctedUnitCost = roundHalfUp(l1, q1)

        val newQtyRemaining = q1.subtract(soldQty)
        val newRemainingCost = newQtyRemaining.multiply(correctedUnitCost)
        // The resulting batch cost is persisted as Long independently of its delta.
        newRemainingCost.longValueExact()

        val remainingCostDelta = newRemainingCost.subtract(costRem)
        val soldCostAdjustment = soldQty.multiply(
            correctedUnitCost.subtract(previousUnitCostValue)
        )
        val lineSupplierAmountDelta = l1.subtract(lCur)
        val roundingDelta = lineSupplierAmountDelta
            .subtract(remainingCostDelta)
            .subtract(soldCostAdjustment)
        val qtyDeltaBase = q1.subtract(qCur)

        check(newQtyRemaining.subtract(qtyRem) == qtyDeltaBase) {
            "Quantity delta invariant failed"
        }

        return PurchaseCorrectionCalculation(
            correctedUnitCost = correctedUnitCost.longValueExact(),
            newQtyRemaining = newQtyRemaining.longValueExact(),
            qtyDeltaBase = qtyDeltaBase.longValueExact(),
            lineSupplierAmountDelta = lineSupplierAmountDelta.longValueExact(),
            remainingCostDelta = remainingCostDelta.longValueExact(),
            soldCostAdjustment = soldCostAdjustment.longValueExact(),
            roundingDelta = roundingDelta.longValueExact()
        )
    }

    private fun roundHalfUp(
        numerator: BigInteger,
        denominator: BigInteger
    ): BigInteger {
        require(numerator.signum() >= 0)
        require(denominator.signum() > 0)

        return numerator.shiftLeft(1)
            .add(denominator)
            .divide(denominator.shiftLeft(1))
    }
}
