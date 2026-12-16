package com.lavish.admob

import com.lavish.admob.model.AccountSummary
import com.lavish.admob.model.TimeRange
import com.lavish.admob.ui.screens.computeEstimatedEarningsPace
import com.lavish.admob.ui.screens.isDaytimeHour
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EstimatedEarningsPaceTest {

    private fun sampleSummary(
        todayRevenue: Double,
        periodDays: Int = 1
    ) = AccountSummary(
        todayRevenue = todayRevenue,
        yesterdayRevenue = 10.0,
        deltaAmount = 0.0,
        deltaPercentage = 0.0,
        dailyGoal = 20.0,
        periodGoal = 20.0 * periodDays,
        periodDays = periodDays,
        dailyGoalProgress = 0.5f,
        ecpm = 5.0,
        impressions = 1000,
        fillRate = 95.0,
        lastSyncTime = "Live"
    )

    @Test
    fun todayRange_projectsFromTodaysOwnPace() {
        // 12:00 PM in account TZ -> dayProgress = 0.5 -> $8.00 becomes $16.00 est today ($0.667/hr)
        val now = LocalDateTime(2026, 12, 16, 12, 0, 0)
        val pace = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 8.0),
            selectedRange = TimeRange.TODAY,
            accountNow = now
        )

        assertTrue(pace.isEstimated)
        assertEquals("Est. Today", pace.primaryLabel)
        assertEquals(16.0, pace.primaryAmount, 0.001)
        assertEquals("Pace", pace.secondaryLabel)
        assertEquals(8.0 / 12.0, pace.secondaryAmount, 0.001)
        assertEquals("/hr", pace.secondarySuffix)
    }

    @Test
    fun todayRange_clampsEarlyMorningToOneHour() {
        // 00:15 AM -> clamped to 1 hour elapsed
        val now = LocalDateTime(2026, 12, 16, 0, 15, 0)
        val pace = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 2.0),
            selectedRange = TimeRange.TODAY,
            accountNow = now
        )

        assertEquals(48.0, pace.primaryAmount, 0.001)
        assertEquals(2.0, pace.secondaryAmount, 0.001)
    }

    @Test
    fun thisMonthRange_projectsFromMonthToDateOnly() {
        // Dec 16 12:00 PM -> 15.5 days elapsed in 31-day month -> $155 -> $10/day -> $310 est month
        val now = LocalDateTime(2026, 12, 16, 12, 0, 0)
        val pace = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 155.0, periodDays = 31),
            selectedRange = TimeRange.THIS_MONTH,
            accountNow = now
        )

        assertTrue(pace.isEstimated)
        assertEquals("Est. Month", pace.primaryLabel)
        assertEquals(310.0, pace.primaryAmount, 0.001)
        assertEquals("Daily Avg", pace.secondaryLabel)
        assertEquals(10.0, pace.secondaryAmount, 0.001)
        assertEquals("/d", pace.secondarySuffix)
    }

    @Test
    fun last7DaysRange_projectsFrom7DayPace() {
        // 6.5 days elapsed -> $65 -> $10/day -> $70 est 7 days
        val now = LocalDateTime(2026, 12, 16, 12, 0, 0)
        val pace = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 65.0, periodDays = 7),
            selectedRange = TimeRange.LAST_7_DAYS,
            accountNow = now
        )

        assertTrue(pace.isEstimated)
        assertEquals("Est. 7 Days", pace.primaryLabel)
        assertEquals(70.0, pace.primaryAmount, 0.001)
        assertEquals(10.0, pace.secondaryAmount, 0.001)
    }

    @Test
    fun days30Range_projectsFrom30DayPace() {
        // 29.5 days elapsed -> $29.50 -> $1/day -> $30 est 30 days
        val now = LocalDateTime(2026, 12, 16, 12, 0, 0)
        val pace = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 29.5, periodDays = 30),
            selectedRange = TimeRange.DAYS_30,
            accountNow = now
        )

        assertTrue(pace.isEstimated)
        assertEquals("Est. 30 Days", pace.primaryLabel)
        assertEquals(30.0, pace.primaryAmount, 0.001)
        assertEquals(1.0, pace.secondaryAmount, 0.001)
    }

    @Test
    fun yesterdayRange_isFinalized() {
        val now = LocalDateTime(2026, 12, 16, 12, 0, 0)
        val pace = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 24.0, periodDays = 1),
            selectedRange = TimeRange.YESTERDAY,
            accountNow = now
        )

        assertFalse(pace.isEstimated)
        assertEquals("Final Total", pace.primaryLabel)
        assertEquals(24.0, pace.primaryAmount, 0.001)
        assertEquals("Hourly Avg", pace.secondaryLabel)
        assertEquals(1.0, pace.secondaryAmount, 0.001)
    }

    @Test
    fun customRange_distinguishesCompletedVsOngoing() {
        val now = LocalDateTime(2026, 12, 16, 12, 0, 0)

        val completed = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 50.0, periodDays = 5),
            selectedRange = TimeRange.CUSTOM,
            accountNow = now,
            customEndDate = LocalDate(2026, 12, 10)
        )
        assertFalse(completed.isEstimated)
        assertEquals("5d Total", completed.primaryLabel)
        assertEquals(50.0, completed.primaryAmount, 0.001)
        assertEquals(10.0, completed.secondaryAmount, 0.001)

        val ongoing = computeEstimatedEarningsPace(
            summary = sampleSummary(todayRevenue = 45.0, periodDays = 5),
            selectedRange = TimeRange.CUSTOM,
            accountNow = now,
            customEndDate = LocalDate(2026, 12, 16)
        )
        assertTrue(ongoing.isEstimated)
        assertEquals("Est. 5d", ongoing.primaryLabel)
        assertEquals(50.0, ongoing.primaryAmount, 0.001)
        assertEquals(10.0, ongoing.secondaryAmount, 0.001)
    }

    @Test
    fun isDaytimeHour_returnsTrueBetween6And17() {
        assertFalse(isDaytimeHour(5))
        assertTrue(isDaytimeHour(6))
        assertTrue(isDaytimeHour(12))
        assertTrue(isDaytimeHour(17))
        assertFalse(isDaytimeHour(18))
        assertFalse(isDaytimeHour(23))
        assertFalse(isDaytimeHour(0))
    }
}
