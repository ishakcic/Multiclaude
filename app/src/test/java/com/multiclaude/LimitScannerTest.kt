package com.multiclaude

import org.junit.Assert.assertTrue
import org.junit.Test

class LimitScannerTest {
    @Test fun parsesTurkishRelativeDuration() {
        val now = 1_700_000_000_000L
        val result = LimitScanner.parseLimitEpoch("Limit yenilenecek 2 saat 15 dakika sonra", now)
        assertTrue(result == now + (2 * 60 + 15) * 60_000L)
    }

    @Test fun parsesCompactDuration() {
        val now = 1_700_000_000_000L
        val result = LimitScanner.parseLimitEpoch("Try again in 2h 30m after reset", now)
        assertTrue(result == now + (2 * 60 + 30) * 60_000L)
    }

    @Test fun parsesClockAndMovesPastClockToTomorrow() {
        val now = java.util.Calendar.getInstance().apply {
            set(2026, 0, 1, 20, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val result = LimitScanner.parseLimitEpoch("Reset available at 07:40", now)
        assertTrue(result > now)
        val c = java.util.Calendar.getInstance().apply { timeInMillis = result }
        assertTrue(c.get(java.util.Calendar.HOUR_OF_DAY) == 7)
        assertTrue(c.get(java.util.Calendar.MINUTE) == 40)
    }

    @Test fun ignoresTextWithoutLimitKeyword() {
        assertTrue(LimitScanner.parseLimitEpoch("Tomorrow at 07:40", 1_700_000_000_000L) == 0L)
    }
}
