package dev.freio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Mantém o motor rodando com o app fechado. */
class EngineService : Service() {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private lateinit var wakeLock: PowerManager.WakeLock
    private var connected = true
    private var downSince = 0L
    private var warned = false
    private var seenReady = false
    private var lost = false
    private var rounds = 0

    // Com a tela apagada, segura a CPU só até os tempos limite vencerem
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                val prefs = Prefs(context)
                val wait = listOf("background", "inactive")
                    .sumOf { prefs.int(it, 5).coerceIn(0, 20) }
                wakeLock.acquire(minOf(wait + 1, 20) * 60_000L)
            } else if (wakeLock.isHeld) wakeLock.release()
        }
    }

    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "freio:motor")
            .apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("motor", "Motor do Exvent", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = notice(true)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
        registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })
        ShizukuLog.add(this, "Motor iniciado")
        executor.scheduleWithFixedDelay(
            {
                runCatching {
                    // Avisa na notificação quando o Shizuku cai, para não falhar calado
                    val ready = Shell.ready()
                    if (ready != connected) {
                        connected = ready
                        getSystemService(NotificationManager::class.java).notify(1, notice(ready))
                    }
                    watch(ready)
                    track(ready)
                    // Tela apagada: os limites são de minutos, basta olhar a cada 15 s
                    val awake = getSystemService(PowerManager::class.java).isInteractive
                    if (awake || rounds++ % 5 == 0) Engine.tick(applicationContext)
                }
            }, 1, 3, TimeUnit.SECONDS
        )
    }

    private fun track(ready: Boolean) {
        if (ready) {
            if (lost) {
                ShizukuLog.add(this, "Shizuku voltou")
                ShizukuLog.captureCause(this)
            }
            seenReady = true
            lost = false
        } else if (seenReady && !lost) {
            lost = true
            ShizukuLog.add(this, "Shizuku caiu")
        }
    }

    /** Só avisa depois de um minuto fora: logo após ligar o celular ele ainda está subindo. */
    private fun watch(ready: Boolean) {
        if (ready) {
            if (warned) Alerts.shizukuBack(this)
            downSince = 0
            warned = false
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (downSince == 0L) downSince = now
        if (!warned && now - downSince > 60_000 && Prefs(this).flag("alertShizuku", true)) {
            Alerts.shizukuDown(this)
            warned = true
        }
    }

    private fun notice(ready: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "motor")
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (ready) "Exvent ativo" else "Exvent parado: inicie o Shizuku")
            .setContentIntent(open)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        executor.shutdownNow()
        unregisterReceiver(screen)
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED &&
            prefs.flag("enabled", true) && prefs.list.isNotEmpty()
        ) context.startForegroundService(Intent(context, EngineService::class.java))
    }
}
