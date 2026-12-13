package dev.calltranslate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo

/**
 * Receives the 6-digit code typed into the notification (Settings hides overlays, and leaving the
 * pairing dialog closes it, so the code goes in through the notification shade, as in JemRec),
 * pairs, and starts the helper.
 */
class PairingService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTE_ID, note(this, "Pairing…", withInput = false), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        val code = intent?.let { RemoteInput.getResultsFromIntent(it) }?.getCharSequence(KEY_CODE)?.toString()?.trim()
        if (code.isNullOrEmpty()) {
            finish("No code entered.")
            return START_NOT_STICKY
        }
        Thread {
            val msg = try {
                AdbSelf.pair(this, code)
                "Paired. " + AdbSelf.startHelper(this)
            } catch (e: Exception) {
                "Pairing failed: ${e.message}"
            }
            finish(msg)
        }.start()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = finish("Pairing took too long. Try again.") // shortService limit

    private fun finish(msg: String) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(NOTE_ID, note(this, msg, withInput = msg.startsWith("Pairing failed")))
        stopSelf()
    }

    companion object {
        private const val CHANNEL = "pairing"
        private const val NOTE_ID = 1
        private const val KEY_CODE = "code"

        /** Posts the notification with the "Enter code" field. */
        fun showCodeInput(ctx: Context) =
            ctx.getSystemService(NotificationManager::class.java)
                .notify(NOTE_ID, note(ctx, "Open Wireless debugging → Pair device with pairing code, then enter the code here.", withInput = true))

        private fun note(ctx: Context, text: String, withInput: Boolean): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
            val b = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("Call Translate pairing")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
            if (withInput) {
                // MUTABLE: the system must be able to add the typed text to the intent.
                val pi = PendingIntent.getForegroundService(
                    ctx, 0, Intent(ctx, PairingService::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val input = RemoteInput.Builder(KEY_CODE).setLabel("6-digit code").build()
                b.addAction(Notification.Action.Builder(null, "Enter code", pi).addRemoteInput(input).build())
            }
            return b.build()
        }
    }
}
