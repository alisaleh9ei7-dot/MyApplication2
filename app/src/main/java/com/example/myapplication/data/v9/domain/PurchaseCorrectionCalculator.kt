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

        require(currentLineCost >= 0L)
        require(currentQty > 0L)
        require(costRemaining in 0..currentLineCost)
        require(qtyRemaining in 0..currentQty)
        require(previousUnitCost >= 0L)
        require(correctedPaidBoxes >= 0L)
        require(correctedFreeBoxes >= 0L)
        require(correctedUnitPurchasePrice >= 0L)
        require(baseUnitsPerBox > 0L)

        val qCur = BigInteger.valueOf(currentQty)
        val lCur = BigInteger.valueOf(currentLineCost)
        val costRem = BigInteger.valueOf(costRemaining)
        val qtyRem = BigInteger.valueOf(qtyRemaining)

        val paidBoxes = BigInteger.valueOf(correctedPaidBoxes)
        val freeBoxes = BigInteger.valueOf(correctedFreeBoxes)
        val unitPrice = BigInteger.valueOf(correctedUnitPurchasePrice)
        val unitsPerBox = BigInteger.valueOf(baseUnitsPerBox)

        // صافي الكمية المباعة بعد الإلغاءات.
        val soldQty = qCur.subtract(qtyRem)

        // إجمالي الكمية وقيمة المورد بعد التصحيح.
        val q1 = paidBoxes
            .add(freeBoxes)
            .multiply(unitsPerBox)

        val l1 = paidBoxes.multiply(unitPrice)

        require(q1.signum() > 0) {
            "Corrected quantity must be positive"
        }

        require(q1 >= soldQty) {
            "Corrected quantity is less than net sold quantity"
        }

        // تكلفة الوحدة المصححة بوحدة Money.SCALE.
        val correctedUnitCost = roundHalfUp(l1, q1)

        // الكمية المتبقية بعد التصحيح.
        val newQtyRemaining = q1.subtract(soldQty)

        // تكلفة المخزون المتبقي وفق تكلفة الوحدة الجديدة.
        val newRemainingCost = newQtyRemaining
            .multiply(correctedUnitCost)

        val previousUnitCostValue =
            BigInteger.valueOf(previousUnitCost)

        // فرق تكلفة المخزون المتبقي.
        val remainingCostDelta =
            newRemainingCost.subtract(costRem)

        // تسوية صافي الجزء المباع في فترة التصحيح.
        val soldCostAdjustment = soldQty.multiply(
            correctedUnitCost.subtract(previousUnitCostValue)
        )

        // فرق ذمة المورد.
        val lineSupplierAmountDelta =
            l1.subtract(lCur)

        // فرق التقريب/المطابقة.
        val roundingDelta = lineSupplierAmountDelta
            .subtract(remainingCostDelta)
            .subtract(soldCostAdjustment)

        // فرق الكمية المستلمة.
        val qtyDeltaBase = q1.subtract(qCur)

        // تحقق من تطابق فرق الكمية.
        check(
            newQtyRemaining.subtract(qtyRem) == qtyDeltaBase
        ) {
            "Quantity delta invariant failed"
        }

        return PurchaseCorrectionCalculation(
            correctedUnitCost = correctedUnitCost.longValueExact(),
            newQtyRemaining = newQtyRemaining.longValueExact(),
            qtyDeltaBase = qtyDeltaBase.longValueExact(),
            lineSupplierAmountDelta =
                lineSupplierAmountDelta.longValueExact(),
            remainingCostDelta =
                remainingCostDelta.longValueExact(),
            soldCostAdjustment =
                soldCostAdjustment.longValueExact(),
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