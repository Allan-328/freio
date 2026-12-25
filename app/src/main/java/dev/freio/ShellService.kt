package dev.freio

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Roda no processo do Shizuku (shell ou root), como daemon: o motor continua
 * agindo mesmo com o app fechado, até reiniciar o celular ou parar o Shizuku.
 */
class ShellService : IShell.Stub() {
    private class Config(
        val enabled: Boolean, val rules: Rules, val user: Int, val list: Set<String>,
        val sync: Set<String>, val aggressive: Set<String>, val protected: Set<String>
    )

    @Volatile private var config: Config? = null
    private val states = HashMap<String, State>()
    private var lastRecents: Set<String>? = null
    private val history = ArrayDeque<String>()

    init {
        Executors.newSingleThreadScheduledExecutor().scheduleWithFixedDelay(
            { runCatching { tick() }.onFailure { note("Erro no motor: ${it.message}") } },
            5, 5, TimeUnit.SECONDS
        )
    }

    override fun destroy() { exitProcess(0) }

    override fun configure(json: String) {
        val o = JSONObject(json)
        fun set(name: String): Set<String> {
            val a = o.getJSONArray(name)
            return (0 until a.length()).map { a.getString(it) }.toSet()
        }
        config = Config(
            o.getBoolean("enabled"),
            Rules(
                Method.valueOf(o.getString("method")),
                o.getLong("background"), o.getLong("inactive"),
                o.getBoolean("noActivity"), o.getBoolean("music"),
                o.getBoolean("autoAggressive")
            ),
            o.getInt("user"), set("list"), set("sync"), set("aggressive"), set("protected")
        )
    }

    /** Só consulta o que é caro quando há algum app da lista em segundo plano. */
    private fun tick() {
        val c = config ?: return
        if (!c.enabled || c.list.isEmpty()) {
            states.clear()
            lastRecents = null
            return
        }
        val (front, withActivity) =
            Parse.activities(out("dumpsys", "activity", "activities")) ?: return
        val running = processes().map { it.pkg }.toSet()
        val recents = Parse.recents(out("dumpsys", "activity", "recents"))
        val before = lastRecents
        val swiped = if (recents != null && before != null) before - recents else emptySet()
        lastRecents = recents

        val targets = c.list - c.protected
        states.keys.retainAll(targets)
        val candidates = targets.filter { it in running && it !in front }.toSet()
        var playing = emptySet<String>()
        var sessions = emptySet<String>()
        var notified = emptySet<String>()
        var services = emptySet<String>()
        if (candidates.isNotEmpty()) {
            val media = Parse.media(out("dumpsys", "media_session"))
            playing = media.first
            sessions = media.second
            notified = Parse.notifications(out("cmd", "notification", "list"))
            services = Parse.foregroundServices(out("dumpsys", "activity", "services"))
        }

        val now = SystemClock.elapsedRealtime()
        for (pkg in targets) {
            val facts = Facts(
                running = pkg in running, foreground = pkg in front,
                hasActivity = pkg in withActivity, swiped = pkg in swiped,
                playing = pkg in playing, mediaSession = pkg in sessions,
                notification = pkg in notified, foregroundService = pkg in services,
                allowSync = pkg in c.sync, aggressive = pkg in c.aggressive
            )
            val (action, state) = decide(now, c.rules, facts, states[pkg] ?: State())
            states[pkg] = state
            val user = c.user.toString()
            when (action) {
                Action.STANDBY -> {
                    val ok = exec(arrayOf("am", "set-inactive", "--user", user, pkg, "true")).first
                    note("Standby: $pkg" + if (ok == 0) "" else " (falhou)")
                }
                Action.STOP -> {
                    val ok = exec(arrayOf("am", "force-stop", "--user", user, pkg)).first
                    note("Parada forçada: $pkg" + if (ok == 0) "" else " (falhou)")
                }
                Action.NONE -> Unit
            }
        }
    }

    override fun snapshot(): String {
        val activities = Parse.activities(out("dumpsys", "activity", "activities"))
        val media = Parse.media(out("dumpsys", "media_session"))
        val procs = JSONArray()
        processes().forEach {
            // Só processos de apps (nomes com ponto) interessam à interface
            if ('.' !in it.pkg && it.pkg != "system") return@forEach
            val adj = runCatching {
                File("/proc/${it.pid}/oom_score_adj").readText().trim().toInt()
            }.getOrDefault(0)
            procs.put(JSONArray().put(it.pkg).put(it.etime).put(it.rssKb).put(adj))
        }
        return JSONObject()
            .put("front", JSONArray(activities?.first.orEmpty().toList()))
            .put("procs", procs)
            .put("playing", JSONArray(media.first.toList()))
            .put("services", JSONArray(
                Parse.foregroundServices(out("dumpsys", "activity", "services")).toList()
            ))
            .put("white", JSONArray(
                Parse.batteryWhitelist(out("cmd", "deviceidle", "whitelist")).toList()
            ))
            .toString()
    }

    /** Primeira linha: código de saída. Depois, a saída (limitada pelo Binder). */
    override fun run(cmd: Array<String>): String {
        val (code, text) = exec(cmd)
        return "$code\n${text.take(100_000)}"
    }

    override fun log(): String = synchronized(history) { history.joinToString("\n") }

    private fun note(text: String) = synchronized(history) {
        history.addFirst(SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date()) + "  " + text)
        while (history.size > 200) history.removeLast()
    }

    private fun processes() = Parse.processes(out("ps", "-A", "-w", "-o", "PID,ETIME,RSS,NAME"))

    private fun out(vararg cmd: String) = exec(arrayOf(*cmd)).second

    private fun exec(cmd: Array<String>): Pair<Int, String> = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val buffer = StringBuffer()
        val reader = thread {
            runCatching {
                p.inputStream.bufferedReader().forEachLine {
                    if (buffer.length < 4_000_000) buffer.appendLine(it)
                }
            }
        }
        val done = p.waitFor(20, TimeUnit.SECONDS)
        if (!done) p.destroyForcibly()
        reader.join(1_000)
        (if (done) p.exitValue() else -1) to buffer.toString()
    }.getOrElse { -1 to (it.message ?: "erro") }
}
