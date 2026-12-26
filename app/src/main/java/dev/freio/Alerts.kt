package dev.freio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/** Os avisos que pedem atenção, separados da notificação fixa do motor. */
object Alerts {
    private const val CHANNEL = "avisos"
    private const val SHIZUKU = 2
    private const val COMEBACK = 3

    private fun manager(context: Context) =
        context.getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(
                NotificationChannel(CHANNEL, "Avisos", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

    private fun builder(context: Context, title: String, text: String) =
        Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)

    private fun openApp(context: Context, page: String?) = PendingIntent.getActivity(
        context, if (page == null) 0 else 1,
        Intent(context, MainActivity::class.java).putExtra("page", page)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun shizukuDown(context: Context) {
        val shizuku = context.packageManager
            .getLaunchIntentForPackage("moe.shizuku.privileged.api")
        val open = if (shizuku == null) openApp(context, null)
        else PendingIntent.getActivity(context, 2, shizuku, PendingIntent.FLAG_IMMUTABLE)
        manager(context).notify(
            SHIZUKU,
            builder(
                context, "O Exvent parou de funcionar",
                "O Shizuku não está rodando. Toque para abrir o Shizuku e iniciar o serviço."
            ).setContentIntent(open).build()
        )
    }

    fun shizukuBack(context: Context) = manager(context).cancel(SHIZUKU)

    fun comeback(context: Context, pkg: String, times: Int) {
        val name = appLabel(context, pkg)
        val remove = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, AlertReceiver::class.java).setData(Uri.parse("package:$pkg")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val icon = Icon.createWithResource(context, R.drawable.ic_notification)
        manager(context).notify(
            pkg, COMEBACK,
            builder(
                context, "$name insiste em voltar",
                "Fechado $times vezes na última hora sem você abrir. Fechar e reabrir " +
                    "toda hora gasta bateria: talvez seja melhor tirar da lista."
            )
                .setContentIntent(openApp(context, "history"))
                .addAction(Notification.Action.Builder(icon, "Tirar da lista", remove).build())
                .build()
        )
    }

    fun dismissComeback(context: Context, pkg: String) = manager(context).cancel(pkg, COMEBACK)
}

class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.data?.schemeSpecificPart ?: return
        val app = context.applicationContext
        val prefs = Prefs(app)
        prefs.put("selected", prefs.list - pkg)
        Engine.note(app, "Tirado da lista pelo aviso: $pkg")
        Alerts.dismissComeback(app, pkg)
        // Atualiza o motor e as restrições mesmo com a tela fechada
        val pending = goAsync()
        MainScope().launch {
            try {
                ShizukuShell.sync(app)
            } finally {
                pending.finish()
            }
        }
    }
}
