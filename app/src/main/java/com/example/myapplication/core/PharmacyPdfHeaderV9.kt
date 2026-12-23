package com.example.myapplication.core

/**
 * Optional pharmacy identity displayed at the top of generated PDF documents.
 * Empty fields are omitted so PDFs never show placeholder values.
 */
data class PharmacyPdfHeaderV9(
    val name: String = "",
    val phone: String = "",
    val address: String = ""
) {
    fun displayLines(): List<String> = buildList {
        name.trim().takeIf { it.isNotEmpty() }?.let(::add)
        phone.trim().takeIf { it.isNotEmpty() }?.let { add("الهاتف: $it") }
        address.trim().takeIf { it.isNotEmpty() }?.let { add("العنوان: $it") }
    }
}
