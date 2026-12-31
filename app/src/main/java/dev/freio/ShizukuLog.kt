package dev.freio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro das quedas do Shizuku. Fica separado do registro geral, que as paradas
 * forçadas enchem em um ou dois dias.
 */
object ShizukuLog {
    fun add(context: Context, what: String) {
        val prefs = Prefs(context)
        val now = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "$now  $what | ${phoneState(context)}"
        prefs.put("shizukuLog", (listOf(line) + prefs.text("shizukuLog").lines())
            .filter { it.isNotBlank() }.take(60).joinToString("\n"))
    }

    /** Chamar fora da main thread, com o Shizuku de volta: o logcat ainda pode ter a causa. */
    fun captureCause(context: Context) {
        val (_, text) = Shell.exec(
            "sh", "-c",
            "logcat -d -b main,system,crash -t 20000 | grep -iE " +
                "'shizuku|adbd|AdbDebugging|UsbDeviceManager' | tail -n 60"
        )
        Prefs(context).put("shizukuCause", text.take(12_000))
    }

    private fun phoneState(context: Context): String {
        fun read(value: () -> String) = runCatching(value).getOrDefault("?")
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val power = read {
            when (battery!!.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)) {
                0 -> "sem carregar"
                BatteryManager.BATTERY_PLUGGED_AC -> "na tomada"
                BatteryManager.BATTERY_PLUGGED_USB -> "no cabo USB"
                else -> "carregando"
            }
        }
        val level = read { "${battery!!.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)}%" }
        val screen = read {
            if (context.getSystemService(PowerManager::class.java).isInteractive) "tela ligada"
            else "tela apagada"
        }
        val wifi = read {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val on = manager.getNetworkCapabilities(manager.activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            if (on) "com Wi-Fi" else "sem Wi-Fi"
        }
        fun setting(name: String) =
            read { Settings.Global.getInt(context.contentResolver, name).toString() }
        return "$power $level, $screen, $wifi, depuração usb=${setting("adb_enabled")} " +
            "sem fio=${setting("adb_wifi_enabled")}, " +
            "celular ligado há ${SystemClock.elapsedRealtime() / 60_000} min"
    }
}
