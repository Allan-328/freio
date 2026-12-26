package dev.freio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import android.os.SystemClock
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sobrevive à ida e volta entre as telas. */
class HomeState {
    var apps by mutableStateOf<List<AppItem>?>(null)
    var snapshot by mutableStateOf<Snapshot?>(null)
    var tab by mutableStateOf("")
    var sort by mutableStateOf(Sort.NAME)
    var repository: AppRepository? = null
}

private const val MY_LIST = "Minha lista"

private fun toast(context: Context, text: String) =
    Toast.makeText(context, text, Toast.LENGTH_LONG).show()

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
    var sorting by remember { mutableStateOf(false) }
    var legend by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<AppItem?>(null) }
    var marked by remember { mutableStateOf(emptySet<String>()) }
    var battery by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val sync = remember(changes) { prefs.set("sync") }
    val aggressive = remember(changes) { prefs.set("aggressive") }

    // Só com a tela visível. A lista de apps é cara de montar, então é relida com menos frequência.
    LaunchedEffect(ready, reload, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val repository = state.repository
                ?: AppRepository(context.applicationContext).also { state.repository = it }
            var round = 0
            while (true) {
                if (round % 5 == 0 || state.apps == null) {
                    state.apps = withContext(Dispatchers.IO) { repository.load() }
                }
                state.snapshot = if (ready) ShizukuShell.snapshot(context) else null
                round++
                delay(2_000)
            }
        }
    }

    fun setList(packages: Collection<String>, add: Boolean) {
        val locked = state.apps.orEmpty().filter { it.locked }.map { it.pkg }.toSet()
        list = if (add) prefs.list + (packages - locked) else prefs.list - packages.toSet()
        prefs.put("selected", list)
        onChange()
    }

    // Relógio da tela: os contadores andam sem esperar a próxima leitura
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var status by remember { mutableStateOf(Engine.status) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                now = SystemClock.elapsedRealtime()
                status = Engine.status
                delay(1_000 - now % 1_000)
            }
        }
    }

    BackHandler(marked.isNotEmpty() || query != null) { marked = emptySet(); query = null }

    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }

    val showCore = prefs.flag("showCore", true)
    val showAll = prefs.flag("showAll", true)
    val tabs = listOfNotNull(
        MY_LIST, "Usuário", "Sistema", "Núcleo".takeIf { showCore }, "Android".takeIf { showAll }
    )
    if (state.tab !in tabs) state.tab = if (list.isEmpty()) "Usuário" else MY_LIST

    fun drawerItem(action: () -> Unit) {
        scope.launch { drawer.close() }
        action()
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                    Text(
                        "exvent", Modifier.padding(16.dp),
                        style = MaterialTheme.typography.headlineMedium
                    )
                    @Composable
                    fun item(text: String, icon: @Composable () -> Unit, action: () -> Unit) =
                        NavigationDrawerItem(
                            label = { Text(text) }, selected = false, icon = icon,
                            onClick = { drawerItem(action) }
                        )
                    item("Guia", { Icon(Icons.Filled.Info, null) }) { open(Page.GUIDE) }
                    item("Definições", { Icon(Icons.Filled.Settings, null) }) {
                        open(Page.SETTINGS)
                    }
                    HorizontalDivider()
                    item("Bateria", { Icon(Icons.Filled.Favorite, null) }) {
                        battery = batteryText(context)
                    }
                    item("Executar comando", { Icon(Icons.Filled.PlayArrow, null) }) {
                        open(Page.COMMAND)
                    }
                    item("Registro de ações", { Icon(Icons.AutoMirrored.Filled.List, null) }) {
                        open(Page.LOG)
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
                    ) else TopAppBar(
                        title = {
                            val q = query
                            if (q == null) Text("exvent", fontWeight = FontWeight.Bold)
                            else TextField(
                                value = q, onValueChange = { query = it },
                                placeholder = { Text("Buscar app") }, singleLine = true
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawer.open() } }) {
                                Icon(Icons.Filled.Menu, "Menu")
                            }
                        },
                        actions = {
                            IconButton(onClick = { query = if (query == null) "" else null }) {
                                Icon(
                                    if (query == null) Icons.Filled.Search else Icons.Filled.Close,
                                    "Buscar"
                                )
                            }
                            IconButton(onClick = { sorting = true }) {
                                Icon(painterResource(R.drawable.ic_sort), "Ordenar")
                            }
                            IconButton(onClick = { legend = true }) {
                                Icon(Icons.Filled.Info, "O que significa")
                            }
                        }
                    )
                    PrimaryScrollableTabRow(edgePadding = 12.dp, selectedTabIndex = tabs.indexOf(state.tab).coerceAtLeast(0)) {
                        tabs.forEach { name ->
                            Tab(
                                state.tab == name, onClick = { state.tab = name },
                                text = { Text(name, maxLines = 1) }
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                if (ready && list.isNotEmpty()) ExtendedFloatingActionButton(onClick = {
                    scope.launch {
                        val n = ShizukuShell.brake(context)
                        reload++
                        snackbar.showSnackbar(
                            if (n == null) "Sem conexão com o Shizuku" else "Feito em $n app(s)"
                        )
                    }
                }, icon = { Icon(painterResource(R.drawable.ic_bolt), null) },
                    text = { Text("Fechar agora") })
            }
        ) { padding ->
            val q = query.orEmpty()
            val snapshot = state.snapshot
            val running = snapshot?.running.orEmpty()
            val showAndroid = prefs.flag("showAndroid", true)
            val kind = when (state.tab) {
                "Usuário" -> Kind.USER
                "Sistema" -> Kind.SYSTEM
                "Núcleo" -> Kind.CORE
                else -> Kind.OS
            }
            val mine = state.tab == MY_LIST
            val visible = state.apps.orEmpty()
                .filter {
                    (if (mine) it.pkg in list else it.kind == kind) &&
                        (showAndroid || it.pkg != "android") &&
                        (it.label.contains(q, true) || it.pkg.contains(q, true))
                }
                .sortedWith(state.sort, running)

            val grouped = visible.groupBy { app ->
                sectionOf(
                    disabled = !app.enabled || app.suspended,
                    front = app.pkg in snapshot?.front.orEmpty(),
                    inList = app.pkg in list,
                    adj = running[app.pkg]?.adj,
                    stopped = app.stopped
                )
            }

            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 96.dp)
            ) {
                if (!ready) item {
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
                if (ready && !prefs.flag("enabled", true)) item {
                    Text("exvent desativado nas definições", Modifier.padding(16.dp))
                }
                if (state.apps == null) item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                } else if (mine && visible.isEmpty()) item {
                    Text(
                        if (q.isNotEmpty()) "Nada na lista com esse nome."
                        else "Sua lista está vazia. Vá na aba Usuário, toque num app e " +
                            "escolha Adicionar à lista.",
                        Modifier.padding(24.dp)
                    )
                } else if (ready && snapshot != null) item(key = "resumo") {
                    if (mine) {
                        val next = visible.mapNotNull { app ->
                            status[app.pkg]?.at?.let { app.label to it }
                        }.minByOrNull { it.second }
                        ListSummary(
                            total = visible.size,
                            closed = visible.count { it.pkg !in running },
                            next = next?.let { (label, at) ->
                                "Próxima ação: $label em ${duration((at - now).coerceAtLeast(0))}"
                            }
                        )
                    } else Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Stat("Abertos", visible.count { it.pkg in running }, Modifier.weight(1f))
                        Stat("Fechados", visible.count { it.pkg !in running }, Modifier.weight(1f))
                        Stat("Na lista", visible.count { it.pkg in list }, Modifier.weight(1f))
                    }
                }
                Section.entries.forEach { section ->
                    val apps = grouped[section].orEmpty()
                    if (apps.isEmpty()) return@forEach
                    item(key = section.name) {
                        Column(Modifier.padding(start = 28.dp, end = 28.dp, top = 20.dp, bottom = 8.dp)) {
                            Text(
                                "${section.title} · ${apps.size}",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                section.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    itemsIndexed(apps, key = { _, app -> app.pkg }) { index, app ->
                        // Grupo com cantos grandes nas pontas, como nos ajustes do Android
                        val top = if (index == 0) 24.dp else 4.dp
                        val bottom = if (index == apps.lastIndex) 24.dp else 4.dp
                        AppRow(
                            app, running[app.pkg], snapshot, status[app.pkg], now,
                            inList = app.pkg in list, sync = app.pkg in sync,
                            aggressive = app.pkg in aggressive, marked = app.pkg in marked,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp)
                                .clip(RoundedCornerShape(top, top, bottom, bottom))
                                .combinedClickable(
                                    onClick = {
                                        if (marked.isEmpty()) chosen = app
                                        else if (!app.locked) marked =
                                            if (app.pkg in marked) marked - app.pkg
                                            else marked + app.pkg
                                    },
                                    onLongClick = { if (!app.locked) marked = marked + app.pkg }
                                )
                        )
                    }
                }
            }
        }
    }

    if (legend) AlertDialog(
        onDismissRequest = { legend = false },
        title = { Text("O que significa") },
        confirmButton = { TextButton(onClick = { legend = false }) { Text("Entendi") } },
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
                Text("O exvent só fecha apps que estão na sua lista.")
                line(R.drawable.ic_block, "Está na sua lista")
                line(R.drawable.ic_cloud, "Pode sincronizar: não fecha se tiver notificação")
                line(R.drawable.ic_bolt, "Agressivo: fecha mesmo com notificação fixa")
                line(R.drawable.ic_music, "Tocando mídia: fica aberto")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Favorite, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Sem otimização de bateria: ignora o standby, mas ainda pode ser fechado")
                }
                Text("Standby: o Android limita o app, mas ele continua na memória.")
                Text("Fechar: parada forçada, o mesmo que \"Forçar parada\" nos ajustes.")
            }
        }
    )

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

    chosen?.let { app ->
        AppDialog(
            app, state.snapshot, status[app.pkg], now, inList = app.pkg in list, changes = changes,
            dismiss = { chosen = null }, setList = { setList(listOf(app.pkg), it) },
            onChange = { onChange(); reload++ }
        )
    }
}

@Composable
private fun ListSummary(total: Int, closed: Int, next: String?) = Card(
    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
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
            next ?: if (closed == total) "Tudo quieto por aqui" else "Sem contagem no momento",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun Stat(label: String, value: Int, modifier: Modifier) = Card(
    modifier, shape = RoundedCornerShape(24.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
) {
    Column(Modifier.padding(16.dp)) {
        Text("$value", style = MaterialTheme.typography.headlineMedium)
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun AppRow(
    app: AppItem, proc: Proc?, snapshot: Snapshot?, status: Status?, now: Long,
    inList: Boolean, sync: Boolean,
    aggressive: Boolean, marked: Boolean, modifier: Modifier
) {
    val context = LocalContext.current
    val description = when {
        proc != null -> {
            val type = when {
                proc.adj >= 900 -> " em cache"
                app.pkg in snapshot?.services.orEmpty() -> " de serviço"
                else -> ""
            }
            val word = if (proc.count == 1) "processo" else "processos"
            "${proc.count} $word$type · ${duration((now - proc.startedAt).coerceAtLeast(0))}"
        }
        app.lastUsed == 0L -> "(sem registro de uso)"
        else -> "(último: ${date(app.lastUsed)}, total: ${duration(app.totalUsed)})"
    }

    @Composable
    fun badge(icon: Int, meaning: String) = Icon(
        painterResource(icon), meaning,
        Modifier.size(20.dp).clickable { toast(context, meaning) },
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )

    ListItem(
        modifier = modifier,
        colors = ListItemDefaults.colors(
            containerColor = if (marked) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainer
        ),
        leadingContent = { Image(BitmapPainter(app.icon), null, Modifier.size(44.dp)) },
        headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (inList && status != null) {
                    val left = status.at?.let { " " + duration((it - now).coerceAtLeast(0)) }.orEmpty()
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            status.at != null -> MaterialTheme.colorScheme.tertiaryContainer
                            status.text.startsWith("Mantido") ->
                                MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Text(
                            status.text + left, Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                if (proc != null && app.lastUsed > 0 && app.pkg !in snapshot?.front.orEmpty()) {
                    // Há quanto tempo saiu do app; "now" força a atualização a cada segundo
                    val away = System.currentTimeMillis() - app.lastUsed + now * 0
                    Text(duration(away.coerceAtLeast(0)), style = MaterialTheme.typography.labelMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (app.pkg in snapshot?.playing.orEmpty()) {
                        badge(R.drawable.ic_music, "Tocando mídia")
                    }
                    if (sync) badge(R.drawable.ic_cloud, "Sincronização permitida")
                    if (aggressive) badge(R.drawable.ic_bolt, "Modo agressivo")
                    if (app.pkg in snapshot?.whitelist.orEmpty()) Icon(
                        Icons.Filled.Favorite, "Sem otimização de bateria",
                        Modifier.size(20.dp).clickable {
                            toast(context, "Sem otimização de bateria: ignora o standby, mas pode ser fechado")
                        }
                    )
                    if (inList) badge(R.drawable.ic_block, "Na lista")
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppDialog(
    app: AppItem, snapshot: Snapshot?, status: Status?, now: Long, inList: Boolean, changes: Int,
    dismiss: () -> Unit, setList: (Boolean) -> Unit, onChange: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val sync = remember(changes) { app.pkg in prefs.set("sync") }
    val aggressive = remember(changes) { app.pkg in prefs.set("aggressive") }
    val disabled = !app.enabled || app.suspended
    var confirm by remember { mutableStateOf(false) }

    fun toggle(key: String, on: Boolean) {
        prefs.put(key, if (on) prefs.set(key) + app.pkg else prefs.set(key) - app.pkg)
        onChange()
    }

    // O diálogo só fecha depois do comando, para a corrotina não ser cancelada
    fun command(vararg cmd: String, then: () -> Unit = {}) {
        scope.launch {
            val result = ShizukuShell.run(context, *cmd)
            if (result == null) toast(context, "Sem conexão com o Shizuku")
            else if (result.first != 0) toast(context, "Falhou: ${result.second.take(200)}")
            else then()
            onChange()
            dismiss()
        }
    }

    val user = userId.toString()
    fun toggleDisabled() {
        when {
            app.suspended -> command("pm", "unsuspend", "--user", user, app.pkg)
            !app.enabled -> command("pm", "enable", "--user", user, app.pkg)
            prefs.flag("suspend", false) -> command("pm", "suspend", "--user", user, app.pkg)
            else -> command("pm", "disable-user", "--user", user, app.pkg)
        }
    }

    ModalBottomSheet(onDismissRequest = dismiss) {
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .padding(start = 24.dp, end = 24.dp, bottom = 24.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(BitmapPainter(app.icon), null, Modifier.size(48.dp))
                    Spacer(Modifier.width(16.dp))
                    Text(app.label, style = MaterialTheme.typography.headlineSmall)
                }
                @Composable
                fun option(text: String, action: () -> Unit) = Text(
                    text, Modifier.fillMaxWidth().clickable(onClick = action)
                        .padding(vertical = 12.dp)
                )
                Text("API ${app.api} · ${app.pkg}", style = MaterialTheme.typography.bodySmall)
                if (inList && status != null) Text(
                    status.text + status.at?.let { " " + duration((it - now).coerceAtLeast(0)) }.orEmpty(),
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (app.pkg in snapshot?.whitelist.orEmpty()) Text(
                    "Sem otimização de bateria: o standby não vale para ele, a parada forçada vale.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall
                )
                option("Copiar nome do pacote") {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("pacote", app.pkg))
                    dismiss()
                }
                option("Informação do app") {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${app.pkg}")
                        )
                    )
                    dismiss()
                }
                val launch = context.packageManager.getLaunchIntentForPackage(app.pkg)
                if (launch != null && !disabled) option("Lançar") {
                    context.startActivity(launch)
                    dismiss()
                }
                if (!app.locked) {
                    option(if (inList) "Remover da lista" else "Adicionar à lista") {
                        setList(!inList)
                        dismiss()
                    }
                    if (inList) {
                        option(if (sync) "Não deixar mais sincronizar" else "Deixar sincronizar (não fecha com notificação)") {
                            toggle("sync", !sync)
                            dismiss()
                        }
                        option(if (aggressive) "Desligar modo agressivo" else "Modo agressivo (fecha mesmo com notificação)") {
                            toggle("aggressive", !aggressive)
                            dismiss()
                        }
                    }
                    option("Forçar parada agora") {
                        command("am", "force-stop", "--user", user, app.pkg)
                    }
                    option(if (disabled) "Ativar" else "Desativar") {
                        if (!disabled && app.kind != Kind.USER) confirm = true else toggleDisabled()
                    }
                } else {
                    if (disabled) option("Ativar") { toggleDisabled() }
                    if (inList) option("Remover da lista") {
                        setList(false)
                        dismiss()
                    }
                    Text(
                        if (app.kind == Kind.OS) "(Processo do Android)" else "(App protegido)",
                        Modifier.padding(vertical = 12.dp)
                    )
                }
                if (app.pkg in snapshot?.services.orEmpty()) Text("(Serviço em primeiro plano)")
            }
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Desativar app do sistema?") },
        text = { Text("Isso pode quebrar funções do celular. Você pode reativar na seção Desativados.") },
        confirmButton = {
            TextButton(onClick = { confirm = false; toggleDisabled() }) { Text("Desativar") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } }
    )
}

private fun batteryText(context: Context): String {
    val prediction = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(PowerManager::class.java).batteryDischargePrediction
    } else null
    return if (prediction == null) "O sistema não informa uma previsão agora."
    else "Tempo restante estimado: ${prediction.toHours()} h e ${prediction.toMinutes() % 60} min."
}
