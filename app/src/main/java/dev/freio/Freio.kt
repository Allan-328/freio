package dev.freio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
}

data class Proc(val count: Int, val startedAt: Long, val rssKb: Long, val adj: Int)

data class Snapshot(
    val running: Map<String, Proc>, val front: Set<String>, val playing: Set<String>,
    val services: Set<String>, val whitelist: Set<String>
)

/** Versão suspensa do Shell e do Engine, para a interface. */
object ShizukuShell {
    private val appOpsLock = Mutex()

    fun ready() = Shell.ready()

    /** Liga ou desliga o motor conforme as definições. */
    suspend fun sync(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val service = Intent(app, EngineService::class.java)
        if (prefs.flag("enabled", true) && prefs.list.isNotEmpty()) {
            runCatching { app.startForegroundService(service) }
                .onFailure { Engine.note(app, "Motor não iniciou: $it") }
            // Sem isso o Android pode matar o motor em segundo plano
            run(app, "cmd", "deviceidle", "whitelist", "+" + app.packageName)
        } else app.stopService(service)
        reconcileAppOps(app)
    }

    /** Devolve (código de saída, texto), ou null sem Shizuku. */
    suspend fun run(context: Context, vararg cmd: String): Pair<Int, String>? =
        if (!ready()) null else withContext(Dispatchers.IO) { Shell.exec(*cmd) }

    suspend fun brake(context: Context): Int? = if (!ready()) null else
        withContext(Dispatchers.IO) { Engine.brake(context.applicationContext) }.takeIf { it >= 0 }

    suspend fun snapshot(context: Context): Snapshot? = if (!ready()) null else
        withContext(Dispatchers.IO) {
            runCatching {
                coroutineScope {
                    fun out(vararg cmd: String) = async { Shell.exec(*cmd).second }
                    val processes = async { Engine.processes() }
                    val activities = out("dumpsys", "activity", "activities")
                    val media = out("dumpsys", "media_session")
                    val services = out("dumpsys", "activity", "services")
                    val white = out("cmd", "deviceidle", "whitelist")
                    val now = SystemClock.elapsedRealtime()
                    val running = processes.await().groupBy { it.pkg }.mapValues { (_, list) ->
                        Proc(
                            list.size, now - list.maxOf { etimeMs(it.etime) },
                            list.sumOf { it.rssKb }, list.minOf { it.adj }
                        )
                    }
                    Snapshot(
                        running,
                        Parse.activities(activities.await(), userId)?.first.orEmpty(),
                        Parse.media(media.await()).first,
                        Parse.foregroundServices(services.await()),
                        Parse.batteryWhitelist(white.await())
                    )
                }
            }.getOrNull()
        }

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
    ) + accessibility + providers(context)
}

/** Fornecedores de dados do Android (contatos, downloads...) não são apps para fechar. */
private fun providers(context: Context): List<String> = providerCache
    ?: context.packageManager.getInstalledPackages(0).map { it.packageName }
        .filter { it.startsWith("com.android.providers.") }
        .also { providerCache = it }

// Só mudam com atualização do sistema, e o motor consulta isso a cada rodada
@Volatile private var providerCache: List<String>? = null
