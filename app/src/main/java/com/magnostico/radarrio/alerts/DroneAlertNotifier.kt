package com.magnostico.radarrio.alerts

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.magnostico.radarrio.MainActivity
import com.magnostico.radarrio.R
import com.magnostico.radarrio.data.DroneAlertEvent

/**
 * Posts local Android notifications for nearby OpenDroneID drone alerts, respecting
 * Android 13+ POST_NOTIFICATIONS permission and the user's silent alert preference.
 */
object DroneAlertNotifier {

    const val CHANNEL_AUDIBLE = "radar_drone_alerts"
    const val CHANNEL_SILENT = "radar_drone_alerts_silent"
    const val EXTRA_OPEN_DRONES_TAB = "open_drones_tab"

    fun notifyNearbyDrone(context: Context, alert: DroneAlertEvent, silent: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannels(context)
        val channelId = if (silent) CHANNEL_SILENT else CHANNEL_AUDIBLE

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_DRONES_TAB, true)
        }
        val pi = PendingIntent.getActivity(
            context,
            alert.droneId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("🛸 Drone detectado por perto")
            .setContentText(alert.messagePt)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.messagePt))
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setSilent(silent)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(alert.droneId.hashCode(), notif)
        }
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val audible = NotificationChannel(
            CHANNEL_AUDIBLE,
            "Alertas de Drones (Remote ID)",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Avisos locais quando um drone com Remote ID entra no raio configurado."
        }
        val silent = NotificationChannel(
            CHANNEL_SILENT,
            "Alertas de Drones (Silencioso)",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Avisos visuais silenciosos de drones próximos sem som nem vibração."
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(audible)
        nm.createNotificationChannel(silent)
    }
}
