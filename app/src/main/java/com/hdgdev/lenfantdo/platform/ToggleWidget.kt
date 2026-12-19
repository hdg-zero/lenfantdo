/*
 * Copyright 2023 Miklos Vajna
 * Copyright 2026 L'enfant do Contributors
 *
 * SPDX-License-Identifier: MIT
 */

package com.hdgdev.lenfantdo.platform

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import com.hdgdev.lenfantdo.MainActivity
import com.hdgdev.lenfantdo.R
import com.hdgdev.lenfantdo.domain.model.ActiveTracking
import com.hdgdev.lenfantdo.tracking.TrackingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Home screen widget to start and stop sleep tracking directly in one tap,
 * with live state synchronization and chronometer when a night is active.
 */
class ToggleWidget : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE_NIGHT) {
            Log.d(TAG, "ToggleWidget.ACTION_TOGGLE_NIGHT")
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val trackingManager = TrackingManager.getInstance(context)
                    val active = trackingManager.getActiveTracking()
                    if (active != null) {
                        trackingManager.stop()
                    } else {
                        trackingManager.start()
                    }
                    updateAllWidgets(context, trackingManager.getActiveTracking())
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to toggle night tracking from widget", e)
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }
        super.onReceive(context, intent)
    }

    override fun onUpdate(
        context: Context?,
        appWidgetManager: AppWidgetManager?,
        appWidgetIds: IntArray?
    ) {
        Log.d(TAG, "ToggleWidget.onUpdate")
        if (context == null || appWidgetManager == null || appWidgetIds == null || appWidgetIds.isEmpty()) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val active = TrackingManager.getInstance(context).getActiveTracking()
                for (appWidgetId in appWidgetIds) {
                    appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, active))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to update widget", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ToggleWidget"
        const val ACTION_TOGGLE_NIGHT = "com.hdgdev.lenfantdo.platform.ACTION_TOGGLE_NIGHT"

        private val timeFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH'h'mm", Locale.FRENCH)

        fun requestUpdate(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(ComponentName(appContext, ToggleWidget::class.java))
            if (ids.isEmpty()) return

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val active = TrackingManager.getInstance(appContext).getActiveTracking()
                    updateAllWidgets(appContext, active)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to refresh widgets", e)
                }
            }
        }

        internal fun updateAllWidgets(context: Context, active: ActiveTracking?) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(ComponentName(appContext, ToggleWidget::class.java))
            if (ids.isEmpty()) return

            val views = buildRemoteViews(appContext, active)
            for (appWidgetId in ids) {
                manager.updateAppWidget(appWidgetId, views)
            }
        }

        private fun buildRemoteViews(context: Context, active: ActiveTracking?): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_layout_toggle)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

            // Clicking the toggle pill starts/stops sleep directly in background
            val toggleIntent = Intent(context, ToggleWidget::class.java).apply {
                action = ACTION_TOGGLE_NIGHT
            }
            val togglePendingIntent = PendingIntent.getBroadcast(context, 1, toggleIntent, flags)
            views.setOnClickPendingIntent(R.id.widget_toggle, togglePendingIntent)

            // Clicking the header opens the app
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val openAppPendingIntent = PendingIntent.getActivity(context, 2, openAppIntent, flags)
            views.setOnClickPendingIntent(R.id.widget_header, openAppPendingIntent)

            if (active != null) {
                val startTime = Instant.ofEpochMilli(active.startEpochMs)
                    .atZone(ZoneId.systemDefault())
                    .format(timeFormatter)
                val elapsedMs = (System.currentTimeMillis() - active.startEpochMs).coerceAtLeast(0L)
                val chronometerBase = SystemClock.elapsedRealtime() - elapsedMs

                views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_active)
                views.setTextViewText(R.id.widget_status_title, context.getString(R.string.widget_night_active_title))
                views.setTextViewText(R.id.widget_status_subtitle, context.getString(R.string.widget_since_time, startTime))
                views.setViewVisibility(R.id.widget_chronometer, View.VISIBLE)
                views.setChronometer(R.id.widget_chronometer, chronometerBase, null, true)

                views.setInt(R.id.widget_toggle, "setBackgroundResource", R.drawable.widget_btn_stop)
                views.setTextViewText(R.id.widget_toggle, context.getString(R.string.widget_btn_stop))
                views.setTextColor(R.id.widget_toggle, Color.WHITE)
            } else {
                views.setInt(R.id.widget_root, "setBackgroundResource", R.drawable.widget_bg_idle)
                views.setTextViewText(R.id.widget_status_title, context.getString(R.string.widget_ready_title))
                views.setTextViewText(R.id.widget_status_subtitle, context.getString(R.string.widget_tap_to_start))
                views.setChronometer(R.id.widget_chronometer, SystemClock.elapsedRealtime(), null, false)
                views.setViewVisibility(R.id.widget_chronometer, View.GONE)

                views.setInt(R.id.widget_toggle, "setBackgroundResource", R.drawable.widget_btn_start)
                views.setTextViewText(R.id.widget_toggle, context.getString(R.string.widget_btn_start))
                views.setTextColor(R.id.widget_toggle, Color.parseColor("#0F141C"))
            }

            return views
        }
    }
}
