package com.example.myapplication.ui.screens

import com.example.myapplication.data.v9.entity.SettingEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class CurrencyDisplayV9Test {
    @Test
    fun usesTrimmedSavedCurrencySymbol() {
        val settings = listOf(SettingEntity("currency_symbol", " USD ", null))

        assertEquals("USD", currencySymbolFromSettingsV9(settings))
    }

    @Test
    fun fallsBackWhenCurrencySymbolIsMissingOrBlank() {
        assertEquals("ل.س", currencySymbolFromSettingsV9(emptyList()))
        assertEquals(
            "ل.س",
            currencySymbolFromSettingsV9(listOf(SettingEntity("currency_symbol", "   ", null)))
        )
    }

    @Test
    fun formatsDisplayWithoutChangingStoredAmount() {
        assertEquals("12.345 USD", formatCurrencyV9(12345L, "USD"))
        assertEquals("12.345 ل.س", formatCurrencyV9(12345L, " "))
    }

    @Test
    fun appendsSymbolToPreformattedAggregate() {
        assertEquals("1234.5 EUR", appendCurrencySymbolV9("1234.5", " EUR "))
    }
}
