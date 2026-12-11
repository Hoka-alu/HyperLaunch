package com.hyperlaunch.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast

class AdbPairReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_PAIR_REPLY = "com.hyperlaunch.app.ACTION_PAIR_REPLY"
        private const val KEY_CODES = "adb_codes_input"
        private const val CHANNEL_ID = "hyperlaunch_adb_pair"
        private const val NOTIF_ID = 3001

        fun showPairingNotification(context: Context) {
            ensureChannel(context)
            val replyIntent = Intent(context, AdbPairReceiver::class.java).apply {
                action = ACTION_PAIR_REPLY
            }
            val mutableFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPi = PendingIntent.getBroadcast(context, 101, replyIntent, mutableFlags)

            val remoteInput = RemoteInput.Builder(KEY_CODES)
                .setLabel("DevicePort PairPort Code (e.g. 41234 38911 123456)")
                .build()

            val actionIcon = Icon.createWithResource(context, R.drawable.ic_launcher)
            val action = Notification.Action.Builder(actionIcon, "ENTER CODES", replyPi)
                .addRemoteInput(remoteInput)
                .build()

            val openPi = PendingIntent.getActivity(
                context,
                102,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("HyperLaunch Wireless ADB Pair")
                .setContentText("Leave pairing popup open -> tap ENTER CODES -> DevicePort PairPort Code")
                .setContentIntent(openPi)
                .addAction(action)
                .setOngoing(true)
                .build()

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, notif)
        }

        private fun updateStatusNotification(context: Context, title: String, msg: String) {
            ensureChannel(context)
            val openPi = PendingIntent.getActivity(
                context,
                102,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(msg)
                .setStyle(Notification.BigTextStyle().bigText(msg))
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, notif)
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Wireless ADB Setup",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_PAIR_REPLY) return
        val raw = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_CODES)
            ?.toString()
            ?.trim()
            .orEmpty()

        val tokens = raw.split(Regex("[\\s,:/]+")).filter { it.isNotBlank() }
        if (tokens.size < 2) {
            updateStatusNotification(
                context,
                "Invalid Format",
                "Enter: DevicePort PairPort Code (e.g. 41234 38911 123456). Got: '$raw'"
            )
            return
        }

        val devPort: Int?
        val pairPort: Int?
        val code: String
        if (tokens.size >= 3) {
            devPort = tokens[0].toIntOrNull()
            pairPort = tokens[1].toIntOrNull()
            code = tokens[2]
        } else {
            devPort = null
            pairPort = tokens[0].toIntOrNull()
            code = tokens[1]
        }

        if (pairPort == null || code.length < 4) {
            updateStatusNotification(context, "Invalid Port/Code", "Could not parse numbers from '$raw'")
            return
        }

        updateStatusNotification(context, "Connecting via TLS...", "Pairing & starting Shizuku...")
        val pending = goAsync()
        val appCtx = context.applicationContext

        Thread {
            try {
                val mgr = LocalAdbManager.getInstance(appCtx)
                val out = mgr.pairAndStartShizuku(appCtx, devPort, pairPort, code)
                ShizukuBridge.awaitReady(2000L)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, "Shizuku Started! Tap notification.", Toast.LENGTH_LONG).show()
                }
                updateStatusNotification(
                    appCtx,
                    "Shizuku Started!",
                    "Tap here to return to HyperLaunch. Output: ${out.take(120).ifBlank { "OK" }}"
                )
            } catch (t: Throwable) {
                val err = "${t.javaClass.simpleName}: ${t.message}"
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, "ADB Pair Failed: $err", Toast.LENGTH_LONG).show()
                }
                updateStatusNotification(
                    appCtx,
                    "ADB Pair Status (Tap to Open HyperLaunch)",
                    err
                )
            } finally {
                pending.finish()
            }
        }.start()
    }
}
