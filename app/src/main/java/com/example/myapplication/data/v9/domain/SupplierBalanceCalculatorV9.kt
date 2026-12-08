package com.example.myapplication.data.v9.domain

import java.math.BigInteger

data class SupplierBalanceV9(
    /** Positive means pharmacy owes supplier; negative means supplier credit for pharmacy. */
    val openingBalance: Long,
    val confirmedPurchases: Long,
    val confirmedCorrections: Long,
    val activePayments: Long,
    val balance: Long
)

object SupplierBalanceCalculatorV9 {
    fun calculate(
        openingAmounts: List<Long>,
        confirmedPurchaseTotals: List<Long>,
        confirmedCorrectionDeltas: List<Long>,
        activePaymentAmounts: List<Long>
    ): SupplierBalanceV9 {
        require(confirmedPurchaseTotals.all { it >= 0L }) {
            "Confirmed purchase totals must be non-negative"
        }
        require(activePaymentAmounts.all { it >= 0L }) {
            "Payment amounts must be non-negative"
        }

        val opening = sum(openingAmounts)
        val purchases = sum(confirmedPurchaseTotals)
        val corrections = sum(confirmedCorrectionDeltas)
        val payments = sum(activePaymentAmounts)
        val balance = opening.add(purchases).add(corrections).subtract(payments)

        return SupplierBalanceV9(
            openingBalance = opening.longValueExact(),
            confirmedPurchases = purchases.longValueExact(),
            confirmedCorrections = corrections.longValueExact(),
            activePayments = payments.longValueExact(),
            balance = balance.longValueExact()
        )
    }

    private fun sum(values: List<Long>): BigInteger =
        values.fold(BigInteger.ZERO) { acc, value -> acc.add(BigInteger.valueOf(value)) }
}
