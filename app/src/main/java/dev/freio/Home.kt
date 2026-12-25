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
import androidx.compose.foundation.lazy.items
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
    var tab by mutableStateOf("Usuário")
    var sort by mutableStateOf(Sort.NAME)
    var repository: AppRepository? = null
}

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
    var overflow by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var onlyImportant by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<AppItem?>(null) }
    var marked by remember { mutableStateOf(emptySet<String>()) }
    var battery by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val sync = remember(changes) { prefs.set("sync") }
    val aggressive = remember(changes) { prefs.set("aggressive") }

    // Atualiza a cada 3 s, só com a tela visível
    LaunchedEffect(ready, reload, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val repository = state.repository
                    ?: AppRepository(context.applicationContext).also { state.repository = it }
                state.apps = withContext(Dispatchers.IO) { repository.load() }
                state.snapshot = if (ready) ShizukuShell.snapshot(context) else null
                delay(3_000)
            }
        }
    }

    fun setList(packages: Collection<String>, add: Boolean) {
        val locked = state.apps.orEmpty().filter { it.locked }.map { it.pkg }.toSet()
        list = if (add) prefs.list + (packages - locked) else prefs.list - packages.toSet()
        prefs.put("selected", list)
        onChange()
        if (prefs.flag("appOps", false)) scope.launch {
            packages.filter { it !in locked }.forEach {
                setBackgroundRestriction(context, it, add && it !in prefs.set("sync"))
            }
        }
    }

    BackHandler(marked.isNotEmpty() || query != null) { marked = emptySet(); query = null }

    val showCore = prefs.flag("showCore", true)
    val showAll = prefs.flag("showAll", true)
    val tabs = listOfNotNull(
        "Usuário", "Sistema", "Núcleo".takeIf { showCore }, "Os apps".takeIf { showAll }
    )
    if (state.tab !in tabs) state.tab = tabs.first()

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
                        "Freio", Modifier.padding(16.dp),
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
                            if (q == null) Text("Freio")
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
                            Box {
                                IconButton(onClick = { overflow = true }) {
                                    Icon(Icons.Filled.MoreVert, "Mais")
                                }
                                DropdownMenu(overflow, onDismissRequest = { overflow = false }) {
                                    listOf("Importante" to true, "Todos" to false)
                                        .forEach { (text, value) ->
                                            DropdownMenuItem(
                                                text = { Text(text) },
                                                trailingIcon = {
                                                    RadioButton(onlyImportant == value, null)
                                                },
                                                onClick = {
                                                    onlyImportant = value; overflow = false
                                                }
                                            )
                                        }
                                }
                            }
                        }
                    )
                    PrimaryTabRow(selectedTabIndex = tabs.indexOf(state.tab).coerceAtLeast(0)) {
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
                        val n = brakeNow(context, prefs)
                        reload++
                        snackbar.showSnackbar(
                            if (n == null) "Sem conexão com o Shizuku" else "$n app(s) freado(s)"
                        )
                    }
                }) { Text("Frear agora") }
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
            val visible = state.apps.orEmpty()
                .filter {
                    it.kind == kind && (showAndroid || it.pkg != "android") &&
                        (it.label.contains(q, true) || it.pkg.contains(q, true))
                }
                .sortedWith(state.sort, running)

            fun section(app: AppItem): String {
                val proc = running[app.pkg]
                return when {
                    !app.enabled || app.suspended -> "Desativados"
                    app.pkg in snapshot?.front.orEmpty() -> "Primeiro plano"
                    proc != null && proc.adj < 0 -> "Persistente"
                    proc != null && proc.adj >= 900 -> "Ignorados (em cache)"
                    proc != null -> "Executando"
                    app.stopped -> "Encerrados"
                    else -> "Em espera"
                }
            }
            val grouped = visible.groupBy(::section)
            val order = listOf(
                "Primeiro plano", "Persistente", "Executando", "Ignorados (em cache)",
                "Desativados", "Em espera", "Encerrados"
            )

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
                    Text("Freio desativado nas definições", Modifier.padding(16.dp))
                }
                if (state.apps == null) item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                }
                order.forEach { title ->
                    val apps = grouped[title].orEmpty().filter {
                        !onlyImportant || it.pkg in list ||
                            (title != "Encerrados" && title != "Em espera")
                    }
                    if (apps.isEmpty()) return@forEach
                    item(key = title) {
                        Row(
                            Modifier.fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                title, Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text("${apps.size}")
                        }
                    }
                    items(apps, key = { it.pkg }) { app ->
                        AppRow(
                            app, running[app.pkg], snapshot,
                            inList = app.pkg in list, sync = app.pkg in sync,
                            aggressive = app.pkg in aggressive, marked = app.pkg in marked,
                            modifier = Modifier.combinedClickable(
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
            app, state.snapshot, inList = app.pkg in list, changes = changes,
            dismiss = { chosen = null }, setList = { setList(listOf(app.pkg), it) },
            onChange = { onChange(); reload++ }
        )
    }
}

@Composable
private fun AppRow(
    app: AppItem, proc: Proc?, snapshot: Snapshot?, inList: Boolean, sync: Boolean,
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
            "${proc.count} $word$type, ativo há ${proc.time}"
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
            else MaterialTheme.colorScheme.surface
        ),
        leadingContent = { Image(BitmapPainter(app.icon), null, Modifier.size(44.dp)) },
        headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(description, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                if (inList && app.lastUsed > 0 && app.pkg !in snapshot?.front.orEmpty()) {
                    Text(duration((System.currentTimeMillis() - app.lastUsed).coerceAtLeast(0)))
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
                            toast(context, "Fora da otimização de bateria: não entra em standby")
                        }
                    )
                    if (inList) badge(R.drawable.ic_block, "Na lista Freio")
                }
            }
        }
    )
}

@Composable
private fun AppDialog(
    app: AppItem, snapshot: Snapshot?, inList: Boolean, changes: Int,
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

    AlertDialog(
        onDismissRequest = dismiss,
        icon = { Image(BitmapPainter(app.icon), null, Modifier.size(40.dp)) },
        title = { Text(app.label) },
        confirmButton = { TextButton(onClick = dismiss) { Text("Fechar") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                @Composable
                fun option(text: String, action: () -> Unit) = Text(
                    text, Modifier.fillMaxWidth().clickable(onClick = action)
                        .padding(vertical = 12.dp)
                )
                Text("API ${app.api} · ${app.pkg}", style = MaterialTheme.typography.bodySmall)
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
                    option(if (inList) "Remover da lista Freio" else "Adicionar à lista Freio") {
                        setList(!inList)
                        dismiss()
                    }
                    if (inList) {
                        option(if (sync) "Não permitir sincronização" else "Permitir sincronização") {
                            toggle("sync", !sync)
                            if (prefs.flag("appOps", false)) scope.launch {
                                setBackgroundRestriction(context, app.pkg, sync)
                                dismiss()
                            } else dismiss()
                        }
                        option(if (aggressive) "Remover agressivo" else "Definir agressivo") {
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
                    Text(
                        if (app.kind == Kind.OS) "(Processo do Android)" else "(App protegido)",
                        Modifier.padding(vertical = 12.dp)
                    )
                }
                if (app.pkg in snapshot?.services.orEmpty()) Text("(Serviço em primeiro plano)")
            }
        }
    )

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Desativar app do sistema?") },
        text = { Text("Isso pode quebrar funções do celular. Você pode reativar em Desativados.") },
        confirmButton = {
            TextButton(onClick = { confirm = false; toggleDisabled() }) { Text("Desativar") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } }
    )
}

/** App ops: impede que o app rode em segundo plano. */
suspend fun setBackgroundRestriction(context: Context, pkg: String, restrict: Boolean) {
    val mode = if (restrict) "ignore" else "allow"
    listOf("RUN_IN_BACKGROUND", "RUN_ANY_IN_BACKGROUND").forEach {
        ShizukuShell.run(context, "cmd", "appops", "set", "--user", userId.toString(), pkg, it, mode)
    }
}

/** Freia já os apps da lista que estão rodando, poupando tela atual e música. */
private suspend fun brakeNow(context: Context, prefs: Prefs): Int? {
    val snapshot = ShizukuShell.snapshot(context) ?: return null
    val spared = snapshot.front + protectedPackages(context) +
        if (prefs.flag("music", true)) snapshot.playing else emptySet()
    return (prefs.list - spared).filter { it in snapshot.running }.count { pkg ->
        val user = userId.toString()
        val result = if (prefs.method == Method.STANDBY_ONLY) {
            ShizukuShell.run(context, "am", "set-inactive", "--user", user, pkg, "true")
        } else {
            ShizukuShell.run(context, "am", "force-stop", "--user", user, pkg)
        }
        result?.first == 0
    }
}

private fun batteryText(context: Context): String {
    val prediction = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(PowerManager::class.java).batteryDischargePrediction
    } else null
    return if (prediction == null) "O sistema não informa uma previsão agora."
    else "Tempo restante estimado: ${prediction.toHours()} h e ${prediction.toMinutes() % 60} min."
}
