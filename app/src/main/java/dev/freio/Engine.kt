package dev.freio

import android.content.Context
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Lê o estado do sistema e aplica as regras. Todas as chamadas bloqueiam. */
object Engine {
    private val states = HashMap<String, State>()
    private var lastRecents: Set<String>? = null
    private var lastFront = emptySet<String>()
    private var lastError = ""

    /** Lido pela interface, que roda no mesmo processo. */
    @Volatile var status: Map<String, Status> = emptyMap()
        private set

    private class Config(context: Context) {
        val prefs = Prefs(context)
        val enabled = prefs.flag("enabled", true)
        val rules = Rules(
            prefs.method, prefs.minutes("background", 5), prefs.minutes("inactive", 5),
            prefs.flag("noActivity", true), prefs.flag("music", true),
            prefs.flag("autoAggressive", false)
        )
        val targets = prefs.list - protectedPackages(context)
        val sync = prefs.set("sync")
        val aggressive = prefs.set("aggressive")
    }

    /** Uma leitura que falhou nunca é tratada como "nada acontecendo". */
    private fun read(vararg cmd: String): String {
        val (code, text) = Shell.exec(*cmd)
        check(code == 0 && "DUMP TIMEOUT" !in text && "Permission Denial" !in text) {
            "falha ao ler ${cmd.joinToString(" ")}: ${text.take(150)}"
        }
        return text
    }

    fun processes(): List<PsLine> {
        val all = Parse.processes(read("ps", "-A", "-w", "-o", "PID,UID,ETIME,RSS,NAME"), userId)
        // O grep devolve erro quando algum processo some no meio; a saída continua válida
        val adj = Parse.adj(Shell.exec("sh", "-c", "grep . /proc/[0-9]*/oom_score_adj 2>/dev/null").second)
        return all.map { it.copy(adj = adj[it.pid] ?: 0) }
    }

    private fun gather(c: Config): Map<String, Facts> {
        val running = Parse.processes(
            read("ps", "-A", "-w", "-o", "PID,UID,ETIME,RSS,NAME"), userId
        ).map { it.pkg }.toSet()
        check(running.isNotEmpty()) { "lista de processos vazia" }
        // Nada da lista rodando: não há o que decidir, então poupa as outras leituras
        if (c.targets.none { it in running }) {
            lastFront = emptySet()
            lastRecents = null
            return c.targets.associateWith { Facts(running = false) }
        }
        val (resumed, withActivity) = checkNotNull(
            Parse.activities(read("dumpsys", "activity", "activities"), userId)
        ) { "formato de atividades não reconhecido" }
        // Com a tela apagada nada está "resumed": mantém o último app aberto
        val front = resumed.ifEmpty { lastFront }
        lastFront = front
        val recents = Parse.recents(read("dumpsys", "activity", "recents"))
        val before = lastRecents
        val swiped = if (recents != null && before != null) before - recents else emptySet()

        var playing = emptySet<String>()
        var sessions = emptySet<String>()
        var notified = emptySet<String>()
        var services = emptySet<String>()
        if (c.targets.any { it in running && it !in front }) {
            val media = Parse.media(read("dumpsys", "media_session"))
            playing = media.first
            sessions = media.second
            notified = Parse.notifications(read("cmd", "notification", "list"))
            services = Parse.foregroundServices(read("dumpsys", "activity", "services"))
        }
        lastRecents = recents

        return c.targets.associateWith { pkg ->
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
    fun tick(context: Context) {
        if (!Shell.ready()) return
        val c = Config(context)
        if (!c.enabled || c.targets.isEmpty()) {
            states.clear()
            status = emptyMap()
            lastRecents = null
            return
        }
        runCatching {
            val facts = gather(c)
            lastError = ""
            states.keys.retainAll(facts.keys)
            val now = SystemClock.elapsedRealtime()
            status = facts.mapValues { (pkg, f) ->
                val before = states[pkg] ?: State()
                val (action, state) = decide(now, c.rules, f, before)
                states[pkg] = state
                perform(context, pkg, action, alone = !before.seenForeground)
                if (action == Action.STOP) Status("Fechado agora")
                else explain(now, c.rules, f, state)
            }
        }.onFailure {
            if (it.message != lastError) note(context, "Erro no motor: ${it.message}")
            lastError = it.message.orEmpty()
        }
    }

    private fun perform(
        context: Context, pkg: String, action: Action, alone: Boolean = false
    ): Boolean {
        val user = userId.toString()
        val (name, result) = when (action) {
            Action.STANDBY -> "Standby" to Shell.exec("am", "set-inactive", "--user", user, pkg, "true")
            Action.STOP -> "Parada forçada" to Shell.exec("am", "force-stop", "--user", user, pkg)
            Action.NONE -> return false
        }
        val ok = result.first == 0
        note(context, "$name: $pkg" + if (ok) "" else " (falhou)")
        if (ok) record(context, Event(System.currentTimeMillis(), pkg, action, alone))
        return ok
    }

    /** Guarda no histórico e avisa quando um app fica voltando sozinho. */
    private fun record(context: Context, event: Event) {
        val prefs = Prefs(context)
        val text = History.add(prefs.text("events"), event)
        prefs.put("events", text)
        if (!event.alone || event.action != Action.STOP || !prefs.flag("alertComeback", true)) return
        val times = History.comebacks(History.parse(text), event.pkg, event.at)
        val last = prefs.text("alert:${event.pkg}").toLongOrNull() ?: 0
        if (times >= COMEBACK_LIMIT && event.at - last > 6 * HOUR) {
            Alerts.comeback(context, event.pkg, times)
            prefs.put("alert:${event.pkg}", event.at.toString())
        }
    }

    /** "Fechar agora": sem esperar os tempos, mas com as mesmas proteções. -1 se falhar. */
    @Synchronized
    fun brake(context: Context): Int {
        val c = Config(context)
        return runCatching {
            gather(c).count { (pkg, f) ->
                val can = allowed(c.rules, f)
                val action = when {
                    !f.running -> Action.NONE
                    c.rules.method != Method.STANDBY_ONLY && can.stop -> Action.STOP
                    can.standby -> Action.STANDBY
                    else -> Action.NONE
                }
                perform(context, pkg, action)
            }
        }.getOrElse { note(context, "Erro: ${it.message}"); -1 }
    }

    @Synchronized
    fun note(context: Context, text: String) {
        val prefs = Prefs(context)
        val line = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date()) + "  " +
            text.replace('\n', ' ')
        prefs.put("log", (listOf(line) + prefs.text("log").lines()).take(200).joinToString("\n"))
    }
}
