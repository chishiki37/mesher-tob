package app.hermes.android.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.hermes.android.R

/**
 * Keeps Hermes running while the browser is in front for sign-in.
 *
 * The browser finishes sign-in by loading `http://127.0.0.1:<port>/callback`, which the app answers
 * from a loopback socket. With the browser in front the app is in the background, and Android
 * (Samsung especially) freezes background apps after a few seconds, so the browser's request hangs
 * and ends in ERR_CONNECTION_TIMED_OUT. A short foreground service keeps the process unfrozen.
 * It runs only between opening the browser and the code arriving, and at most 3 minutes.
 */
class SignInKeepAlive : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sign-in", NotificationManager.IMPORTANCE_LOW))
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Signing in to Hermes")
            .setContentText("Finish signing in in the browser.")
            .setOngoing(true)
            .setSilent(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
        try {
            ServiceCompat.startForeground(this, ID, notification, type)
        } catch (_: Exception) {
            // Not allowed right now (e.g. started from the background): sign-in still tries without it.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    // A short service must stop when its 3 minutes are up, or Android treats the app as not responding.
    override fun onTimeout(startId: Int) { stopSelf() }
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    companion object {
        private const val CHANNEL = "sign-in"
        private const val ID = 4242

        fun start(context: Context) {
            try { context.startService(Intent(context, SignInKeepAlive::class.java)) } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, SignInKeepAlive::class.java)) } catch (_: Exception) {}
        }
    }
}
