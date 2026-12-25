package dev.freio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

enum class Mode { STOP, STANDBY }

data class Proc(val count: Int, val time: String)
data class Snapshot(val running: Map<String, Proc>, val foreground: String)

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("freio", Context.MODE_PRIVATE)
    var selected: Set<String>
        get() = p.getStringSet("selected", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("selected", v).apply()
    var mode: Mode
        get() = if (p.getBoolean("standby", false)) Mode.STANDBY else Mode.STOP
        set(v) = p.edit().putBoolean("standby", v == Mode.STANDBY).apply()
    var auto: Boolean
        get() = p.getBoolean("auto", false)
        set(v) = p.edit().putBoolean("auto", v).apply()
}

object ShizukuShell {
    private var pending: CompletableDeferred<IShell>? = null

    fun ready(): Boolean = Shizuku.pingBinder() && !Shizuku.isPreV11() &&
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            pending?.complete(IShell.Stub.asInterface(binder))
        }
        override fun onServiceDisconnected(name: ComponentName) { pending = null }
    }

    /** Deve ser chamada na main thread. */
    private suspend fun get(context: Context): IShell? {
        if (!ready()) return null
        pending?.let { d ->
            if (d.isCompleted && !d.await().asBinder().pingBinder()) pending = null
        }
        val d = pending ?: CompletableDeferred<IShell>().also {
            pending = it
            val args = Shizuku.UserServiceArgs(
                ComponentName(context.packageName, ShellService::class.java.name)
            ).daemon(false).processNameSuffix("shell").tag("shell").version(2)
            Shizuku.bindUserService(args, connection)
        }
        return withTimeoutOrNull(5_000) { d.await() }.also { if (it == null) pending = null }
    }

    /** Processos por pacote e o app em primeiro plano; null sem Shizuku. */
    suspend fun snapshot(context: Context): Snapshot? = withContext(Dispatchers.Main) {
        val shell = get(context) ?: return@withContext null
        withContext(Dispatchers.IO) {
            runCatching {
                val running = shell.processes().lineSequence()
                    .mapNotNull { line ->
                        val parts = line.trim().split(Regex("\\s+"), limit = 2)
                        if (parts.size < 2 || !parts[0].first().isDigit()) null
                        else parts[1].substringBefore(':') to parts[0]
                    }
                    .groupBy({ it.first }, { it.second })
                    // ETIME: o mais longo é o de mais caracteres e maior valor
                    .mapValues { (_, t) ->
                        Proc(t.size, t.maxWith(compareBy<String> { it.length }.thenBy { it }))
                    }
                Snapshot(running, shell.foreground())
            }.getOrNull()
        }
    }

    /** Aplica a ação e devolve quantos apps deram certo, ou null sem Shizuku. */
    suspend fun apply(context: Context, packages: Set<String>, mode: Mode): Int? =
        withContext(Dispatchers.Main) {
            val shell = get(context) ?: return@withContext null
            val safe = packages - protectedPackages(context)
            val user = Process.myUid() / 100_000
            withContext(Dispatchers.IO) {
                safe.count { pkg ->
                    runCatching {
                        if (mode == Mode.STOP) shell.forceStop(pkg, user)
                        else shell.standby(pkg, user)
                    }.getOrDefault(false)
                }
            }
        }
}

/** Nunca são parados: o próprio app, o Shizuku, o launcher e o teclado atuais. */
fun protectedPackages(context: Context): Set<String> {
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val launcher = context.packageManager
        .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val keyboard = Settings.Secure
        .getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ?.substringBefore('/')
    return setOfNotNull(
        context.packageName, "moe.shizuku.privileged.api", launcher, keyboard,
        "android", "com.android.systemui", "com.android.settings", "com.android.phone",
        "com.google.android.gms"
    )
}
