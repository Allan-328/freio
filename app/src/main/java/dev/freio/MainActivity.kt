package dev.freio

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import rikka.shizuku.Shizuku

enum class Page { HOME, SETTINGS, COMMAND, LOG, GUIDE, DIAGNOSTIC }

private val sharedHome = HomeState()

class MainActivity : ComponentActivity() {
    private var shizukuReady by mutableStateOf(false)

    private val onBinder = Shizuku.OnBinderReceivedListener { refresh() }
    private val onDead = Shizuku.OnBinderDeadListener { refresh() }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    private fun refresh() { shizukuReady = ShizukuShell.ready() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPermission)

        setContent {
            val prefs = remember { Prefs(this) }
            var theme by remember { mutableIntStateOf(prefs.int("theme", 0)) }
            var page by remember {
                mutableStateOf(
                    if (intent?.getStringExtra("page") == "history") Page.LOG else Page.HOME
                )
            }
            var changes by remember { mutableIntStateOf(0) }
            val home = sharedHome

            // Reenvia as regras ao conectar e a cada mudança
            LaunchedEffect(shizukuReady, changes) {
                if (shizukuReady) {
                    ShizukuShell.run(this@MainActivity, "appops", "set", packageName,
                        "GET_USAGE_STATS", "allow")
                    ShizukuShell.sync(this@MainActivity)
                }
            }

            FreioTheme(theme) {
                BackHandler(page != Page.HOME) { page = Page.HOME }
                when (page) {
                    Page.HOME -> HomeScreen(
                        home, shizukuReady, changes, ::askPermission,
                        onChange = { changes++ }, open = { page = it }
                    )
                    Page.SETTINGS -> SettingsScreen(
                        shizukuReady,
                        onChange = { theme = prefs.int("theme", 0); changes++ },
                        back = { page = Page.HOME }
                    )
                    Page.COMMAND -> CommandScreen { page = Page.HOME }
                    Page.LOG -> HistoryScreen { page = Page.HOME }
                    Page.DIAGNOSTIC -> DiagnosticScreen { page = Page.HOME }
                    Page.GUIDE -> GuideScreen { page = Page.HOME }
                }
            }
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
                toast("Libere o Exvent dentro do app Shizuku")
            else -> Shizuku.requestPermission(1)
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}

/** 0 = sistema, 1 = claro, 2 = escuro, 3 = preto. Cores do Material You no Android 12+. */
@Composable
fun FreioTheme(theme: Int, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = theme >= 2 || (theme == 0 && isSystemInDarkTheme())
    var colors = when {
        Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    if (theme == 3) colors = colors.copy(background = Color.Black, surface = Color.Black)
    MaterialTheme(colorScheme = colors, content = content)
}
