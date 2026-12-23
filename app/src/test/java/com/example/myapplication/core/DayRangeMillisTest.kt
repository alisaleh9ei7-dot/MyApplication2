package com.example.myapplication.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class DayRangeMillisTest {
    @Test
    fun springDstDayUsesTwentyThreeHours() {
        val now = Instant.parse("2026-03-29T12:00:00Z").toEpochMilli()
        val range = dayRangeContaining(now, TimeZone.getTimeZone("Europe/Amsterdam"))

        assertEquals(Instant.parse("2026-03-28T23:00:00Z").toEpochMilli(), range.startInclusive)
        assertEquals(Instant.parse("2026-03-29T22:00:00Z").toEpochMilli(), range.endExclusive)
        assertEquals(23L * 60L * 60L * 1000L, range.endExclusive - range.startInclusive)
    }

    @Test
    fun autumnDstDayUsesTwentyFiveHours() {
        val now = Instant.parse("2026-10-25T12:00:00Z").toEpochMilli()
        val range = dayRangeContaining(now, TimeZone.getTimeZone("Europe/Amsterdam"))

        assertEquals(Instant.parse("2026-10-24T22:00:00Z").toEpochMilli(), range.startInclusive)
        assertEquals(Instant.parse("2026-10-25T23:00:00Z").toEpochMilli(), range.endExclusive)
        assertEquals(25L * 60L * 60L * 1000L, range.endExclusive - range.startInclusive)
    }
}
