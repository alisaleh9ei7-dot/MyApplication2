package com.example.myapplication.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PharmacyPdfHeaderV9Test {
    @Test
    fun displayLinesTrimsValuesAndAddsLabels() {
        val header = PharmacyPdfHeaderV9(
            name = "  صيدلية الأمل  ",
            phone = "  0991234567 ",
            address = " دمشق "
        )

        assertEquals(
            listOf("صيدلية الأمل", "الهاتف: 0991234567", "العنوان: دمشق"),
            header.displayLines()
        )
    }

    @Test
    fun displayLinesOmitsEmptyValues() {
        val header = PharmacyPdfHeaderV9(name = " ", phone = "", address = "  ")

        assertEquals(emptyList<String>(), header.displayLines())
    }
}
