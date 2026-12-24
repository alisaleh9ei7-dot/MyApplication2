package com.example.myapplication.data.v9.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class CostProfitCalculatorV9Test {
    @Test
    fun separatesBasicProfitAndRealizedOfferEffect() {
        // 10 paid + 2 free: reference cost 1,200,000; actual cost 1,000,000.
        val result = CostProfitCalculatorV9.calculate(
            revenue = 1_440_000_000L,
            referenceCost = 1_200_000_000L,
            actualCost = 1_000_000_000L
        )

        assertEquals(240_000_000L, result.basicProfit)
        assertEquals(200_000_000L, result.offerEffect)
        assertEquals(440_000_000L, result.finalProfit)
        assertEquals(result.finalProfit, result.basicProfit + result.offerEffect)
    }

    @Test
    fun hasZeroOfferEffectWhenThereAreNoFreeGoods() {
        val result = CostProfitCalculatorV9.calculate(
            revenue = 120_000L,
            referenceCost = 100_000L,
            actualCost = 100_000L
        )

        assertEquals(20_000L, result.basicProfit)
        assertEquals(0L, result.offerEffect)
        assertEquals(20_000L, result.finalProfit)
    }

    @Test
    fun openingStockHasNoOfferEffectWhenReferenceEqualsActualCost() {
        val result = CostProfitCalculatorV9.calculate(
            revenue = 150_000L,
            referenceCost = 80_000L,
            actualCost = 80_000L
        )

        assertEquals(70_000L, result.basicProfit)
        assertEquals(0L, result.offerEffect)
        assertEquals(70_000L, result.finalProfit)
    }

    @Test
    fun supportsLossAndNegativeOfferEffectWithoutDoubleCounting() {
        val result = CostProfitCalculatorV9.calculate(
            revenue = 90_000L,
            referenceCost = 100_000L,
            actualCost = 110_000L
        )

        assertEquals(-10_000L, result.basicProfit)
        assertEquals(-10_000L, result.offerEffect)
        assertEquals(-20_000L, result.finalProfit)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeRevenue() {
        CostProfitCalculatorV9.calculate(-1L, 0L, 0L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeReferenceCost() {
        CostProfitCalculatorV9.calculate(0L, -1L, 0L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeActualCost() {
        CostProfitCalculatorV9.calculate(0L, 0L, -1L)
    }

    @Test(expected = ArithmeticException::class)
    fun rejectsResultsOutsideLongRange() {
        CostProfitCalculatorV9.calculate(Long.MAX_VALUE, 0L, Long.MAX_VALUE)
    }
}
