package dev.freio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.*

class ScreenOffService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            job?.cancel()
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            val lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "freio:screenoff")
            lock.acquire(60_000)
            job = scope.launch {
                try {
                    delay(30_000) // tolerância para quem só apagou a tela por um instante
                    val prefs = Prefs(this@ScreenOffService)
                    ShizukuShell.apply(this@ScreenOffService, prefs.selected, prefs.mode)
                } finally {
                    if (lock.isHeld) lock.release()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("auto", "Freio automático", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = Notification.Builder(this, "auto")
            .setSmallIcon(R.drawable.ic_fg)
            .setContentTitle("Freio ativo")
            .setContentText("Age 30 s depois de a tela apagar")
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterReceiver(receiver)
        scope.cancel()
        super.onDestroy()
    }
}
