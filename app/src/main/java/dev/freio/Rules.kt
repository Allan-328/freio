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

/** O que o motor pretende fazer. [at] é o prazo, no relógio de [decide]. */
data class Status(val text: String, val at: Long? = null)

fun explain(now: Long, rules: Rules, f: Facts, s: State): Status {
    if (f.foreground) return Status("Em uso")
    val cooling = s.stoppedAt != null && now - s.stoppedAt < RESTOP_COOLDOWN
    if (!f.running) return Status("Fechado")
    if (rules.music && f.playing) return Status("Mantido: tocando mídia")
    val can = allowed(rules, f)
    if (!can.standby && !can.stop) {
        return Status(
            if (f.foregroundService && f.notification) "Mantido: ocupado (notificação fixa)"
            else "Mantido: sincronizando"
        )
    }
    if (cooling) return Status("Reabriu sozinho, recomeça em", s.stoppedAt!! + RESTOP_COOLDOWN)
    if (rules.backgroundMs == NEVER) return Status("Sem tempo limite")
    val leftAt = s.leftAt ?: now
    return when {
        rules.method != Method.STOP_ONLY && can.standby && !s.idled ->
            Status("Standby em", leftAt + rules.backgroundMs)
        rules.method == Method.STOP_ONLY && can.stop ->
            Status("Fecha em", leftAt + rules.backgroundMs)
        rules.method == Method.STANDBY_THEN_STOP && can.stop ->
            Status("Fecha em", leftAt + rules.backgroundMs + rules.inactiveMs)
        s.idled -> Status("Em standby")
        else -> Status("Mantido: mídia ou sincronização")
    }
}

/** Seções da tela, na ordem em que aparecem. */
enum class Section(val title: String, val hint: String) {
    IN_USE("Em uso", "Na tela agora"),
    LIST_OPEN("Sua lista: abertos", "O selo diz quando fecha, ou por que foi mantido"),
    RUNNING("Abertos em segundo plano", "Rodando e fora da sua lista"),
    ALWAYS("Sempre ligados", "O Android mantém vivos"),
    CACHED("Guardados na memória", "Em cache: o Android descarta quando precisa"),
    LIST_CLOSED("Sua lista: fechados", "Sem nada rodando"),
    CLOSED("Fechados", "Sem processo, mas podem voltar sozinhos"),
    STOPPED("Parados de vez", "Só voltam quando algo os abrir"),
    DISABLED("Desativados", "Não rodam até você reativar")
}

/** [adj] é o oom_score_adj do app, ou null se não há processo. */
fun sectionOf(disabled: Boolean, front: Boolean, inList: Boolean, adj: Int?, stopped: Boolean) =
    when {
        disabled -> Section.DISABLED
        front -> Section.IN_USE
        inList -> if (adj != null) Section.LIST_OPEN else Section.LIST_CLOSED
        adj == null -> if (stopped) Section.STOPPED else Section.CLOSED
        adj < 0 -> Section.ALWAYS
        adj >= 900 -> Section.CACHED
        else -> Section.RUNNING
    }

const val HOUR = 3_600_000L
/** Quantas vezes em uma hora um app precisa voltar sozinho para virar aviso. */
const val COMEBACK_LIMIT = 4

/** [alone]: o app foi fechado sem ter sido aberto por você desde a última vez. */
data class Event(val at: Long, val pkg: String, val action: Action, val alone: Boolean)

data class AppStats(val pkg: String, val closes: Int, val alone: Int, val last: Long)

/** Uma linha por ação, da mais nova para a mais antiga. */
object History {
    private const val KEEP = 500
    private const val AGE = 7 * 24 * HOUR

    fun parse(text: String): List<Event> = text.lineSequence().mapNotNull { line ->
        val p = line.split('|')
        val at = p.getOrNull(0)?.toLongOrNull()
        val action = Action.entries.firstOrNull { it.name == p.getOrNull(2) }
        if (p.size != 4 || at == null || action == null) null
        else Event(at, p[1], action, p[3] == "1")
    }.toList()

    fun add(text: String, event: Event): String {
        val line = "${event.at}|${event.pkg}|${event.action.name}|${if (event.alone) 1 else 0}"
        val old = text.lineSequence().filter {
            val at = it.substringBefore('|').toLongOrNull()
            at != null && event.at - at < AGE
        }
        return (sequenceOf(line) + old).take(KEEP).joinToString("\n")
    }

    fun comebacks(events: List<Event>, pkg: String, now: Long): Int = events.count {
        it.pkg == pkg && it.alone && it.action == Action.STOP && now - it.at < HOUR
    }

    fun stats(events: List<Event>, since: Long): List<AppStats> = events
        .filter { it.action == Action.STOP && it.at >= since }
        .groupBy { it.pkg }
        .map { (pkg, list) ->
            AppStats(pkg, list.size, list.count { it.alone }, list.maxOf { it.at })
        }
        .sortedByDescending { it.closes }
}

/** ETIME do ps: [[dias-]horas:]minutos:segundos */
fun etimeMs(text: String): Long {
    val days = text.substringBefore('-', "0").toLongOrNull() ?: 0
    val seconds = text.substringAfter('-').split(':')
        .fold(0L) { total, part -> total * 60 + (part.toLongOrNull() ?: 0) }
    return (days * 86_400 + seconds) * 1000
}

object Parse {
    /** Linhas "pacote Idle=true" do get-inactive. */
    fun idle(text: String): Set<String> = text.lineSequence()
        .filter { it.trim().endsWith("Idle=true") }
        .map { it.trim().substringBefore(' ') }.toSet()

    private val record = Regex("""ActivityRecord\{\S+ u(\d+) ([\w.]+)/""")
    private val service = Regex("""ServiceRecord\{\S+ u\d+ ([\w.]+)/""")
    private val component = Regex("""(?:realActivity|mActivityComponent|baseActivity)=\{?([\w.]+)/""")
    private val resumed = Regex("""^\s*(?:topResumedActivity|mTopResumedActivity|mResumedActivity|ResumedActivity|Resumed)\s*[=:]""")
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
            // Linhas de histórico de orientação citam apps que já fecharam
            if (line.trimStart().startsWith("source=") || "OrientationSource" in line ||
                "mLastPausedActivity" in line || "mNoHistoryActivities" in line
            ) return@forEach
            if (match.groupValues[1].toInt() != user) return@forEach
            val pkg = match.groupValues[2]
            all += pkg
            if (pinned || resumed.containsMatchIn(line)) front += pkg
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
