package com.example.myapplication.data.v9.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class SupplierBalanceCalculatorV9Test {
    @Test
    fun computesBalanceFromOpeningPurchasesCorrectionsAndPayments() {
        val result = SupplierBalanceCalculatorV9.calculate(
            openingAmounts = listOf(12_000L),
            confirmedPurchaseTotals = listOf(50_000L, 7_000L),
            confirmedCorrectionDeltas = listOf(-2_500L, 500L),
            activePaymentAmounts = listOf(40_000L, 20_000L)
        )

        assertEquals(12_000L, result.openingBalance)
        assertEquals(57_000L, result.confirmedPurchases)
        assertEquals(-2_000L, result.confirmedCorrections)
        assertEquals(60_000L, result.activePayments)
        assertEquals(7_000L, result.balance)
    }

    @Test
    fun overpaymentProducesNegativeSupplierBalance() {
        val result = SupplierBalanceCalculatorV9.calculate(
            openingAmounts = listOf(0L),
            confirmedPurchaseTotals = listOf(10_000L),
            confirmedCorrectionDeltas = emptyList(),
            activePaymentAmounts = listOf(12_500L)
        )
        assertEquals(-2_500L, result.balance)
    }

    @Test(expected = ArithmeticException::class)
    fun rejectsTotalBalanceOverflow() {
        SupplierBalanceCalculatorV9.calculate(
            openingAmounts = listOf(Long.MAX_VALUE),
            confirmedPurchaseTotals = listOf(1L),
            confirmedCorrectionDeltas = emptyList(),
            activePaymentAmounts = emptyList()
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativePaymentAmount() {
        SupplierBalanceCalculatorV9.calculate(
            openingAmounts = emptyList(),
            confirmedPurchaseTotals = emptyList(),
            confirmedCorrectionDeltas = emptyList(),
            activePaymentAmounts = listOf(-1L)
        )
    }
}
