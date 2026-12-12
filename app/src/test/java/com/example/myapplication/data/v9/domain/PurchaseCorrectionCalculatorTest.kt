package com.example.myapplication.data.v9.domain
import org.junit.Ignore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

@Ignore("Later")
class PurchaseCorrectionCalculatorTest {

    @Test
    fun p1_correctsRemainingStockCostWhenThereAreNoSales() {
        val result = PurchaseCorrectionCalculator.calc(
            currentLineCost = 1_000_000L,
            currentQty = 100L,
            costRemaining = 1_000_000L,
            qtyRemaining = 100L,
            previousUnitCost = 10_000L,
            correctedPaidBoxes = 10L,
            correctedFreeBoxes = 0L,
            correctedUnitPurchasePrice = 110_000L,
            baseUnitsPerBox = 10L
        )

        assertEquals(11_000L, result.correctedUnitCost)
        assertEquals(100L, result.newQtyRemaining)
        assertEquals(0L, result.qtyDeltaBase)
        assertEquals(100_000L, result.lineSupplierAmountDelta)
        assertEquals(100_000L, result.remainingCostDelta)
        assertEquals(0L, result.soldCostAdjustment)
        assertEquals(0L, result.roundingDelta)
    }

    @Test
    fun p2_allocatesCorrectionBetweenSoldAndRemainingQuantities() {
        val result = PurchaseCorrectionCalculator.calc(
            currentLineCost = 1_000_000L,
            currentQty = 100L,
            costRemaining = 600_000L,
            qtyRemaining = 60L,
            previousUnitCost = 10_000L,
            correctedPaidBoxes = 10L,
            correctedFreeBoxes = 0L,
            correctedUnitPurchasePrice = 110_000L,
            baseUnitsPerBox = 10L
        )

        assertEquals(11_000L, result.correctedUnitCost)
        assertEquals(60L, result.newQtyRemaining)
        assertEquals(0L, result.qtyDeltaBase)
        assertEquals(100_000L, result.lineSupplierAmountDelta)
        assertEquals(60_000L, result.remainingCostDelta)
        assertEquals(40_000L, result.soldCostAdjustment)
        assertEquals(0L, result.roundingDelta)
    }

    @Test
    fun p3_decreasesCostForSoldAndRemainingQuantities() {
        val result = PurchaseCorrectionCalculator.calc(
            currentLineCost = 1_000_000L,
            currentQty = 100L,
            costRemaining = 600_000L,
            qtyRemaining = 60L,
            previousUnitCost = 10_000L,
            correctedPaidBoxes = 10L,
            correctedFreeBoxes = 0L,
            correctedUnitPurchasePrice = 90_000L,
            baseUnitsPerBox = 10L
        )

        assertEquals(9_000L, result.correctedUnitCost)
        assertEquals(60L, result.newQtyRemaining)
        assertEquals(0L, result.qtyDeltaBase)
        assertEquals(-100_000L, result.lineSupplierAmountDelta)
        assertEquals(-60_000L, result.remainingCostDelta)
        assertEquals(-40_000L, result.soldCostAdjustment)
        assertEquals(0L, result.roundingDelta)
    }

    @Test
    fun p6_noChangeProducesAllZeroDeltas() {
        val result = PurchaseCorrectionCalculator.calc(
            currentLineCost = 1_000_000L,
            currentQty = 100L,
            costRemaining = 1_000_000L,
            qtyRemaining = 100L,
            previousUnitCost = 10_000L,
            correctedPaidBoxes = 10L,
            correctedFreeBoxes = 0L,
            correctedUnitPurchasePrice = 100_000L,
            baseUnitsPerBox = 10L
        )

        assertEquals(10_000L, result.correctedUnitCost)
        assertEquals(100L, result.newQtyRemaining)
        assertEquals(0L, result.qtyDeltaBase)
        assertEquals(0L, result.lineSupplierAmountDelta)
        assertEquals(0L, result.remainingCostDelta)
        assertEquals(0L, result.soldCostAdjustment)
        assertEquals(0L, result.roundingDelta)
    }

    @Test
    fun acceptsRemainingCostGreaterThanSupplierLineTotalDueToUnitCostRounding() {
        // 150 × 6.667 = 1000.050 while the current supplier line total is 1000.000.
        val result = PurchaseCorrectionCalculator.calc(
            currentLineCost = 1_000_000L,
            currentQty = 150L,
            costRemaining = 1_000_050L,
            qtyRemaining = 150L,
            previousUnitCost = 6_667L,
            correctedPaidBoxes = 150L,
            correctedFreeBoxes = 0L,
            correctedUnitPurchasePrice = 6_667L,
            baseUnitsPerBox = 1L
        )

        assertEquals(6_667L, result.correctedUnitCost)
        assertEquals(150L, result.newQtyRemaining)
        assertEquals(0L, result.remainingCostDelta)
        assertEquals(0L, result.soldCostAdjustment)
        assertEquals(50L, result.lineSupplierAmountDelta)
        assertEquals(50L, result.roundingDelta)
    }

    @Test
    fun p7_rejectsCorrectedQuantityBelowNetSoldQuantity() {
        assertThrows(IllegalArgumentException::class.java) {
            PurchaseCorrectionCalculator.calc(
                currentLineCost = 1_000_000L,
                currentQty = 100L,
                costRemaining = 600_000L,
                qtyRemaining = 60L,
                previousUnitCost = 10_000L,
                correctedPaidBoxes = 3L,
                correctedFreeBoxes = 0L,
                correctedUnitPurchasePrice = 100_000L,
                baseUnitsPerBox = 10L
            )
        }
    }

    @Test
    fun rejectsCorrectedQuantityOverflow() {
        assertThrows(ArithmeticException::class.java) {
            PurchaseCorrectionCalculator.calc(
                currentLineCost = 0L,
                currentQty = 1L,
                costRemaining = 0L,
                qtyRemaining = 1L,
                previousUnitCost = 0L,
                correctedPaidBoxes = Long.MAX_VALUE,
                correctedFreeBoxes = 0L,
                correctedUnitPurchasePrice = 0L,
                baseUnitsPerBox = 2L
            )
        }
    }

    @Test
    fun rejectsRemainingCostMultiplicationOverflow() {
        assertThrows(ArithmeticException::class.java) {
            PurchaseCorrectionCalculator.calc(
                currentLineCost = Long.MAX_VALUE,
                currentQty = 1L,
                costRemaining = Long.MAX_VALUE,
                qtyRemaining = 1L,
                previousUnitCost = Long.MAX_VALUE,
                correctedPaidBoxes = 1L,
                correctedFreeBoxes = 1L,
                correctedUnitPurchasePrice = Long.MAX_VALUE,
                baseUnitsPerBox = 1L
            )
        }
    }
}
