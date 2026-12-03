package com.assistant.personal

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AssistantMonitorService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notifiedEventIds = mutableSetOf<Long>()
    private val notifiedMedKeys = mutableSetOf<String>()
    private var lastHydrationAlertMs = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1001, buildStatusNotification())
        serviceScope.launch {
            val calendarActions = CalendarAndDeviceActions(applicationContext)
            val health = HealthCareManager(applicationContext)
            val hmFmt = SimpleDateFormat("HH:mm", Locale.US)

            while (isActive) {
                try {
                    val now = System.currentTimeMillis()
                    // 1. Upcoming Calendar events within 15 min
                    val upcoming = calendarActions.getUpcomingEvents(hoursAhead = 1, limit = 10)
                    upcoming.forEach { ev ->
                        val minsLeft = ((ev.startMillis - now) / 60_000L).toInt()
                        if (minsLeft in 0..15 && notifiedEventIds.add(ev.id)) {
                            postAlert(
                                title = "Upcoming Event in $minsLeft min",
                                body = "${ev.title}${if (ev.location.isNotBlank()) " @ ${ev.location}" else ""}"
                            )
                        }
                    }

                    // 2. Medication reminders matching current HH:mm
                    val currentHm = hmFmt.format(Date(now))
                    health.loadMedications().filter { !it.takenToday }.forEach { med ->
                        val key = "${med.id}_$currentHm"
                        if (med.timeLabel.trim() == currentHm && notifiedMedKeys.add(key)) {
                            postAlert(
                                title = "Medication Reminder",
                                body = "Time to take ${med.name} ${med.dosage}".trim()
                            )
                        }
                    }

                    // 3. Hydration reminder every 2 hours if goal not met
                    if (now - lastHydrationAlertMs >= 2 * 3600_000L &&
                        health.getWaterGlasses() < health.getWaterGoal()
                    ) {
                        lastHydrationAlertMs = now
                        postAlert(
                            title = "Hydration Reminder",
                            body = "You've had ${health.getWaterGlasses()}/${health.getWaterGoal()} glasses of water today."
                        )
                    }
                } catch (_: Exception) {
                }
                delay(60_000L)
            }
        }
        return START_STICKY
    }

    private fun buildStatusNotification(): Notification {
        val channelId = "assistant_foreground_channel"
        val mgr = getSystemService(NotificationManager::class.java)
        mgr?.createNotificationChannel(
            NotificationChannel(channelId, "Personal Assistant Monitor", NotificationManager.IMPORTANCE_LOW)
        )
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Personal Assistant Active")
            .setContentText("Monitoring SMS, events, medications, and hydration.")
            .setOngoing(true)
            .build()
    }

    private fun postAlert(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val channelId = "assistant_alerts_channel"
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        mgr.createNotificationChannel(
            NotificationChannel(channelId, "Assistant Proactive Alerts", NotificationManager.IMPORTANCE_HIGH)
        )
        val notif = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        mgr.notify(System.currentTimeMillis().toInt(), notif)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
