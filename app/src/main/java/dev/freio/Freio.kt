package dev.freio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import android.provider.AlarmClock
import android.provider.Telephony
import android.telecom.TelecomManager
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku

val userId: Int get() = Process.myUid() / 100_000

class Prefs(context: Context) {
    private val p = context.getSharedPreferences("freio", Context.MODE_PRIVATE)

    fun set(key: String): Set<String> = p.getStringSet(key, emptySet())!!.toSet()
    fun put(key: String, value: Set<String>) = p.edit().putStringSet(key, value).apply()
    fun flag(key: String, default: Boolean) = p.getBoolean(key, default)
    fun put(key: String, value: Boolean) = p.edit().putBoolean(key, value).apply()
    fun int(key: String, default: Int) = p.getInt(key, default)
    fun put(key: String, value: Int) = p.edit().putInt(key, value).apply()
    fun text(key: String) = p.getString(key, "")!!
    fun put(key: String, value: String) = p.edit().putString(key, value).apply()

    /** Lista Freio. A chave "selected" vem das versões anteriores. */
    val list get() = set("selected")
    val method get() = Method.entries[int("method", 0)]

    fun minutes(key: String, default: Int): Long =
        int(key, default).let { if (it < 0) NEVER else it * 60_000L }

    fun toJson(protected: Set<String>): String = JSONObject()
        .put("enabled", flag("enabled", true))
        .put("method", method.name)
        .put("background", minutes("background", 5))
        .put("inactive", minutes("inactive", 5))
        .put("noActivity", flag("noActivity", true))
        .put("music", flag("music", true))
        .put("autoAggressive", flag("autoAggressive", false))
        .put("user", userId)
        .put("list", JSONArray(list.toList()))
        .put("sync", JSONArray(set("sync").toList()))
        .put("aggressive", JSONArray(set("aggressive").toList()))
        .put("protected", JSONArray(protected.toList()))
        .toString()
}

data class Proc(val count: Int, val time: String, val rssKb: Long, val adj: Int)

data class Snapshot(
    val running: Map<String, Proc>, val front: Set<String>, val playing: Set<String>,
    val services: Set<String>, val whitelist: Set<String>
)

object ShizukuShell {
    private var pending: CompletableDeferred<IShell>? = null
    private var configured: IBinder? = null
    private val appOpsLock = Mutex()

    /** Motivo da última falha, para o Diagnóstico. */
    var lastError = "nenhum"
        private set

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
        @Suppress("DEPRECATION")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShellService::class.java.name)
        ).daemon(true).processNameSuffix("shell").tag("shell").version(version)
        var d = pending
        if (d == null) {
            d = CompletableDeferred()
            pending = d
            runCatching { Shizuku.bindUserService(args, connection) }.onFailure {
                lastError = "bindUserService: $it"
                pending = null
                return null
            }
        }
        val shell = withTimeoutOrNull(20_000) { d.await() }
        if (shell == null) {
            lastError = "o serviço não respondeu em 20 s"
            pending = null
            // Descarta um serviço travado para a próxima tentativa começar do zero
            runCatching { Shizuku.unbindUserService(args, connection, true) }
            return null
        }
        // Um serviço novo (ou reiniciado) começa sem regras
        if (shell.asBinder() != configured) configure(context, shell)
        return shell
    }

    private suspend fun configure(context: Context, shell: IShell) {
        val json = Prefs(context).toJson(protectedPackages(context))
        withContext(Dispatchers.IO) {
            runCatching { shell.configure(json) }.onSuccess { configured = shell.asBinder() }
        }
    }

    private suspend fun <T> call(context: Context, block: (IShell) -> T): T? =
        withContext(Dispatchers.Main) {
            val shell = get(context.applicationContext) ?: return@withContext null
            withContext(Dispatchers.IO) {
                runCatching { block(shell) }.onFailure { lastError = "chamada: $it" }.getOrNull()
            }
        }

    /** Envia as regras atuais ao motor. */
    suspend fun sync(context: Context) {
        withContext(Dispatchers.Main) {
            get(context.applicationContext)?.let { configure(context, it) }
        }
        reconcileAppOps(context)
    }

    suspend fun brake(context: Context): Int? = call(context) { it.brake() }?.takeIf { it >= 0 }

    /** Deixa as restrições de app ops iguais à lista, mesmo que a tela feche no meio. */
    private suspend fun reconcileAppOps(context: Context) = withContext(NonCancellable) {
        appOpsLock.withLock {
            val prefs = Prefs(context)
            val wanted = if (prefs.flag("appOps", false) && prefs.flag("enabled", true)) {
                prefs.list - prefs.set("sync") - protectedPackages(context)
            } else emptySet()
            val applied = prefs.set("restricted")
            (applied - wanted).forEach {
                if (restrict(context, it, false)) prefs.put("restricted", prefs.set("restricted") - it)
            }
            (wanted - applied).forEach {
                if (restrict(context, it, true)) prefs.put("restricted", prefs.set("restricted") + it)
            }
        }
    }

    private suspend fun restrict(context: Context, pkg: String, on: Boolean): Boolean =
        listOf("RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND").map {
            run(context, "cmd", "appops", "set", "--user", userId.toString(), pkg, it,
                if (on) "ignore" else "allow")?.first == 0
        }.all { it }

    /** Devolve (código de saída, texto), ou null sem Shizuku. */
    suspend fun run(context: Context, vararg cmd: String): Pair<Int, String>? {
        val raw = call(context) { it.run(arrayOf(*cmd)) } ?: return null
        return (raw.substringBefore('\n').toIntOrNull() ?: -1) to raw.substringAfter('\n')
    }

    suspend fun log(context: Context): String? = call(context) { it.log() }

    suspend fun snapshot(context: Context): Snapshot? = call(context) { shell ->
        val o = JSONObject(shell.snapshot())
        fun set(name: String): Set<String> {
            val a = o.getJSONArray(name)
            return (0 until a.length()).map { a.getString(it) }.toSet()
        }
        val array = o.getJSONArray("procs")
        val running = (0 until array.length()).map { array.getJSONArray(it) }
            .groupBy { it.getString(0) }
            .mapValues { (_, list) ->
                val oldest = list.map { it.getString(1) }
                    .maxWith(compareBy<String> { it.length }.thenBy { it })
                Proc(
                    list.size, oldest, list.sumOf { it.getLong(2) },
                    list.minOf { it.getInt(3) }
                )
            }
        Snapshot(running, set("front"), set("playing"), set("services"), set("white"))
    }
}

/** Nunca são freados nem desativados. */
fun protectedPackages(context: Context): Set<String> {
    val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val launcher = context.packageManager
        .resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val keyboard = Settings.Secure
        .getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ?.substringBefore('/')
    val accessibility = Settings.Secure
        .getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty().split(':').filter { it.isNotBlank() }.map { it.substringBefore('/') }
    val dialer = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
    val sms = Telephony.Sms.getDefaultSmsPackage(context)
    val clock = context.packageManager
        .resolveActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName
    return setOfNotNull(
        dialer, sms, clock,
        context.packageName, "moe.shizuku.privileged.api", launcher, keyboard,
        "android", "com.android.systemui", "com.android.settings", "com.android.phone",
        "com.google.android.gms"
    ) + accessibility
}
