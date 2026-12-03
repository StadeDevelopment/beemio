package dev.stade.beemio.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.stade.beemio.MainActivity
import dev.stade.beemio.R
import dev.stade.beemio.ui.OfferUi
import dev.stade.beemio.ui.UiSettings
import dev.stade.beemio.ui.components.formatBytes
import dev.stade.beemio.ui.i18n.localeToStrings

private const val STATUS_CHANNEL = "beemio.status"
private const val INCOMING_CHANNEL = "beemio.incoming"
private const val STATUS_ID = 1
private const val INCOMING_ID = 2
private const val TEXT_ID = 3

class BeemForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        val strings = localeToStrings(UiSettings.locale.value)
        val notification = NotificationCompat.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_beemio)
            .setContentTitle(strings.appName)
            .setContentText(strings.readyToReceive)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp(this))
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, STATUS_ID, notification, type)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, BeemForegroundService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, BeemForegroundService::class.java)) }
        }

        fun showIncoming(context: Context, offer: OfferUi) {
            ensureChannels(context)
            val strings = localeToStrings(UiSettings.locale.value)
            val names = offer.files.take(3).joinToString("\n") { it.path } + if (offer.files.size > 3) "\n…" else ""
            val body = strings.incomingFrom(offer.peerLabel) + "\n" +
                strings.incomingSummary(offer.files.size, formatBytes(offer.totalBytes)) + "\n" + names +
                if (offer.files.any { it.risky }) "\n" + strings.incomingRisky else ""
            val accept = NotificationCompat.Action.Builder(0, strings.accept, actionIntent(context, offer.id, true))
                .setAuthenticationRequired(true)
                .build()
            val decline = NotificationCompat.Action.Builder(0, strings.decline, actionIntent(context, offer.id, false)).build()
            val hidden = NotificationCompat.Builder(context, INCOMING_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_beemio)
                .setContentTitle(strings.incomingTitle)
                .build()
            val n: Notification = NotificationCompat.Builder(context, INCOMING_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_beemio)
                .setContentTitle(strings.incomingTitle)
                .setContentText(strings.incomingFrom(offer.peerLabel))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(hidden)
                .setOngoing(true)
                .setContentIntent(openApp(context))
                .addAction(decline)
                .addAction(accept)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(INCOMING_ID, n) }
        }

        private fun actionIntent(context: Context, offerId: Long, accept: Boolean): PendingIntent = PendingIntent.getBroadcast(
            context,
            if (accept) 11 else 12,
            Intent(context, OfferActionReceiver::class.java)
                .putExtra(OfferActionReceiver.EXTRA_OFFER, offerId)
                .putExtra(OfferActionReceiver.EXTRA_ACCEPT, accept),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        fun showText(context: Context, peerLabel: String) {
            ensureChannels(context)
            val strings = localeToStrings(UiSettings.locale.value)
            val n: Notification = NotificationCompat.Builder(context, INCOMING_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_beemio)
                .setContentTitle(strings.more.incomingText(peerLabel))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(TEXT_ID, n) }
        }

        fun clearText(context: Context) {
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(TEXT_ID) }
        }

        fun clearIncoming(context: Context) {
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(INCOMING_ID) }
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val strings = localeToStrings(UiSettings.locale.value)
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(STATUS_CHANNEL, strings.appName, NotificationManager.IMPORTANCE_MIN))
            nm.createNotificationChannel(NotificationChannel(INCOMING_CHANNEL, strings.incomingTitle, NotificationManager.IMPORTANCE_HIGH))
        }
    }
}
