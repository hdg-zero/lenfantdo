/*
 * Copyright 2026 L'enfant do Contributors
 *
 * SPDX-License-Identifier: MIT
 */

package com.hdgdev.lenfantdo.domain.analytics

import com.hdgdev.lenfantdo.domain.model.SleepSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class SleepRegularityTest {

    private val utc = ZoneId.of("UTC")

    private fun session(
        id: Long,
        startDate: LocalDate,
        startTime: LocalTime,
        stopDate: LocalDate,
        stopTime: LocalTime
    ): SleepSession {
        val start = ZonedDateTime.of(startDate, startTime, utc).toInstant().toEpochMilli()
        val stop = ZonedDateTime.of(stopDate, stopTime, utc).toInstant().toEpochMilli()
        return SleepSession(id = id, startEpochMs = start, stopEpochMs = stop)
    }

    @Test
    fun `fewer than 3 nights returns null regularity`() {
        val sessions = listOf(
            session(1, LocalDate.of(2026, 10, 1), LocalTime.of(23, 0), LocalDate.of(2026, 10, 2), LocalTime.of(7, 0)),
            session(2, LocalDate.of(2026, 10, 2), LocalTime.of(23, 0), LocalDate.of(2026, 10, 3), LocalTime.of(7, 0))
        )
        val nights = SleepRegularityCalculator.consolidateNights(sessions.map { SleepDateResolver.resolve(it, utc) })
        assertNull(SleepRegularityCalculator.computeRegularity(nights))
    }

    @Test
    fun `identical schedule scores 100 and is flagged preliminary under 7 nights`() {
        val sessions = (1..4).map { day ->
            session(
                id = day.toLong(),
                startDate = LocalDate.of(2026, 10, day),
                startTime = LocalTime.of(23, 15),
                stopDate = LocalDate.of(2026, 10, day + 1),
                stopTime = LocalTime.of(7, 15)
            )
        }
        val nights = SleepRegularityCalculator.consolidateNights(sessions.map { SleepDateResolver.resolve(it, utc) })
        val result = SleepRegularityCalculator.computeRegularity(nights)

        assertNotNull(result)
        assertEquals(100, result!!.score)
        assertEquals(RegularityLevel.EXCELLENT, result.level)
        assertEquals(0, result.bedtimeSdMinutes)
        assertEquals(0, result.wakeTimeSdMinutes)
        assertTrue(result.isPreliminary)
    }

    @Test
    fun `midnight crossing within 15 minutes still scores 100`() {
        val bedtimes = listOf(
            LocalTime.of(23, 50),
            LocalTime.of(0, 10),
            LocalTime.of(23, 55),
            LocalTime.of(0, 5),
            LocalTime.of(0, 0),
            LocalTime.of(23, 52),
            LocalTime.of(0, 8)
        )
        val sessions = bedtimes.mapIndexed { idx, bed ->
            val wakeDate = LocalDate.of(2026, 10, idx + 2)
            val bedDate = if (bed.hour >= 12) wakeDate.minusDays(1) else wakeDate
            session(idx.toLong() + 1, bedDate, bed, wakeDate, LocalTime.of(7, 30))
        }
        val nights = SleepRegularityCalculator.consolidateNights(sessions.map { SleepDateResolver.resolve(it, utc) })
        val result = SleepRegularityCalculator.computeRegularity(nights)

        assertNotNull(result)
        assertEquals(100, result!!.score)
        assertEquals(RegularityLevel.EXCELLENT, result.level)
        assertFalse(result.isPreliminary)
        assertTrue("Bedtime SD should be <= 10 min, was ${result.bedtimeSdMinutes}", result.bedtimeSdMinutes <= 10)
    }

    @Test
    fun `large 2-hour spread scores low instead of saturating near 90 percent`() {
        // Alternating 22:00-06:00 and 02:00-10:00 -> ±2 h spread around midnight/08:00
        val sessions = (0 until 8).map { i ->
            val wakeDate = LocalDate.of(2026, 10, i + 2)
            if (i % 2 == 0) {
                session(i.toLong() + 1, wakeDate.minusDays(1), LocalTime.of(22, 0), wakeDate, LocalTime.of(6, 0))
            } else {
                session(i.toLong() + 1, wakeDate, LocalTime.of(2, 0), wakeDate, LocalTime.of(10, 0))
            }
        }
        val nights = SleepRegularityCalculator.consolidateNights(sessions.map { SleepDateResolver.resolve(it, utc) })
        val result = SleepRegularityCalculator.computeRegularity(nights)

        assertNotNull(result)
        assertTrue("Expected irregular score <= 10, got ${result!!.score}", result.score <= 10)
        assertEquals(RegularityLevel.IRREGULAR, result.level)
        assertTrue("Combined SD should be >= 110 min, was ${result.combinedSdMinutes}", result.combinedSdMinutes >= 110)
    }

    @Test
    fun `naps on same day are excluded from bedtime and wake timing but included in total duration`() {
        val sessions = listOf(
            // Main night: 23:00 -> 07:00 (8h)
            session(1, LocalDate.of(2026, 10, 1), LocalTime.of(23, 0), LocalDate.of(2026, 10, 2), LocalTime.of(7, 0)),
            // Afternoon nap on Oct 2: 14:00 -> 14:30 (30m)
            session(2, LocalDate.of(2026, 10, 2), LocalTime.of(14, 0), LocalDate.of(2026, 10, 2), LocalTime.of(14, 30)),
            session(3, LocalDate.of(2026, 10, 2), LocalTime.of(23, 0), LocalDate.of(2026, 10, 3), LocalTime.of(7, 0)),
            session(4, LocalDate.of(2026, 10, 3), LocalTime.of(23, 0), LocalDate.of(2026, 10, 4), LocalTime.of(7, 0))
        )
        val analytics = CoverageCalculator.computePeriodAnalytics(
            sessions = sessions,
            startDate = LocalDate.of(2026, 10, 1),
            endDate = LocalDate.of(2026, 10, 4),
            zoneId = utc
        )

        assertEquals(3, analytics.nights.size)
        // Total sleep = 8h + 0.5h + 8h + 8h = 24.5h
        assertEquals((24.5 * 3600_000L).toLong(), analytics.totalSleepMs)
        // Timing must remain 23:00 -> 07:00 (100% regular, unaffected by 14:00 nap)
        assertNotNull(analytics.regularity)
        assertEquals(100, analytics.regularity!!.score)
        assertEquals(LocalTime.of(23, 0), analytics.bedtimeCircular.meanTime)
        assertEquals(LocalTime.of(7, 0), analytics.wakeTimeCircular.meanTime)
    }

    @Test
    fun `social jetlag detects weekend midpoint shift`() {
        // 2026-10-05 is Monday, 2026-10-10 is Saturday, 2026-10-11 is Sunday
        val sessions = listOf(
            // Mon & Tue wake: 23:00 -> 07:00 (mid-sleep 03:00)
            session(1, LocalDate.of(2026, 10, 4), LocalTime.of(23, 0), LocalDate.of(2026, 10, 5), LocalTime.of(7, 0)),
            session(2, LocalDate.of(2026, 10, 5), LocalTime.of(23, 0), LocalDate.of(2026, 10, 6), LocalTime.of(7, 0)),
            // Sat & Sun wake: 00:30 -> 08:30 (mid-sleep 04:30 -> +90 min shift)
            session(3, LocalDate.of(2026, 10, 10), LocalTime.of(0, 30), LocalDate.of(2026, 10, 10), LocalTime.of(8, 30)),
            session(4, LocalDate.of(2026, 10, 11), LocalTime.of(0, 30), LocalDate.of(2026, 10, 11), LocalTime.of(8, 30))
        )
        val nights = SleepRegularityCalculator.consolidateNights(sessions.map { SleepDateResolver.resolve(it, utc) })
        val jetlag = SleepRegularityCalculator.computeSocialJetlag(nights)

        assertNotNull(jetlag)
        assertEquals(LocalTime.of(3, 0), jetlag!!.weekdayMidSleep)
        assertEquals(LocalTime.of(4, 30), jetlag.weekendMidSleep)
        assertEquals(90, jetlag.shiftMinutes)
    }

    @Test
    fun `signed circular difference wraps across midnight`() {
        assertEquals(
            60,
            SleepRegularityCalculator.signedCircularDifferenceMinutes(LocalTime.of(23, 30), LocalTime.of(0, 30))
        )
        assertEquals(
            -60,
            SleepRegularityCalculator.signedCircularDifferenceMinutes(LocalTime.of(0, 30), LocalTime.of(23, 30))
        )
    }
}
