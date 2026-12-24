package com.example.myapplication.utils

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Converts a local calendar date into the UTC-midnight date key used by Material DatePicker.
 * Expiry dates are date-only values, not timestamps within a day.
 */
object ExpiryDatePolicy {
    fun todayDateKey(
        nowMillis: Long = System.currentTimeMillis(),
        localTimeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val localDate = Calendar.getInstance(localTimeZone, Locale.US).apply {
            timeInMillis = nowMillis
        }

        return Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            clear()
            set(
                localDate.get(Calendar.YEAR),
                localDate.get(Calendar.MONTH),
                localDate.get(Calendar.DAY_OF_MONTH),
                0,
                0,
                0
            )
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    /** Converts Material DatePicker UTC-midnight milliseconds into the database date unit. */
    fun datePickerMillisToEpochDay(datePickerMillis: Long): Long =
        Math.floorDiv(datePickerMillis, MILLIS_PER_DAY)

    /** Converts the database date unit into the UTC-midnight milliseconds expected by DatePicker. */
    fun epochDayToDatePickerMillis(epochDay: Long): Long =
        Math.multiplyExact(epochDay, MILLIS_PER_DAY)

    private const val MILLIS_PER_DAY = 86_400_000L

    private val expiryDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM/uuuu", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)

    /** Formats a stored epoch-day expiry date as MM/YYYY for display and manual entry. */
    fun formatEpochDay(epochDay: Long): String =
        LocalDate.ofEpochDay(epochDay).format(expiryDateFormatter)

    /** Parses MM/YYYY and stores the final calendar day of that month as epoch-day. */
    fun parseExpiryDateToEpochDay(value: String): Long? =
        runCatching {
            val month = LocalDate.parse(
                "01/${value.trim()}",
                DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT)
                    .withResolverStyle(ResolverStyle.STRICT)
            )
            month.withDayOfMonth(month.lengthOfMonth()).toEpochDay()
        }.getOrNull()

    fun addDays(dateKey: Long, days: Int): Long {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply {
            timeInMillis = dateKey
            add(Calendar.DAY_OF_YEAR, days)
        }.timeInMillis
    }
}