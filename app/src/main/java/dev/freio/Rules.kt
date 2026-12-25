package dev.freio

// Lógica pura, sem dependências do Android, para poder ser testada na JVM.

/** Como um app da lista é freado. */
enum class Method { STANDBY_THEN_STOP, STANDBY_ONLY, STOP_ONLY }

enum class Action { NONE, STANDBY, STOP }

const val NEVER = Long.MAX_VALUE
const val NO_ACTIVITY_GRACE = 30_000L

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
    val seenForeground: Boolean = false
)

fun decide(now: Long, rules: Rules, f: Facts, s: State): Pair<Action, State> {
    if (f.foreground) return Action.NONE to State(seenForeground = true)
    if (!f.running) return Action.NONE to State()

    val keep = State(seenForeground = s.seenForeground)
    if (rules.music && f.playing) return Action.NONE to keep

    val aggressive = f.aggressive ||
        (rules.autoAggressive && f.foregroundService && f.notification)
    if (!aggressive && f.foregroundService && f.notification) return Action.NONE to keep

    val canStop = !(f.allowSync && (f.notification || f.foregroundService)) &&
        !(rules.music && f.mediaSession && f.notification)
    val canStandby = !f.allowSync

    val leftAt = s.leftAt ?: now
    val elapsed = now - leftAt
    val next = s.copy(leftAt = leftAt)
    val mayStop = rules.method != Method.STANDBY_ONLY && canStop

    if (f.swiped && mayStop) return Action.STOP to next
    if (rules.stopWithoutActivity && !f.hasActivity && !s.seenForeground &&
        elapsed >= NO_ACTIVITY_GRACE && mayStop
    ) return Action.STOP to next

    if (rules.backgroundMs == NEVER || elapsed < rules.backgroundMs) return Action.NONE to next

    return when (rules.method) {
        Method.STOP_ONLY -> (if (canStop) Action.STOP else Action.NONE) to next
        else -> when {
            rules.method == Method.STANDBY_THEN_STOP && canStop &&
                elapsed - rules.backgroundMs >= rules.inactiveMs -> Action.STOP to next
            canStandby && !s.idled -> Action.STANDBY to next.copy(idled = true)
            else -> Action.NONE to next
        }
    }
}

object Parse {
    private val record = Regex("""ActivityRecord\{\S+ u\d+ ([\w.]+)/""")
    private val service = Regex("""ServiceRecord\{\S+ u\d+ ([\w.]+)/""")
    private val component = Regex("""(?:realActivity|mActivityComponent|baseActivity)=\{?([\w.]+)/""")
    private val playingState = Regex("""state=(?:PLAYING\(3\)|3\b)""")

    /** null quando a saída não é reconhecida: o motor não age às cegas. */
    fun activities(dump: String): Pair<Set<String>, Set<String>>? {
        val resumed = mutableSetOf<String>()
        val all = mutableSetOf<String>()
        dump.lineSequence().forEach { line ->
            val pkg = record.find(line)?.groupValues?.get(1) ?: return@forEach
            all += pkg
            if ("ResumedActivity" in line) resumed += pkg
        }
        return if (all.isEmpty()) null else resumed to all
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

    /** Saída de `cmd notification list`: usuário|pacote|id|tag|uid */
    fun notifications(dump: String): Set<String> =
        dump.lineSequence().mapNotNull { it.split('|').getOrNull(1) }.toSet()

    /** Saída de `cmd deviceidle whitelist`: tipo,pacote,uid */
    fun batteryWhitelist(dump: String): Set<String> =
        dump.lineSequence().mapNotNull { it.split(',').getOrNull(1) }.toSet()

    /** Saída de `ps -A -w -o PID,ETIME,RSS,NAME` */
    fun processes(dump: String): List<PsLine> = dump.lineSequence().mapNotNull { line ->
        val p = line.trim().split(Regex("\\s+"), limit = 4)
        val pid = p.getOrNull(0)?.toIntOrNull()
        if (p.size < 4 || pid == null) null
        else PsLine(pid, p[1], p[2].toLongOrNull() ?: 0, p[3].substringBefore(':'))
    }.toList()
}

data class PsLine(val pid: Int, val etime: String, val rssKb: Long, val pkg: String)
