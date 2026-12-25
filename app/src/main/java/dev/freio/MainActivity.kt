package dev.freio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.widget.Toast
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

data class AppItem(val pkg: String, val label: String, val icon: ImageBitmap)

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
    val hidden = protectedPackages(context)
    return pm.getInstalledApplications(0)
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName !in hidden }
        .map {
            val drawable = it.loadIcon(pm)
            val bitmap = android.graphics.Bitmap.createBitmap(
                96, 96, android.graphics.Bitmap.Config.ARGB_8888
            )
            drawable.setBounds(0, 0, 96, 96)
            drawable.draw(android.graphics.Canvas(bitmap))
            AppItem(it.packageName, it.loadLabel(pm).toString(), bitmap.asImageBitmap())
        }
        .sortedBy { it.label.lowercase() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(ready: Boolean, askPermission: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var selected by remember { mutableStateOf(prefs.selected) }
    var mode by remember { mutableStateOf(prefs.mode) }
    var auto by remember { mutableStateOf(prefs.auto) }
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<AppItem>?>(null) {
        value = withContext(Dispatchers.IO) { loadApps(context) }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Freio") }) },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (ready && selected.isNotEmpty()) {
                ExtendedFloatingActionButton(onClick = {
                    scope.launch {
                        val n = ShizukuShell.apply(context, selected, mode)
                        snackbar.showSnackbar(
                            if (n == null) "Sem conexão com o Shizuku" else "$n app(s) freado(s)"
                        )
                    }
                }) { Text("Frear agora (${selected.size})") }
            }
        }
    ) { padding ->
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
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Mode.entries.forEachIndexed { i, m ->
                            SegmentedButton(
                                selected = mode == m,
                                onClick = { mode = m; prefs.mode = m },
                                shape = SegmentedButtonDefaults.itemShape(i, Mode.entries.size)
                            ) { Text(if (m == Mode.STOP) "Forçar parada" else "Standby") }
                        }
                    }
                    ListItem(
                        headlineContent = { Text("Frear ao apagar a tela") },
                        trailingContent = {
                            Switch(checked = auto, onCheckedChange = {
                                auto = it
                                prefs.auto = it
                                val service = Intent(context, ScreenOffService::class.java)
                                if (it) context.startForegroundService(service)
                                else context.stopService(service)
                            })
                        }
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Buscar app") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            val list = apps
            if (list == null) item {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            } else items(
                list.filter { it.label.contains(query, true) || it.pkg.contains(query, true) },
                key = { it.pkg }
            ) { app ->
                fun toggle() {
                    selected = if (app.pkg in selected) selected - app.pkg else selected + app.pkg
                    prefs.selected = selected
                }
                ListItem(
                    modifier = Modifier.clickable { toggle() },
                    leadingContent = {
                        Image(BitmapPainter(app.icon), null, Modifier.size(40.dp))
                    },
                    headlineContent = { Text(app.label) },
                    supportingContent = { Text(app.pkg) },
                    trailingContent = {
                        Box(contentAlignment = Alignment.Center) {
                            Checkbox(app.pkg in selected, onCheckedChange = { toggle() })
                        }
                    }
                )
            }
        }
    }
}
