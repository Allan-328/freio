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
    private var lastFront = emptySet<String>()
    private var lastError = ""
    private val history = ArrayDeque<String>()

    init {
        Executors.newSingleThreadScheduledExecutor().scheduleWithFixedDelay(
            { runCatching { tick() }.onFailure {
                if (it.message != lastError) note("Erro no motor: ${it.message}")
                lastError = it.message.orEmpty()
            } },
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

    /** Uma leitura que falhou nunca é tratada como "nada acontecendo". */
    private fun read(vararg cmd: String): String {
        val (code, text) = exec(arrayOf(*cmd))
        check(code == 0 && "DUMP TIMEOUT" !in text && "Permission Denial" !in text) {
            "falha ao ler ${cmd.joinToString(" ")}"
        }
        return text
    }

    /** O que se sabe de cada app da lista. Lança exceção se algo não puder ser lido. */
    private fun gather(c: Config): Map<String, Facts> {
        val (resumed, withActivity) = checkNotNull(
            Parse.activities(read("dumpsys", "activity", "activities"), c.user)
        ) { "formato de atividades não reconhecido" }
        // Com a tela apagada nada está "resumed": mantém o último app aberto
        val front = resumed.ifEmpty { lastFront }
        lastFront = front
        val running = processes(c.user).map { it.pkg }.toSet()
        check(running.isNotEmpty()) { "lista de processos vazia" }
        val recents = Parse.recents(read("dumpsys", "activity", "recents"))
        val before = lastRecents
        val swiped = if (recents != null && before != null) before - recents else emptySet()

        val targets = c.list - c.protected
        var playing = emptySet<String>()
        var sessions = emptySet<String>()
        var notified = emptySet<String>()
        var services = emptySet<String>()
        if (targets.any { it in running && it !in front }) {
            val media = Parse.media(read("dumpsys", "media_session"))
            playing = media.first
            sessions = media.second
            notified = Parse.notifications(read("cmd", "notification", "list"))
            services = Parse.foregroundServices(read("dumpsys", "activity", "services"))
        }
        lastRecents = recents

        return targets.associateWith { pkg ->
            Facts(
                running = pkg in running, foreground = pkg in front,
                hasActivity = pkg in withActivity, swiped = pkg in swiped,
                playing = pkg in playing, mediaSession = pkg in sessions,
                notification = pkg in notified, foregroundService = pkg in services,
                allowSync = pkg in c.sync, aggressive = pkg in c.aggressive
            )
        }
    }

    @Synchronized
    private fun tick() {
        val c = config ?: return
        if (!c.enabled || c.list.isEmpty()) {
            states.clear()
            lastRecents = null
            return
        }
        val facts = gather(c)
        lastError = ""
        states.keys.retainAll(facts.keys)
        val now = SystemClock.elapsedRealtime()
        facts.forEach { (pkg, f) ->
            val (action, state) = decide(now, c.rules, f, states[pkg] ?: State())
            states[pkg] = state
            perform(c, pkg, action)
        }
    }

    private fun perform(c: Config, pkg: String, action: Action): Boolean {
        val user = c.user.toString()
        val (name, cmd) = when (action) {
            Action.STANDBY -> "Standby" to arrayOf("am", "set-inactive", "--user", user, pkg, "true")
            Action.STOP -> "Parada forçada" to arrayOf("am", "force-stop", "--user", user, pkg)
            Action.NONE -> return false
        }
        val ok = exec(cmd).first == 0
        note("$name: $pkg" + if (ok) "" else " (falhou)")
        return ok
    }

    /** "Frear agora": sem esperar os tempos, mas com as mesmas proteções. */
    @Synchronized
    override fun brake(): Int {
        val c = config ?: return -1
        return runCatching {
            gather(c).count { (pkg, f) ->
                val can = allowed(c.rules, f)
                val action = when {
                    !f.running -> Action.NONE
                    c.rules.method != Method.STANDBY_ONLY && can.stop -> Action.STOP
                    can.standby -> Action.STANDBY
                    else -> Action.NONE
                }
                perform(c, pkg, action)
            }
        }.getOrElse { note("Erro: ${it.message}"); -1 }
    }

    override fun snapshot(): String {
        val activities = Parse.activities(out("dumpsys", "activity", "activities"), config?.user ?: 0)
        val media = Parse.media(out("dumpsys", "media_session"))
        val procs = JSONArray()
        processes(config?.user ?: 0).forEach {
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

    private fun processes(user: Int) =
        Parse.processes(out("ps", "-A", "-w", "-o", "PID,UID,ETIME,RSS,NAME"), user)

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
