package com.ray.flowmeter.familysync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class DateWindowBuilderTest {

    @Test
    fun `rolling seven day dates always use ASCII digits even under Arabic Egypt locale`() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val cairoZone = DateWindowBuilder.resolveZoneId("Africa/Cairo")
            val nowMs = LocalDate.of(2026, 11, 26)
                .atTime(20, 30)
                .atZone(cairoZone)
                .toInstant()
                .toEpochMilli()

            val windows = DateWindowBuilder.buildRollingSevenDays(nowMs = nowMs, zoneId = cairoZone)
            assertEquals(7, windows.size)
            assertEquals(
                listOf(
                    "2026-11-26",
                    "2026-11-25",
                    "2026-11-24",
                    "2026-11-23",
                    "2026-11-22",
                    "2026-11-21",
                    "2026-11-20",
                ),
                windows.map { it.dateIso },
            )
            windows.forEach { window ->
                assertTrue(window.dateIso.all { it in '0'..'9' || it == '-' })
                assertTrue(window.endMs > window.startMs)
            }
            assertEquals(nowMs, windows.first().endMs)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `egypt DST spring forward 23-hour and fall back 25-hour days have exact calendar boundaries`() {
        val cairoZone = ZoneId.of("Africa/Cairo")

        // Verify spring-forward (April 2026 -> 23h day)
        val springAnchor = LocalDate.of(2026, 4, 26).atTime(12, 0).atZone(cairoZone)
        val springWindows = DateWindowBuilder.buildRollingSevenDays(
            nowMs = springAnchor.toInstant().toEpochMilli(),
            zoneId = cairoZone,
        )
        val springTransitionDay = springWindows.first { it.dateIso == "2026-04-24" }
        val springHours = Duration.between(
            Instant.ofEpochMilli(springTransitionDay.startMs),
            Instant.ofEpochMilli(springTransitionDay.endMs),
        ).toHours()
        assertEquals(23L, springHours)

        // Verify fall-back (October 2026 -> 25h day)
        val fallAnchor = LocalDate.of(2026, 11, 1).atTime(12, 0).atZone(cairoZone)
        val fallWindows = DateWindowBuilder.buildRollingSevenDays(
            nowMs = fallAnchor.toInstant().toEpochMilli(),
            zoneId = cairoZone,
        )
        val fallTransitionDay = fallWindows.first { it.dateIso == "2026-10-29" }
        val fallHours = Duration.between(
            Instant.ofEpochMilli(fallTransitionDay.startMs),
            Instant.ofEpochMilli(fallTransitionDay.endMs),
        ).toHours()
        assertEquals(25L, fallHours)
    }
}
