package dev.freio

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.abs

private const val MY_LIST = "Minha lista"

enum class Filter(val label: String) {
    ALL("Todos"), OPEN("Abertos"), CLOSED("Fechados"), DISABLED("Desativados");

    fun accepts(app: AppItem, running: Map<String, Proc>) = when (this) {
        ALL -> true
        OPEN -> !app.disabled && app.pkg in running
        CLOSED -> !app.disabled && app.pkg !in running
        DISABLED -> app.disabled
    }
}

/** Vive enquanto o processo viver: reabrir o app mostra tudo na hora. */
class HomeState {
    var apps by mutableStateOf<List<AppItem>?>(null)
    var snapshot by mutableStateOf<Snapshot?>(null)
    var tab by mutableStateOf("")
    var sort by mutableStateOf(Sort.NAME)
    var filter by mutableStateOf(Filter.ALL)
    var standby by mutableStateOf(emptySet<String>())
    private var repository: AppRepository? = null

    suspend fun loadApps(context: Context) {
        val source = repository
            ?: AppRepository(context.applicationContext).also { repository = it }
        apps = withContext(Dispatchers.IO) { source.load() }
    }

    /** Pergunta ao Android, um por um, quais apps abertos estão em standby. */
    suspend fun loadStandby(context: Context) {
        val packages = snapshot?.running?.keys.orEmpty()
        if (packages.isEmpty()) return
        val result = ShizukuShell.run(
            context, "sh", "-c",
            "for p in ${packages.joinToString(" ")}; do " +
                "echo \"\$p \$(cmd activity get-inactive --user $userId \$p)\"; done"
        ) ?: return
        standby = Parse.idle(result.second)
    }

    /** Ignora diferenças de um segundo, para a tela não ser redesenhada à toa. */
    suspend fun loadSnapshot(context: Context, ready: Boolean) {
        val new = if (ready) ShizukuShell.snapshot(context) else null
        val old = snapshot
        snapshot = if (new == null || old == null) new else new.copy(
            running = new.running.mapValues { (pkg, proc) ->
                old.running[pkg]?.takeIf {
                    it.count == proc.count && it.adj == proc.adj &&
                        abs(it.startedAt - proc.startedAt) < 2_000 &&
                        abs(it.rssKb - proc.rssKb) < 5_120
                } ?: proc
            }
        )
    }
}

fun toast(context: Context, text: String) =
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

private fun startOfDay(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    state: HomeState, ready: Boolean, changes: Int, askPermission: () -> Unit,
    onChange: () -> Unit, open: (Page) -> Unit
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val snackbar = remember { SnackbarHostState() }
    var list by remember(changes) { mutableStateOf(prefs.list) }
    var query by remember { mutableStateOf<String?>(null) }
    var legend by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var marked by remember { mutableStateOf(emptySet<String>()) }
    var battery by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val sync = remember(changes) { prefs.set("sync") }
    val aggressive = remember(changes) { prefs.set("aggressive") }
    val showCore = remember(changes) { prefs.flag("showCore", true) }
    val showAll = remember(changes) { prefs.flag("showAll", true) }
    val showAndroid = remember(changes) { prefs.flag("showAndroid", true) }
    val enabled = remember(changes) { prefs.flag("enabled", true) }

    // Só com a tela visível. A lista de apps é cara de montar, então é relida com menos frequência.
    LaunchedEffect(ready, reload, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var round = 0
            while (true) {
                if (round == 0) {
                    // Primeiro o estado, que é rápido; depois a lista
                    state.loadSnapshot(context, ready)
                    state.loadApps(context)
                } else {
                    state.loadSnapshot(context, ready)
                    if (round % 5 == 0) state.loadApps(context)
                }
                if (round % 5 == 0) launch { state.loadStandby(context) }
                round++
                delay(2_000)
            }
        }
    }

    fun refresh() {
        scope.launch {
            refreshing = true
            val start = SystemClock.elapsedRealtime()
            // Faz o motor olhar agora, sem esperar o próximo ciclo
            withContext(Dispatchers.IO) { Engine.tick(context.applicationContext) }
            state.loadSnapshot(context, ready)
            state.loadApps(context)
            state.loadStandby(context)
            delay((500 - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0))
            refreshing = false
        }
    }

    fun setList(packages: Collection<String>, add: Boolean) {
        val locked = state.apps.orEmpty().filter { it.locked }.map { it.pkg }.toSet()
        list = if (add) prefs.list + (packages - locked) else prefs.list - packages.toSet()
        prefs.put("selected", list)
        onChange()
    }

    fun command(vararg cmd: String, done: suspend () -> Unit = {}) {
        scope.launch {
            val result = ShizukuShell.run(context, *cmd)
            if (result == null) toast(context, "Sem conexão com o Shizuku")
            else if (result.first != 0) toast(context, "Falhou: ${result.second.take(200)}")
            else done()
            reload++
        }
    }

    fun enable(app: AppItem) {
        val user = userId.toString()
        val cmd = if (app.suspended) "unsuspend" else "enable"
        command("pm", cmd, "--user", user, app.pkg) {
            toast(context, "${app.label} reativado")
        }
    }

    fun disable(app: AppItem) {
        val user = userId.toString()
        val suspend = prefs.flag("suspend", false)
        command("pm", if (suspend) "suspend" else "disable-user", "--user", user, app.pkg) {
            chosen = null
            scope.launch {
                val answer = snackbar.showSnackbar(
                    "${app.label} desativado", "Desfazer", duration = SnackbarDuration.Long
                )
                if (answer == SnackbarResult.ActionPerformed) {
                    enable(app.copy(enabled = suspend, suspended = suspend))
                }
            }
        }
    }

    // Relógio da tela: só os textos com contador leem este valor
    val clock = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val now = remember { { clock.longValue } }
    var status by remember { mutableStateOf(Engine.status) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                clock.longValue = SystemClock.elapsedRealtime()
                status = Engine.status
                delay(1_000 - clock.longValue % 1_000)
            }
        }
    }

    BackHandler(marked.isNotEmpty() || query != null) { marked = emptySet(); query = null }
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }

    val tabs = listOfNotNull(
        MY_LIST, "Usuário", "Sistema", "Núcleo".takeIf { showCore }, "Android".takeIf { showAll }
    )
    if (state.tab !in tabs) state.tab = if (list.isEmpty()) "Usuário" else MY_LIST

    fun drawerItem(action: () -> Unit) {
        scope.launch { drawer.close() }
        action()
    }

    val q = query.orEmpty().trim()
    val apps = state.apps
    val snapshot = state.snapshot
    val running = snapshot?.running.orEmpty()
    val sort = state.sort
    val closedToday = remember(snapshot) {
        val start = startOfDay()
        History.parse(prefs.text("events")).count { it.action == Action.STOP && it.at >= start }
    }
    val pager = rememberPagerState(initialPage = tabs.indexOf(state.tab).coerceAtLeast(0)) {
        tabs.size
    }
    LaunchedEffect(pager.currentPage) { tabs.getOrNull(pager.currentPage)?.let { state.tab = it } }
    var atTop by remember { mutableStateOf(true) }

    fun goTo(name: String) {
        scope.launch { pager.animateScrollToPage(tabs.indexOf(name).coerceAtLeast(0)) }
    }

    /** Uma aba, ou os resultados da busca quando [tab] é nulo. */
    @Composable
    fun AppList(tab: String?, current: Boolean) {
        val mine = tab == MY_LIST
        // A posição da rolagem pertence a esta tela: guardá-la fora dela travava o desenho
        val listState = rememberLazyListState()
        val top by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
        LaunchedEffect(top, current) { if (current) atTop = top }
        LaunchedEffect(q) { if (tab == null) listState.scrollToItem(0) }

        // Filtrar e ordenar centenas de apps só quando algo muda de fato
        val all = remember(apps, q, tab, sort, list, showAndroid,
            if (sort == Sort.MEMORY) running else null
        ) {
            val kind = when (tab) {
                "Usuário" -> Kind.USER
                "Sistema" -> Kind.SYSTEM
                "Núcleo" -> Kind.CORE
                else -> Kind.OS
            }
            apps.orEmpty().filter {
                (showAndroid || it.pkg != "android") && when {
                    // A busca procura em todas as abas
                    tab == null -> q.isEmpty() || it.label.contains(q, true) ||
                        it.pkg.contains(q, true)
                    mine -> it.pkg in list
                    else -> it.kind == kind
                }
            }.sortedWith(sort, running)
        }
        val filter = if (tab == null || mine) Filter.ALL else state.filter
        val visible = remember(all, filter, running.keys) {
            all.filter { filter.accepts(it, running) }
        }
        val grouped = remember(visible, snapshot, list) {
            visible.groupBy { app ->
                sectionOf(
                    disabled = app.disabled,
                    front = app.pkg in snapshot?.front.orEmpty(),
                    inList = app.pkg in list,
                    adj = snapshot?.running?.get(app.pkg)?.adj,
                    stopped = app.stopped
                )
            }
        }

        LazyColumn(
            Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(bottom = 96.dp)
        ) {
            if (!ready) item(key = "shizuku") {
                Card(
                    Modifier.fillMaxWidth().padding(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Shizuku não está pronto")
                        TextButton(onClick = askPermission) { Text("Conectar") }
                    }
                }
            }
            if (ready && !enabled) item(key = "desligado") {
                Text("Exvent desativado nas definições", Modifier.padding(16.dp))
            }
            if (apps == null) item(key = "carregando") {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            }
            if (apps != null && tab != null && all.isNotEmpty()) item(key = "topo") {
                if (mine) ListSummary(
                    total = all.size,
                    closed = all.count { it.pkg !in running },
                    closedToday = closedToday,
                    next = all.mapNotNull { app -> status[app.pkg]?.at?.let { app.label to it } }
                        .minByOrNull { it.second },
                    now = now, onClick = { open(Page.LOG) }
                ) else Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Filter.entries.forEach { option ->
                        val count = all.count { option.accepts(it, running) }
                        FilterChip(
                            selected = state.filter == option,
                            onClick = { state.filter = option },
                            label = { Text("${option.label} $count") }
                        )
                    }
                }
            }
            if (apps != null && visible.isEmpty()) item(key = "vazio") {
                Text(
                    when {
                        tab == null -> "Nenhum app com esse nome."
                        mine -> "Sua lista está vazia. Adicione os apps que o Exvent deve fechar."
                        else -> "Nada aqui."
                    },
                    Modifier.padding(24.dp)
                )
            }
            Section.entries.forEach { section ->
                val rows = grouped[section].orEmpty()
                if (rows.isEmpty()) return@forEach
                item(key = section.name, contentType = "titulo") {
                    SectionHeader(section, rows.size)
                }
                itemsIndexed(
                    rows, key = { _, app -> app.pkg }, contentType = { _, _ -> "app" }
                ) { index, app ->
                    // Grupo com cantos grandes nas pontas, como nos ajustes do Android
                    val start = if (index == 0) 24.dp else 4.dp
                    val end = if (index == rows.lastIndex) 24.dp else 4.dp
                    AppRow(
                        app, running[app.pkg], status[app.pkg], now,
                        inList = app.pkg in list, sync = app.pkg in sync,
                        aggressive = app.pkg in aggressive,
                        playing = app.pkg in snapshot?.playing.orEmpty(),
                        whitelisted = app.pkg in snapshot?.whitelist.orEmpty(),
                        front = app.pkg in snapshot?.front.orEmpty(),
                        standby = app.pkg in state.standby && app.pkg in running,
                        showListBadge = !mine, marked = app.pkg in marked,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 1.dp)
                            .clip(RoundedCornerShape(start, start, end, end))
                            .combinedClickable(
                                onClick = {
                                    if (marked.isEmpty()) chosen = app.pkg
                                    else if (!app.locked) marked =
                                        if (app.pkg in marked) marked - app.pkg
                                        else marked + app.pkg
                                },
                                onLongClick = { if (!app.locked) marked = marked + app.pkg }
                            )
                    )
                }
            }
            if (mine && apps != null) item(key = "adicionar") {
                OutlinedButton(
                    onClick = {
                        state.filter = Filter.ALL
                        goTo("Usuário")
                        scope.launch { snackbar.showSnackbar("Segure num app para marcar vários") }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)
                ) { Text("Adicionar apps") }
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text(
                        "Exvent", Modifier.padding(16.dp),
                        style = MaterialTheme.typography.headlineMedium
                    )
                    @Composable
                    fun item(text: String, icon: @Composable () -> Unit, action: () -> Unit) =
                        NavigationDrawerItem(
                            label = { Text(text) }, selected = false, icon = icon,
                            onClick = { drawerItem(action) }
                        )
                    item("Histórico", { Icon(Icons.Filled.DateRange, null) }) { open(Page.LOG) }
                    item("Definições", { Icon(Icons.Filled.Settings, null) }) {
                        open(Page.SETTINGS)
                    }
                    item("Guia", { Icon(Icons.Filled.Info, null) }) { open(Page.GUIDE) }
                    HorizontalDivider()
                    item("Bateria", { Icon(Icons.Filled.Favorite, null) }) {
                        battery = batteryText(context)
                    }
                    item("Executar comando", { Icon(Icons.Filled.PlayArrow, null) }) {
                        open(Page.COMMAND)
                    }
                    item("Diagnóstico", { Icon(Icons.Filled.Check, null) }) {
                        open(Page.DIAGNOSTIC)
                    }
                    item("Opções do desenvolvedor", { Icon(Icons.Filled.Build, null) }) {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            )
                        }.onFailure { toast(context, "Ative as opções do desenvolvedor") }
                    }
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                Column {
                    if (marked.isNotEmpty()) TopAppBar(
                        title = { Text("${marked.size}") },
                        navigationIcon = {
                            IconButton(onClick = { marked = emptySet() }) {
                                Icon(Icons.Filled.Close, "Cancelar")
                            }
                        },
                        actions = {
                            IconButton(onClick = { setList(marked, true); marked = emptySet() }) {
                                Icon(Icons.Filled.Add, "Adicionar à lista")
                            }
                            IconButton(onClick = { setList(marked, false); marked = emptySet() }) {
                                Icon(Icons.Filled.Delete, "Remover da lista")
                            }
                        }
                    ) else if (query != null) TopAppBar(
                        title = { SearchField(query.orEmpty()) { query = it } },
                        navigationIcon = {
                            IconButton(onClick = { query = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Fechar busca")
                            }
                        },
                        actions = {
                            if (q.isNotEmpty()) IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Close, "Limpar")
                            }
                        }
                    ) else TopAppBar(
                        title = { Text("Exvent", fontWeight = FontWeight.Bold) },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawer.open() } }) {
                                Icon(Icons.Filled.Menu, "Menu")
                            }
                        },
                        actions = {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Search, "Buscar")
                            }
                            IconButton(onClick = { sorting = true }) {
                                Icon(painterResource(R.drawable.ic_sort), "Ordenar")
                            }
                            IconButton(onClick = { legend = true }) {
                                Icon(Icons.Filled.Info, "O que significa")
                            }
                        }
                    )
                    if (query == null) PrimaryScrollableTabRow(
                        edgePadding = 12.dp,
                        selectedTabIndex = pager.currentPage.coerceAtMost(tabs.lastIndex)
                    ) {
                        tabs.forEach { name ->
                            Tab(
                                tabs.getOrNull(pager.currentPage) == name, onClick = { goTo(name) },
                                text = { Text(name, maxLines = 1) }
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                if (ready && list.isNotEmpty() && query == null) {
                    ExtendedFloatingActionButton(
                        expanded = atTop,
                        onClick = {
                            scope.launch {
                                val n = ShizukuShell.brake(context)
                                reload++
                                snackbar.showSnackbar(
                                    when (n) {
                                        null -> "Sem conexão com o Shizuku"
                                        0 -> "Nada para fechar agora"
                                        else -> "Feito em $n app(s)"
                                    }
                                )
                            }
                        },
                        icon = { Icon(painterResource(R.drawable.ic_bolt), "Fechar agora") },
                        text = { Text("Fechar agora") }
                    )
                }
            }
        ) { padding ->
            PullToRefreshBox(
                isRefreshing = refreshing, onRefresh = ::refresh,
                modifier = Modifier.fillMaxSize().padding(padding)
            ) {
                if (query != null) AppList(null, true)
                else HorizontalPager(pager, Modifier.fillMaxSize(), key = { tabs[it] }) { index ->
                    AppList(tabs[index], index == pager.currentPage)
                }
            }
        }
    }

    apps?.firstOrNull { it.pkg == chosen }?.let { app ->
        AppSheet(
            app, running[app.pkg], status[app.pkg], now,
            inList = app.pkg in list, sync = app.pkg in sync,
            aggressive = app.pkg in aggressive,
            whitelisted = app.pkg in snapshot?.whitelist.orEmpty(),
            dismiss = { chosen = null },
            setList = { setList(listOf(app.pkg), it) },
            toggle = { key, on ->
                prefs.put(key, if (on) prefs.set(key) + app.pkg else prefs.set(key) - app.pkg)
                onChange()
            },
            close = {
                command("am", "force-stop", "--user", userId.toString(), app.pkg) {
                    toast(context, "${app.label} fechado")
                }
            },
            setDisabled = { if (it) disable(app) else enable(app) }
        )
    }

    if (legend) LegendDialog { legend = false }

    if (sorting) AlertDialog(
        onDismissRequest = { sorting = false },
        title = { Text("Ordenar por") },
        confirmButton = { TextButton(onClick = { sorting = false }) { Text("Cancelar") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Sort.entries.forEach {
                    Row(
                        Modifier.fillMaxWidth().clickable { state.sort = it; sorting = false }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(state.sort == it, null)
                        Spacer(Modifier.width(12.dp))
                        Text(it.label)
                    }
                }
            }
        }
    )

    battery?.let {
        AlertDialog(
            onDismissRequest = { battery = null },
            title = { Text("Bateria") },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { battery = null }) { Text("OK") } },
            dismissButton = {
                TextButton(onClick = {
                    battery = null
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
                    }
                }) { Text("Configurações") }
            }
        )
    }
}

@Composable
private fun SearchField(value: String, onValue: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TextField(
        value = value, onValueChange = onValue, singleLine = true,
        placeholder = { Text("Buscar em todos os apps") },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        )
    )
}

@Composable
private fun SectionHeader(section: Section, count: Int) =
    Column(Modifier.padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 8.dp)) {
        Text(
            "${section.title} · $count",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            section.hint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

@Composable
private fun ListSummary(
    total: Int, closed: Int, closedToday: Int, next: Pair<String, Long>?,
    now: () -> Long, onClick: () -> Unit
) = Card(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
    shape = RoundedCornerShape(28.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
) {
    Column(Modifier.padding(20.dp)) {
        Text("$closed de $total fechados", style = MaterialTheme.typography.headlineMedium)
        LinearProgressIndicator(
            progress = { if (total == 0) 0f else closed.toFloat() / total },
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
        )
        Text(
            if (next != null) {
                "Próxima ação: ${next.first} em " +
                    duration((next.second - now()).coerceAtLeast(0))
            } else if (closed == total) "Tudo quieto por aqui" else "Sem contagem no momento",
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            "Hoje: $closedToday fechamento(s) · toque para ver o histórico",
            Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun AppRow(
    app: AppItem, proc: Proc?, status: Status?, now: () -> Long,
    inList: Boolean, sync: Boolean, aggressive: Boolean, playing: Boolean,
    whitelisted: Boolean, front: Boolean, standby: Boolean, showListBadge: Boolean,
    marked: Boolean, modifier: Modifier
) {
    @Composable
    fun badge(icon: Int, meaning: String) = Icon(
        painterResource(icon), meaning, Modifier.size(18.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )

    ListItem(
        modifier = modifier,
        colors = ListItemDefaults.colors(
            containerColor = if (marked) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainer
        ),
        leadingContent = { AppIcon(app.pkg, 44.dp) },
        headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(
                    when {
                        proc != null -> {
                            val word = if (proc.count == 1) "processo" else "processos"
                            val time = duration((now() - proc.startedAt).coerceAtLeast(0))
                            "${proc.count} $word · ${memory(proc.rssKb)} · $time"
                        }
                        app.disabled -> "Desativado"
                        app.lastUsed == 0L -> "Sem registro de uso"
                        else -> "Usado em ${date(app.lastUsed)} · total ${duration(app.totalUsed)}"
                    },
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                val own = status?.takeIf {
                    inList && !app.disabled && it.text != "Fechado" && it.text != "Em uso"
                }
                if (standby && own?.text != "Em standby") StatusChip(Status("Em standby"), now)
                if (own != null) StatusChip(own, now)
            }
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                if (proc != null && !front && app.lastUsed > 0) {
                    // "now() * 0" só faz o texto andar a cada segundo
                    val away = System.currentTimeMillis() - app.lastUsed + now() * 0
                    Text(
                        "saiu há " + duration(away.coerceAtLeast(0)),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (playing) badge(R.drawable.ic_music, "Tocando mídia")
                    if (sync) badge(R.drawable.ic_cloud, "Sincronização permitida")
                    if (aggressive) badge(R.drawable.ic_bolt, "Modo agressivo")
                    if (whitelisted) Icon(
                        Icons.Filled.Favorite, "Sem otimização de bateria", Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (inList && showListBadge) badge(R.drawable.ic_block, "Na lista")
                }
            }
        }
    )
}

@Composable
private fun StatusChip(status: Status, now: () -> Long) = Surface(
    shape = RoundedCornerShape(8.dp),
    color = when {
        status.at != null -> MaterialTheme.colorScheme.tertiaryContainer
        status.text.startsWith("Mantido") -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    },
    modifier = Modifier.padding(top = 4.dp)
) {
    Text(
        status.text + status.at?.let { " " + duration((it - now()).coerceAtLeast(0)) }.orEmpty(),
        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelMedium
    )
}

@Composable
private fun LegendDialog(dismiss: () -> Unit) = AlertDialog(
    onDismissRequest = dismiss,
    title = { Text("O que significa") },
    confirmButton = { TextButton(onClick = dismiss) { Text("Entendi") } },
    text = {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            @Composable
            fun line(icon: Int, text: String) = Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(icon), null, Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(text)
            }
            Text("O Exvent só fecha apps que estão na sua lista.")
            line(R.drawable.ic_block, "Está na sua lista")
            line(R.drawable.ic_cloud, "Pode sincronizar: não fecha se tiver notificação")
            line(R.drawable.ic_bolt, "Agressivo: fecha mesmo com notificação fixa")
            line(R.drawable.ic_music, "Tocando mídia: fica aberto")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Favorite, null, Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text("Sem otimização de bateria: ignora o standby, mas ainda pode ser fechado")
            }
            Text("\"Saiu há\": quanto tempo faz que você deixou o app.")
            Text("Standby: o Android limita o app, mas ele continua na memória.")
            Text("Fechar: parada forçada, o mesmo que \"Forçar parada\" nos ajustes.")
        }
    }
)

private fun batteryText(context: Context): String {
    val prediction = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(PowerManager::class.java).batteryDischargePrediction
    } else null
    return if (prediction == null) "O sistema não informa uma previsão agora."
    else "Tempo restante estimado: ${prediction.toHours()} h e ${prediction.toMinutes() % 60} min."
}
