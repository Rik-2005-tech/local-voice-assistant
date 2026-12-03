package com.assistant.personal

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return

        val repo = PhoneSyncRepository(context)
        val contacts = repo.syncContacts()

        for (smsMsg in messages) {
            val addr = smsMsg.displayOriginatingAddress ?: "Unknown"
            val body = smsMsg.displayMessageBody ?: ""
            val matched = contacts.firstOrNull {
                val tail = it.phone.filter(Char::isDigit).takeLast(10)
                tail.length >= 7 && addr.filter(Char::isDigit).endsWith(tail)
            }
            val senderName = matched?.let { "${it.name} ($addr)" } ?: addr
            val scored = ImportanceScorer.scoreSms(
                SmsItem(
                    id = System.currentTimeMillis().toString(),
                    address = addr,
                    senderName = senderName,
                    timestampMillis = System.currentTimeMillis(),
                    body = body,
                    isUnread = true
                )
            )
            if (scored.score >= 40) {
                postNotification(
                    context = context,
                    title = "Important SMS (${scored.score}/100) from $senderName",
                    body = body
                )
            }
        }
    }

    private fun postNotification(context: Context, title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val channelId = "important_messages_channel"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            channelId,
            "Important Messages",
            NotificationManager.IMPORTANCE_HIGH
        )
        manager.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        manager.notify(System.currentTimeMillis().toInt(), notification)
    }
}
