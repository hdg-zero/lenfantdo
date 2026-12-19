/*
 * Copyright 2026 L'enfant do Contributors
 *
 * SPDX-License-Identifier: MIT
 */

package com.hdgdev.lenfantdo.feature.insights

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hdgdev.lenfantdo.domain.analytics.CoverageCalculator
import com.hdgdev.lenfantdo.domain.analytics.DateResolutionStrategy
import com.hdgdev.lenfantdo.domain.analytics.PeriodSleepAnalytics
import com.hdgdev.lenfantdo.domain.analytics.RegularityLevel
import com.hdgdev.lenfantdo.domain.analytics.RegularityResult
import com.hdgdev.lenfantdo.domain.analytics.SleepDateResolver
import com.hdgdev.lenfantdo.domain.analytics.SocialJetlag
import com.hdgdev.lenfantdo.domain.repository.SleepRepository
import com.hdgdev.lenfantdo.tracking.TrackingManager
import com.hdgdev.lenfantdo.ui.component.PeriodOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class DailyChartBar(
    val date: LocalDate,
    val durationHours: Double,
    val isTracked: Boolean,
    val formattedDuration: String,
    val startTimeFormatted: String? = null,
    val stopTimeFormatted: String? = null,
    val rating: Long? = null,
    val wakeups: Int = 0,
    val dayOfWeekShort: String = "",
    val dayOfMonth: Int = 0,
    val deltaFromMeanMinutes: Int = 0,
    val customLabel: String? = null
)

data class InsightsUiState(
    val selectedPeriod: PeriodOption = PeriodOption.LAST_7_DAYS,
    val analytics: PeriodSleepAnalytics? = null,
    val chartBars: List<DailyChartBar> = emptyList(),
    val totalRecordedSessions: Int = 0,
    val hasEnoughData: Boolean = false,
    val regularity: RegularityResult? = null,
    val regularityScore: Int? = null,
    val regularityLabel: String? = null,
    val bedtimeSdMinutes: Int? = null,
    val wakeTimeSdMinutes: Int? = null,
    val weekdayMeanHours: Double? = null,
    val weekendMeanHours: Double? = null,
    val weekdayWeekendDeltaMinutes: Int? = null,
    val socialJetlag: SocialJetlag? = null,
    val shortestNightMs: Long? = null,
    val longestNightMs: Long? = null,
    val synthesisSummary: String? = null,
    val totalHoursSlept: Double = 0.0
)

class InsightsViewModel @JvmOverloads constructor(
    application: Application,
    private val repository: SleepRepository = TrackingManager.getInstance(application).repository
) : AndroidViewModel(application) {

    private val zoneId = ZoneId.systemDefault()

    private val _selectedPeriod = MutableStateFlow(PeriodOption.LAST_7_DAYS)
    val selectedPeriod: StateFlow<PeriodOption> = _selectedPeriod.asStateFlow()

    private val dayOfWeekFormatter = DateTimeFormatter.ofPattern("EEE", Locale.FRENCH)

    val uiState: StateFlow<InsightsUiState> = combine(
        repository.observeAllSessions(),
        _selectedPeriod
    ) { allSessions, period ->
        if (allSessions.isEmpty()) {
            return@combine InsightsUiState(
                selectedPeriod = period,
                totalRecordedSessions = 0,
                hasEnoughData = false
            )
        }

        val today = LocalDate.now(zoneId)
        val startDate = if (period.days != null) {
            today.minusDays(period.days - 1)
        } else {
            SleepDateResolver.resolve(allSessions.minBy { it.startEpochMs }, zoneId).logicalDate
        }

        val analytics = CoverageCalculator.computePeriodAnalytics(
            sessions = allSessions,
            startDate = startDate,
            endDate = today,
            zoneId = zoneId,
            strategy = DateResolutionStrategy.WAKE_DATE
        )

        val meanDurationMinutes = if (analytics.totalSessionsCount > 0) {
            (analytics.durationSummaryMs.mean / (1000 * 60)).roundToInt()
        } else 0

        // Generate daily or monthly aggregated bars for charting and accessible table
        val resolvedMap = SleepDateResolver.groupByLogicalDate(allSessions, zoneId)
        val isAggregatedMonthly = period == PeriodOption.LAST_YEAR ||
            (period == PeriodOption.ALL_TIME && ChronoUnit.DAYS.between(startDate, today) > 31)

        val chartBars = if (isAggregatedMonthly) {
            val startMonth = if (period == PeriodOption.LAST_YEAR) {
                YearMonth.from(today).minusMonths(11)
            } else {
                val allTimeStartMonth = YearMonth.from(startDate)
                val currentMonth = YearMonth.from(today)
                val monthsDiff = ChronoUnit.MONTHS.between(allTimeStartMonth, currentMonth)
                if (monthsDiff > 23) currentMonth.minusMonths(23) else allTimeStartMonth
            }
            val currentMonth = YearMonth.from(today)
            val monthCount = (ChronoUnit.MONTHS.between(startMonth, currentMonth) + 1).toInt().coerceAtLeast(1)

            val monthAbbrFormatter = DateTimeFormatter.ofPattern("MMM", Locale.FRENCH)
            val monthFullFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.FRENCH)

            (0 until monthCount).map { offset ->
                val ym = startMonth.plusMonths(offset.toLong())
                val sessionsInMonth = allSessions.filter { s ->
                    val logicalDate = SleepDateResolver.resolve(s, zoneId).logicalDate
                    YearMonth.from(logicalDate) == ym
                }

                val totalDurationSeconds = sessionsInMonth.sumOf { s ->
                    ((s.stopEpochMs - s.startEpochMs) / 1000L).coerceAtLeast(0L)
                }
                val trackedNights = sessionsInMonth.map { SleepDateResolver.resolve(it, zoneId).logicalDate }.distinct().size

                val avgSecondsPerNight = if (trackedNights > 0) totalDurationSeconds / trackedNights else 0L
                val hours = avgSecondsPerNight / 3600.0
                val h = avgSecondsPerNight / 3600
                val m = (avgSecondsPerNight % 3600) / 60

                val formatted = if (trackedNights > 0) {
                    val base = if (h > 0) "${h}h ${m}min / nuit" else "${m}min / nuit"
                    "$base ($trackedNights nuits)"
                } else "Non renseigné"

                val avgRating = sessionsInMonth.mapNotNull { it.rating }.takeIf { it.isNotEmpty() }?.average()?.roundToLong()
                val totalWakeups = sessionsInMonth.sumOf { it.wakeups }

                val rawAbbr = ym.format(monthAbbrFormatter).replace(".", "").replaceFirstChar { it.uppercase() }
                val fullMonthLabel = ym.format(monthFullFormatter).replaceFirstChar { it.uppercase() }

                val avgMinutes = (avgSecondsPerNight / 60).toInt()
                val deltaMinutes = if (trackedNights > 0) avgMinutes - meanDurationMinutes else 0

                DailyChartBar(
                    date = ym.atDay(1),
                    durationHours = hours,
                    isTracked = trackedNights > 0,
                    formattedDuration = formatted,
                    startTimeFormatted = null,
                    stopTimeFormatted = null,
                    rating = avgRating,
                    wakeups = totalWakeups,
                    dayOfWeekShort = rawAbbr,
                    dayOfMonth = ym.monthValue,
                    deltaFromMeanMinutes = deltaMinutes,
                    customLabel = fullMonthLabel
                )
            }
        } else {
            val daysCount = if (period.days != null) {
                period.days.toInt()
            } else {
                (ChronoUnit.DAYS.between(startDate, today) + 1).toInt().coerceAtLeast(1)
            }
            (0 until daysCount).map { i ->
                val date = startDate.plusDays(i.toLong())
                val sessionsOnDate = resolvedMap[date] ?: emptyList()
                val totalSeconds = sessionsOnDate.sumOf { it.durationSeconds }
                val hours = totalSeconds / 3600.0
                val h = totalSeconds / 3600
                val m = (totalSeconds % 3600) / 60
                val formatted = if (sessionsOnDate.isNotEmpty()) {
                    if (h > 0) "${h}h ${m}min" else "${m}min"
                } else "Non renseigné"

                val primarySession = sessionsOnDate.maxByOrNull { it.durationSeconds }
                val startFormatted = primarySession?.let {
                    String.format(Locale.FRENCH, "%02dh%02d", it.startTime.hour, it.startTime.minute)
                }
                val stopFormatted = primarySession?.let {
                    String.format(Locale.FRENCH, "%02dh%02d", it.stopTime.hour, it.stopTime.minute)
                }
                val totalWakeups = sessionsOnDate.sumOf { it.session.wakeups }
                val primaryRating = primarySession?.session?.rating

                val rawDayStr = date.format(dayOfWeekFormatter)
                val dayOfWeekClean = rawDayStr.replace(".", "").replaceFirstChar { it.uppercase() }

                val totalMinutes = (totalSeconds / 60).toInt()
                val deltaMinutes = if (sessionsOnDate.isNotEmpty()) totalMinutes - meanDurationMinutes else 0

                DailyChartBar(
                    date = date,
                    durationHours = hours,
                    isTracked = sessionsOnDate.isNotEmpty(),
                    formattedDuration = formatted,
                    startTimeFormatted = startFormatted,
                    stopTimeFormatted = stopFormatted,
                    rating = primaryRating,
                    wakeups = totalWakeups,
                    dayOfWeekShort = dayOfWeekClean,
                    dayOfMonth = date.dayOfMonth,
                    deltaFromMeanMinutes = deltaMinutes,
                    customLabel = null
                )
            }
        }

        val regularity = analytics.regularity
        val regularityScore = regularity?.score
        val regularityLabel = regularity?.level?.let { level ->
            when (level) {
                RegularityLevel.EXCELLENT -> "Excellente"
                RegularityLevel.GOOD -> "Bonne"
                RegularityLevel.MODERATE -> "Modérée"
                RegularityLevel.IRREGULAR -> "Irrégulière"
            }
        }

        val hasSpread = analytics.nights.size >= 2
        val bedtimeSdMinutes = if (hasSpread) {
            analytics.bedtimeCircular.circularStandardDeviationStdHours?.times(60.0)?.roundToInt()
        } else null
        val wakeTimeSdMinutes = if (hasSpread) {
            analytics.wakeTimeCircular.circularStandardDeviationStdHours?.times(60.0)?.roundToInt()
        } else null

        // Weekday vs weekend computed on consolidated nights (works accurately on 1-year / all-time too)
        val weekdayNights = analytics.nights.filterNot { it.isWeekend }
        val weekendNights = analytics.nights.filter { it.isWeekend }

        val weekdayMean = if (weekdayNights.isNotEmpty()) {
            weekdayNights.map { it.totalSleepMs / 3_600_000.0 }.average()
        } else null
        val weekendMean = if (weekendNights.isNotEmpty()) {
            weekendNights.map { it.totalSleepMs / 3_600_000.0 }.average()
        } else null
        val deltaWeekdayWeekend = if (weekdayMean != null && weekendMean != null) {
            ((weekendMean - weekdayMean) * 60.0).roundToInt()
        } else null

        val totalHours = analytics.totalSleepMs / 3_600_000.0
        val shortestNightMs = if (hasSpread) analytics.durationSummaryMs.min?.roundToLong() else null
        val longestNightMs = if (hasSpread) analytics.durationSummaryMs.max?.roundToLong() else null

        val synthesisSummary = buildSynthesisSummary(
            regularity = regularity,
            socialJetlag = analytics.socialJetlag,
            deltaWeekdayWeekend = deltaWeekdayWeekend,
            nightsCount = analytics.nights.size
        )

        InsightsUiState(
            selectedPeriod = period,
            analytics = analytics,
            chartBars = chartBars,
            totalRecordedSessions = allSessions.size,
            hasEnoughData = analytics.totalSessionsCount > 0,
            regularity = regularity,
            regularityScore = regularityScore,
            regularityLabel = regularityLabel,
            bedtimeSdMinutes = bedtimeSdMinutes,
            wakeTimeSdMinutes = wakeTimeSdMinutes,
            weekdayMeanHours = weekdayMean,
            weekendMeanHours = weekendMean,
            weekdayWeekendDeltaMinutes = deltaWeekdayWeekend,
            socialJetlag = analytics.socialJetlag,
            shortestNightMs = shortestNightMs,
            longestNightMs = longestNightMs,
            synthesisSummary = synthesisSummary,
            totalHoursSlept = totalHours
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = InsightsUiState()
    )

    fun selectPeriod(period: PeriodOption) {
        _selectedPeriod.value = period
    }

    private fun buildSynthesisSummary(
        regularity: RegularityResult?,
        socialJetlag: SocialJetlag?,
        deltaWeekdayWeekend: Int?,
        nightsCount: Int
    ): String {
        if (regularity == null) {
            val remaining = (com.hdgdev.lenfantdo.domain.analytics.SleepRegularityCalculator.MIN_NIGHTS - nightsCount).coerceAtLeast(1)
            return "Encore $remaining nuit(s) sur cette période pour évaluer votre régularité."
        }

        val timingPhrase = when (regularity.level) {
            RegularityLevel.EXCELLENT ->
                "Rythme très stable (± ${regularity.combinedSdMinutes} min en moyenne)."
            RegularityLevel.GOOD ->
                "Horaires globalement réguliers (± ${regularity.combinedSdMinutes} min)."
            RegularityLevel.MODERATE -> {
                val mainDriver = if (regularity.bedtimeSdMinutes > regularity.wakeTimeSdMinutes + 10) {
                    "surtout au coucher (± ${regularity.bedtimeSdMinutes} min)"
                } else if (regularity.wakeTimeSdMinutes > regularity.bedtimeSdMinutes + 10) {
                    "surtout au réveil (± ${regularity.wakeTimeSdMinutes} min)"
                } else {
                    "± ${regularity.combinedSdMinutes} min"
                }
                "Horaires variables ($mainDriver)."
            }
            RegularityLevel.IRREGULAR ->
                "Horaires très dispersés (± ${regularity.combinedSdMinutes} min entre les nuits)."
        }

        val jetlagPhrase = socialJetlag?.let { jl ->
            val absShift = kotlin.math.abs(jl.shiftMinutes)
            if (absShift >= 45) {
                val dir = if (jl.shiftMinutes > 0) "plus tard" else "plus tôt"
                " Décalage week-end de ${formatMinutes(absShift)} $dir."
            } else null
        } ?: deltaWeekdayWeekend?.let { delta ->
            if (delta >= 45) {
                " Rattrapage week-end de +${formatMinutes(delta)}."
            } else null
        } ?: ""

        return timingPhrase + jetlagPhrase
    }

    private fun formatMinutes(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h%02d".format(Locale.FRENCH, m)
            h > 0 -> "${h}h"
            else -> "${m} min"
        }
    }
}
