package com.example.myapplication.data.v9.domain

import java.math.BigInteger

data class CostProfitBreakdownV9(
    val basicProfit: Long,
    val offerEffect: Long,
    val finalProfit: Long
)

/**
 * Splits profit into the reference-price component and the realized free-goods effect.
 * All inputs and outputs use the app's scaled Long money representation.
 *
 * For opening stock, pass the same amount as referenceCost and actualCost so offerEffect is zero.
 */
object CostProfitCalculatorV9 {
    fun calculate(
        revenue: Long,
        referenceCost: Long,
        actualCost: Long
    ): CostProfitBreakdownV9 {
        require(revenue >= 0L) { "Revenue must be non-negative" }
        require(referenceCost >= 0L) { "Reference cost must be non-negative" }
        require(actualCost >= 0L) { "Actual cost must be non-negative" }

        val revenueValue = BigInteger.valueOf(revenue)
        val referenceValue = BigInteger.valueOf(referenceCost)
        val actualValue = BigInteger.valueOf(actualCost)

        val basicProfit = revenueValue.subtract(referenceValue)
        val offerEffect = referenceValue.subtract(actualValue)
        val finalProfit = revenueValue.subtract(actualValue)

        check(basicProfit.add(offerEffect) == finalProfit) {
            "Profit breakdown invariant failed"
        }

        return CostProfitBreakdownV9(
            basicProfit = basicProfit.longValueExact(),
            offerEffect = offerEffect.longValueExact(),
            finalProfit = finalProfit.longValueExact()
        )
    }
}
