package dev.freio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

data class AppItem(
    val pkg: String, val label: String, val icon: ImageBitmap,
    val system: Boolean, val core: Boolean, val locked: Boolean
)

class MainActivity : ComponentActivity() {
    private var shizukuReady by mutableStateOf(false)

    private val onBinder = Shizuku.OnBinderReceivedListener { refresh() }
    private val onDead = Shizuku.OnBinderDeadListener { refresh() }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    private fun refresh() { shizukuReady = ShizukuShell.ready() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPermission)
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        if (Prefs(this).auto) startForegroundService(Intent(this, ScreenOffService::class.java))

        setContent {
            FreioTheme { Screen(shizukuReady, ::askPermission) }
        }
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeBinderDeadListener(onDead)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        super.onDestroy()
    }

    private fun askPermission() {
        when {
            !Shizuku.pingBinder() -> toast("Abra o Shizuku e inicie o serviço")
            Shizuku.isPreV11() -> toast("Atualize o Shizuku")
            Shizuku.shouldShowRequestPermissionRationale() ->
                toast("Libere o Freio dentro do app Shizuku")
            else -> Shizuku.requestPermission(1)
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}

@Composable
fun FreioTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = when {
        Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

private fun loadApps(context: Context): List<AppItem> {
    val pm = context.packageManager
    val protected = protectedPackages(context)
    return pm.getInstalledApplications(0)
        .map {
            val drawable = it.loadIcon(pm)
            val bitmap = android.graphics.Bitmap.createBitmap(
                96, 96, android.graphics.Bitmap.Config.ARGB_8888
            )
            drawable.setBounds(0, 0, 96, 96)
            drawable.draw(android.graphics.Canvas(bitmap))
            val core = it.uid % 100_000 < 10_000
            AppItem(
                it.packageName, it.loadLabel(pm).toString(), bitmap.asImageBitmap(),
                system = it.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                core = core,
                locked = core || it.packageName in protected
            )
        }
        .sortedBy { it.label.lowercase() }
}

private val TABS = listOf("Usuário", "Sistema", "Núcleo", "Todos")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(ready: Boolean, askPermission: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var selected by remember { mutableStateOf(prefs.selected) }
    var mode by remember { mutableStateOf(prefs.mode) }
    var auto by remember { mutableStateOf(prefs.auto) }
    var query by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    val apps by produceState<List<AppItem>?>(null) {
        value = withContext(Dispatchers.IO) { loadApps(context) }
    }

    // Atualiza os processos a cada 3 s, só com a tela do app visível
    LaunchedEffect(ready, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                snapshot = if (ready) ShizukuShell.snapshot(context) else null
                delay(3_000)
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        val q = query
                        if (q == null) Text("Freio")
                        else TextField(
                            value = q,
                            onValueChange = { query = it },
                            placeholder = { Text("Buscar app") },
                            singleLine = true
                        )
                    },
                    actions = {
                        IconButton(onClick = { query = if (query == null) "" else null }) {
                            Icon(
                                if (query == null) Icons.Filled.Search else Icons.Filled.Close,
                                "Buscar"
                            )
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Filled.MoreVert, "Menu")
                            }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                Mode.entries.forEach { m ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(if (m == Mode.STOP) "Forçar parada" else "Standby")
                                        },
                                        trailingIcon = { RadioButton(mode == m, onClick = null) },
                                        onClick = { mode = m; prefs.mode = m; menu = false }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Frear ao apagar a tela") },
                                    trailingIcon = { Checkbox(auto, onCheckedChange = null) },
                                    onClick = {
                                        auto = !auto
                                        prefs.auto = auto
                                        val service = Intent(context, ScreenOffService::class.java)
                                        if (auto) context.startForegroundService(service)
                                        else context.stopService(service)
                                        menu = false
                                    }
                                )
                            }
                        }
                    }
                )
                PrimaryTabRow(selectedTabIndex = tab) {
                    TABS.forEachIndexed { i, name ->
                        Tab(tab == i, onClick = { tab = i }, text = { Text(name, maxLines = 1) })
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (ready && selected.isNotEmpty()) {
                ExtendedFloatingActionButton(onClick = {
                    scope.launch {
                        val n = ShizukuShell.apply(context, selected, mode)
                        snapshot = ShizukuShell.snapshot(context)
                        snackbar.showSnackbar(
                            if (n == null) "Sem conexão com o Shizuku" else "$n app(s) freado(s)"
                        )
                    }
                }) { Text("Frear agora (${selected.size})") }
            }
        }
    ) { padding ->
        val q = query.orEmpty()
        val visible = apps.orEmpty().filter {
            (tab == 3 || tab == (if (it.core) 2 else if (it.system) 1 else 0)) &&
                (it.label.contains(q, true) || it.pkg.contains(q, true))
        }
        val running = snapshot?.running.orEmpty()
        val front = visible.filter { it.pkg == snapshot?.foreground }
        val active = visible.filter { it.pkg in running && it !in front }
        val rest = visible.filter { it !in front && it !in active }
        val sections = listOf(
            "Primeiro plano" to front,
            "Executando" to active,
            "Na lista, parados" to rest.filter { it.pkg in selected },
            (if (snapshot == null) "Apps" else "Sem processos") to
                rest.filter { it.pkg !in selected }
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
            if (apps == null) item {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            }
            sections.filter { it.second.isNotEmpty() }.forEach { (title, list) ->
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
                        Text("${list.size}", textAlign = TextAlign.End)
                    }
                }
                items(list, key = { it.pkg }) { app ->
                    val proc = running[app.pkg]
                    val inList = app.pkg in selected
                    fun toggle() {
                        if (app.locked) return
                        selected = if (inList) selected - app.pkg else selected + app.pkg
                        prefs.selected = selected
                    }
                    ListItem(
                        modifier = Modifier.clickable(enabled = !app.locked) { toggle() },
                        leadingContent = {
                            Image(BitmapPainter(app.icon), null, Modifier.size(44.dp))
                        },
                        headlineContent = {
                            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            val text = when {
                                proc == null -> app.pkg
                                proc.count == 1 -> "1 processo, executando ${proc.time}"
                                else -> "${proc.count} processos, executando ${proc.time}"
                            }
                            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = {
                            if (!app.locked) RadioButton(inList, onClick = { toggle() })
                        }
                    )
                }
            }
        }
    }
}
