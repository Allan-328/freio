package dev.freio

// Lógica pura, sem dependências do Android, para poder ser testada na JVM.

/** Como um app da lista é freado. */
enum class Method { STANDBY_THEN_STOP, STANDBY_ONLY, STOP_ONLY }

enum class Action { NONE, STANDBY, STOP }

const val NEVER = Long.MAX_VALUE
const val NO_ACTIVITY_GRACE = 30_000L
/** Se o app volta sozinho depois de parado, não insiste por este tempo. */
const val RESTOP_COOLDOWN = 5 * 60_000L

data class Rules(
    val method: Method = Method.STANDBY_THEN_STOP,
    val backgroundMs: Long = 5 * 60_000L,
    val inactiveMs: Long = 5 * 60_000L,
    val stopWithoutActivity: Boolean = true,
    val music: Boolean = true,
    val autoAggressive: Boolean = false
)

/** O que se sabe sobre um app da lista neste instante. */
data class Facts(
    val running: Boolean,
    val foreground: Boolean = false,
    val hasActivity: Boolean = true,
    val swiped: Boolean = false,
    val playing: Boolean = false,
    val mediaSession: Boolean = false,
    val notification: Boolean = false,
    val foregroundService: Boolean = false,
    val allowSync: Boolean = false,
    val aggressive: Boolean = false
)

data class State(
    val leftAt: Long? = null,
    val idled: Boolean = false,
    val seenForeground: Boolean = false,
    val stoppedAt: Long? = null
)

/** O que as proteções deixam fazer com um app que está em segundo plano. */
data class Allowed(val standby: Boolean, val stop: Boolean)

fun allowed(rules: Rules, f: Facts): Allowed {
    val nothing = Allowed(standby = false, stop = false)
    if (f.foreground || (rules.music && f.playing)) return nothing
    val aggressive = f.aggressive ||
        (rules.autoAggressive && f.foregroundService && f.notification)
    if (!aggressive && f.foregroundService && f.notification) return nothing
    return Allowed(
        standby = !f.allowSync,
        stop = !(f.allowSync && (f.notification || f.foregroundService)) &&
            !(rules.music && f.mediaSession && f.notification)
    )
}

fun decide(now: Long, rules: Rules, f: Facts, s: State): Pair<Action, State> {
    if (f.foreground) return Action.NONE to State(seenForeground = true)
    if (!f.running) return Action.NONE to State(stoppedAt = s.stoppedAt)

    val can = allowed(rules, f)
    if (!can.standby && !can.stop) {
        return Action.NONE to State(seenForeground = s.seenForeground, stoppedAt = s.stoppedAt)
    }
    if (s.stoppedAt != null && now - s.stoppedAt < RESTOP_COOLDOWN) return Action.NONE to s

    val leftAt = s.leftAt ?: now
    val elapsed = now - leftAt
    val next = s.copy(leftAt = leftAt, stoppedAt = null)
    val stopped = State(stoppedAt = now)
    val mayStop = rules.method != Method.STANDBY_ONLY && can.stop
    // "muito longo" também desliga as paradas imediatas
    val timed = rules.backgroundMs != NEVER

    if (timed && f.swiped && mayStop) return Action.STOP to stopped
    if (timed && rules.stopWithoutActivity && !f.hasActivity && !s.seenForeground &&
        elapsed >= NO_ACTIVITY_GRACE && mayStop
    ) return Action.STOP to stopped

    if (rules.backgroundMs == NEVER || elapsed < rules.backgroundMs) return Action.NONE to next

    val timeToStop = when (rules.method) {
        Method.STOP_ONLY -> true
        Method.STANDBY_THEN_STOP -> elapsed - rules.backgroundMs >= rules.inactiveMs
        Method.STANDBY_ONLY -> false
    }
    return when {
        timeToStop && can.stop -> Action.STOP to stopped
        rules.method != Method.STOP_ONLY && can.standby && !s.idled ->
            Action.STANDBY to next.copy(idled = true)
        else -> Action.NONE to next
    }
}

object Parse {
    private val record = Regex("""ActivityRecord\{\S+ u(\d+) ([\w.]+)/""")
    private val service = Regex("""ServiceRecord\{\S+ u\d+ ([\w.]+)/""")
    private val component = Regex("""(?:realActivity|mActivityComponent|baseActivity)=\{?([\w.]+)/""")
    private val playingState = Regex("""state=(?:PLAYING\(3\)|3\b)""")

    /**
     * (em primeiro plano, com tela) do usuário dado. Janelas PiP contam como primeiro
     * plano. null quando a saída não é reconhecida: o motor não age às cegas.
     */
    fun activities(dump: String, user: Int = 0): Pair<Set<String>, Set<String>>? {
        val front = mutableSetOf<String>()
        val all = mutableSetOf<String>()
        var pinned = false
        var recognized = false
        dump.lineSequence().forEach { line ->
            if ("Task{" in line && " mode=" in line) pinned = "mode=pinned" in line ||
                ("mode=freeform" in line && "visible=true" in line)
            val match = record.find(line) ?: return@forEach
            recognized = true
            if (match.groupValues[1].toInt() != user) return@forEach
            val pkg = match.groupValues[2]
            all += pkg
            if (pinned || "ResumedActivity" in line) front += pkg
        }
        return if (recognized) front to all else null
    }

    fun recents(dump: String): Set<String>? =
        if ("Recent #" !in dump && "RECENT TASKS" !in dump) null
        else component.findAll(dump).map { it.groupValues[1] }.toSet()

    fun foregroundServices(dump: String): Set<String> {
        var current: String? = null
        val result = mutableSetOf<String>()
        dump.lineSequence().forEach { line ->
            service.find(line)?.let { current = it.groupValues[1] }
            if ("isForeground=true" in line) current?.let { result += it }
        }
        return result
    }

    /** Devolve (tocando, com sessão de mídia). */
    fun media(dump: String): Pair<Set<String>, Set<String>> {
        var current: String? = null
        val playing = mutableSetOf<String>()
        val sessions = mutableSetOf<String>()
        dump.lineSequence().map { it.trim() }.forEach { line ->
            if (line.startsWith("package=")) {
                current = line.removePrefix("package=").substringBefore(' ')
                sessions += current!!
            }
            if ("PlaybackState" in line && playingState.containsMatchIn(line)) {
                current?.let { playing += it }
            }
        }
        return playing to sessions
    }

    /** Saída de um grep nos arquivos oom_score_adj: caminho:valor */
    fun adj(dump: String): Map<Int, Int> = dump.lineSequence().mapNotNull { line ->
        val pid = line.removePrefix("/proc/").substringBefore('/').toIntOrNull()
        val value = line.substringAfterLast(':').trim().toIntOrNull()
        if (pid == null || value == null) null else pid to value
    }.toMap()

    /** Saída de `cmd notification list`: usuário|pacote|id|tag|uid */
    fun notifications(dump: String): Set<String> =
        dump.lineSequence().mapNotNull { it.split('|').getOrNull(1) }.toSet()

    /** Saída de `cmd deviceidle whitelist`: tipo,pacote,uid */
    fun batteryWhitelist(dump: String): Set<String> =
        dump.lineSequence().mapNotNull { it.split(',').getOrNull(1) }.toSet()

    /** Saída de `ps -A -w -o PID,UID,ETIME,RSS,NAME` */
    fun processes(dump: String, user: Int = 0): List<PsLine> = dump.lineSequence().mapNotNull { line ->
        val p = line.trim().split(Regex("\\s+"), limit = 5)
        val pid = p.getOrNull(0)?.toIntOrNull()
        val uid = p.getOrNull(1)?.toIntOrNull()
        // Processos do sistema (uid < 10000) só existem no usuário 0
        if (p.size < 5 || pid == null || uid == null ||
            (uid / 100_000 != user && uid >= 10_000)
        ) null
        else PsLine(pid, p[2], p[3].toLongOrNull() ?: 0, p[4].substringBefore(':'))
    }.toList()
}

data class PsLine(val pid: Int, val etime: String, val rssKb: Long, val pkg: String, val adj: Int = 0)
