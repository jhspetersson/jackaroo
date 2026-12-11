package jackaroo.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import jackaroo.server.GameServer

/** Foreground service that keeps the game server alive while the phone's screen is off. */
class ServerService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val port = intent?.getIntExtra(EXTRA_PORT, 8080) ?: 8080
        val dev = intent?.getBooleanExtra(EXTRA_DEV, false) ?: false
        val humans = intent?.getIntExtra(EXTRA_HUMANS, 1) ?: 1
        val together = intent?.getBooleanExtra(EXTRA_TOGETHER, true) ?: true

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Game server", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Jackaroo server is running")
            .setContentText("Port $port" + if (dev) " · developer mode" else "")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, notification)

        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jackaroo:server").apply { acquire() }
        }

        Thread {
            synchronized(LOCK) {
                server?.stop()
                server = null
                try {
                    val s = GameServer(port, dev, humans, together) { Log.i(TAG, it) }
                    s.start()
                    server = s
                    addresses = GameServer.localAddresses()
                    error = null
                } catch (e: Exception) {
                    Log.e(TAG, "Server failed to start", e)
                    error = "Could not start on port $port: ${e.message}"
                }
            }
            onChange?.invoke()
            if (error != null) stopSelf()
        }.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Thread { synchronized(LOCK) { server?.stop(); server = null }; onChange?.invoke() }.start()
        wakeLock?.release()
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val TAG = "Jackaroo"
        const val CHANNEL = "server"
        const val ACTION_STOP = "jackaroo.STOP"
        const val EXTRA_PORT = "port"
        const val EXTRA_DEV = "dev"
        const val EXTRA_HUMANS = "humans"
        const val EXTRA_TOGETHER = "together"
        private val LOCK = Any()

        @Volatile var server: GameServer? = null
        @Volatile var addresses: List<String> = emptyList()
        @Volatile var error: String? = null
        @Volatile var onChange: (() -> Unit)? = null
    }
}
