/*
 * Copyright 2026 L'enfant do Contributors
 *
 * SPDX-License-Identifier: MIT
 */

package com.hdgdev.lenfantdo.domain.analytics

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * One logical night (keyed by wake-up date) consolidated from one or more sessions.
 *
 * @param mainBedtime Bedtime of the longest session of the night (naps excluded from timing stats).
 * @param mainWakeTime Wake-up time of the longest session of the night.
 * @param mainMidSleep Mid-point of the longest session (used for social jetlag).
 * @param totalSleepMs Sum of all sessions resolved to this date (main sleep + naps / split nights).
 * @param sessionCount Number of sessions merged into this night.
 */
data class NightSummary(
    val date: LocalDate,
    val mainBedtime: LocalTime,
    val mainWakeTime: LocalTime,
    val mainMidSleep: LocalTime,
    val totalSleepMs: Long,
    val sessionCount: Int
) {
    /** Night ending on Saturday or Sunday morning, i.e. preceded by a free day. */
    val isWeekend: Boolean
        get() = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
}

enum class RegularityLevel { EXCELLENT, GOOD, MODERATE, IRREGULAR }

/**
 * Sleep timing regularity over a period.
 *
 * The score is derived from the circular standard deviation of bedtime and wake-up time
 * (expressed in minutes), which is directly interpretable by the user ("± 25 min"), instead of
 * the raw resultant vector length R which saturates near 1.0 for any realistic schedule
 * (a ±2 h spread still yields R ≈ 0.87).
 */
data class RegularityResult(
    val score: Int,
    val level: RegularityLevel,
    val nightsCount: Int,
    val bedtimeSdMinutes: Int,
    val wakeTimeSdMinutes: Int,
    val combinedSdMinutes: Int,
    val meanBedtime: LocalTime?,
    val meanWakeTime: LocalTime?,
    /** True when fewer than [SleepRegularityCalculator.RELIABLE_NIGHTS] nights back the score. */
    val isPreliminary: Boolean
)

/**
 * Shift of the sleep mid-point between free days (weekend) and work days.
 * Positive values mean the user sleeps later on weekends.
 */
data class SocialJetlag(
    val weekdayMidSleep: LocalTime,
    val weekendMidSleep: LocalTime,
    val shiftMinutes: Int
)

object SleepRegularityCalculator {
    /** Minimum number of nights before a regularity score is displayed. */
    const val MIN_NIGHTS = 3

    /** Below this number of nights the score is flagged as preliminary. */
    const val RELIABLE_NIGHTS = 7

    /** Spread at or below which the schedule is considered perfectly regular. */
    const val PERFECT_SD_MINUTES = 15.0

    /** Spread at or above which the score drops to 0. */
    const val ZERO_SCORE_SD_MINUTES = 120.0

    private const val MINUTES_IN_DAY = 1440.0

    /**
     * Groups resolved sessions into nights. The longest session of each logical date is the
     * "main sleep" used for timing; durations of all sessions of the date are summed.
     */
    fun consolidateNights(sessions: List<ResolvedSleepSession>): List<NightSummary> {
        return sessions
            .groupBy { it.logicalDate }
            .map { (date, sessionsOfDate) ->
                val main = sessionsOfDate.maxBy { it.durationSeconds }
                val mid = main.startDateTime.plusSeconds(main.durationSeconds / 2).toLocalTime()
                NightSummary(
                    date = date,
                    mainBedtime = main.startTime,
                    mainWakeTime = main.stopTime,
                    mainMidSleep = mid,
                    totalSleepMs = sessionsOfDate.sumOf { it.session.durationMs.coerceAtLeast(0L) },
                    sessionCount = sessionsOfDate.size
                )
            }
            .sortedBy { it.date }
    }

    /**
     * Computes the regularity of bed/wake times, or null when fewer than [MIN_NIGHTS] nights exist.
     */
    fun computeRegularity(nights: List<NightSummary>): RegularityResult? {
        if (nights.size < MIN_NIGHTS) return null

        val bed = CircularTimeStatistics.compute(nights.map { it.mainBedtime })
        val wake = CircularTimeStatistics.compute(nights.map { it.mainWakeTime })

        // Undefined direction (R ~ 0) means times are spread around the clock: worst case.
        val bedSd = bed.circularStandardDeviationStdHours?.times(60.0) ?: MINUTES_IN_DAY
        val wakeSd = wake.circularStandardDeviationStdHours?.times(60.0) ?: MINUTES_IN_DAY
        val combinedSd = (bedSd + wakeSd) / 2.0

        val score = scoreFromSpread(combinedSd)
        return RegularityResult(
            score = score,
            level = levelFromScore(score),
            nightsCount = nights.size,
            bedtimeSdMinutes = bedSd.roundToInt(),
            wakeTimeSdMinutes = wakeSd.roundToInt(),
            combinedSdMinutes = combinedSd.roundToInt(),
            meanBedtime = bed.meanTime,
            meanWakeTime = wake.meanTime,
            isPreliminary = nights.size < RELIABLE_NIGHTS
        )
    }

    /**
     * Linear mapping: ≤ 15 min → 100, ≥ 120 min → 0.
     * Resulting thresholds: Excellent ≤ ~36 min, Good ≤ ~57 min, Moderate ≤ ~78 min.
     */
    fun scoreFromSpread(sdMinutes: Double): Int {
        val ratio = (ZERO_SCORE_SD_MINUTES - sdMinutes) / (ZERO_SCORE_SD_MINUTES - PERFECT_SD_MINUTES)
        return (ratio * 100.0).roundToInt().coerceIn(0, 100)
    }

    fun levelFromScore(score: Int): RegularityLevel = when {
        score >= 80 -> RegularityLevel.EXCELLENT
        score >= 60 -> RegularityLevel.GOOD
        score >= 40 -> RegularityLevel.MODERATE
        else -> RegularityLevel.IRREGULAR
    }

    /**
     * Mid-sleep shift between weekend and weekday nights. Requires at least two weekday nights
     * and one weekend night.
     */
    fun computeSocialJetlag(nights: List<NightSummary>): SocialJetlag? {
        val weekdays = nights.filterNot { it.isWeekend }
        val weekends = nights.filter { it.isWeekend }
        if (weekdays.size < 2 || weekends.isEmpty()) return null

        val weekdayMid = CircularTimeStatistics.compute(weekdays.map { it.mainMidSleep }).meanTime ?: return null
        val weekendMid = CircularTimeStatistics.compute(weekends.map { it.mainMidSleep }).meanTime ?: return null

        return SocialJetlag(
            weekdayMidSleep = weekdayMid,
            weekendMidSleep = weekendMid,
            shiftMinutes = signedCircularDifferenceMinutes(from = weekdayMid, to = weekendMid)
        )
    }

    /** Shortest signed difference on the 24 h clock, in [-720, 720] minutes. */
    fun signedCircularDifferenceMinutes(from: LocalTime, to: LocalTime): Int {
        val a = from.toSecondOfDay() / 60.0
        val b = to.toSecondOfDay() / 60.0
        val angle = (b - a) / MINUTES_IN_DAY * 2.0 * PI
        val wrapped = atan2(sin(angle), cos(angle))
        return (wrapped / (2.0 * PI) * MINUTES_IN_DAY).roundToInt()
    }
}
