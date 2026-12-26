package dev.freio

import android.content.Context
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageScaffold(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = {
                IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") }
            }
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
            content = content
        )
    }
}

@Composable
private fun Header(text: String) = Text(
    text, Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
    color = MaterialTheme.colorScheme.primary
)

private val timeouts = listOf(
    1 to "1 minuto", 5 to "5 minutos", 15 to "15 minutos", 30 to "30 minutos",
    60 to "1 hora", -1 to "muito longo"
)
private val inactiveTimeouts = listOf(
    5 to "5 minutos", 15 to "15 minutos", 30 to "30 minutos", 60 to "1 hora",
    180 to "3 horas", 360 to "6 horas"
)

@Composable
fun SettingsScreen(ready: Boolean, onChange: () -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var version by remember { mutableIntStateOf(0) }
    fun changed() { version++; onChange() }

    @Composable
    fun switch(
        key: String, title: String, summary: String, default: Boolean
    ) {
        val checked = remember(version) { prefs.flag(key, default) }
        fun set(value: Boolean) { prefs.put(key, value); changed() }
        ListItem(
            modifier = Modifier.clickable { set(!checked) },
            headlineContent = { Text(title) },
            supportingContent = { Text(summary) },
            trailingContent = { Switch(checked, onCheckedChange = ::set) }
        )
    }

    @Composable
    fun choice(key: String, title: String, options: List<Pair<Int, String>>, default: Int) {
        var open by remember { mutableStateOf(false) }
        val value = remember(version) { prefs.int(key, default) }
        ListItem(
            modifier = Modifier.clickable { open = true },
            headlineContent = { Text(title) },
            supportingContent = { Text(options.firstOrNull { it.first == value }?.second ?: "") }
        )
        if (open) AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Cancelar") } },
            text = {
                Column {
                    options.forEach { (option, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                prefs.put(key, option); changed(); open = false
                            }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(option == value, null)
                            Spacer(Modifier.width(12.dp))
                            Text(label)
                        }
                    }
                }
            }
        )
    }

    PageScaffold("Definições", back) {
        Header("Lista")
        switch("enabled", "Ativar Pulso", "Age apenas nos apps da lista", true)
        choice(
            "method", "Método de freio",
            listOf(
                0 to "Standby e depois forçar parada",
                1 to "Apenas standby, sem forçar parada",
                2 to "Apenas forçar parada, sem standby"
            ), 0
        )
        choice("background", "Tempo limite em segundo plano", timeouts, 5)
        choice("inactive", "Tempo limite inativo (depois do standby)", inactiveTimeouts, 5)
        switch(
            "noActivity", "Parar apps sem tela",
            "Força a parada de apps que acordaram sozinhos, sem serem abertos", true
        )

        Header("Recursos avançados")
        choice("theme", "Tema", listOf(0 to "Sistema", 1 to "Claro", 2 to "Escuro", 3 to "Preto"), 0)
        switch("showCore", "Mostrar apps de núcleo", "Mesma assinatura do framework", true)
        switch("showAll", "Mostrar apps do Android", "Processos do sistema, que não são freados", true)
        switch("showAndroid", "Mostrar o Sistema Android", "O processo \"android\"", true)

        Header("Recursos otimizados")
        switch(
            "music", "Otimizar player de música",
            "Não freia enquanto toca; não força a parada se pausado com notificação", true
        )
        switch(
            "autoAggressive", "Auto agressivo",
            "Trata como agressivo quem roda como serviço com notificação", false
        )
        switch(
            "appOps", "App ops",
            "Bloqueia a execução em segundo plano dos apps da lista. Pode causar falhas", false
        )
        switch("suspend", "Suspender em vez de desativar", "O ícone continua na tela inicial", false)

        Header("Sobre")
        ListItem(
            headlineContent = { Text("Status do sistema") },
            supportingContent = { Text(status(context, ready)) }
        )
    }
}

private fun status(context: Context, ready: Boolean): String {
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
    val shizuku = if (!ready) "desconectado" else
        "conectado (" + (if (rikka.shizuku.Shizuku.getUid() == 0) "root" else "shell") + ")"
    return "Pulso $version\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
        "Shizuku: $shizuku\nSuspender apps: " + if (Build.VERSION.SDK_INT >= 28) "suportado" else "não"
}

@Composable
fun CommandScreen(back: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    var command by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(prefs.text("history").split('\n').filter { it.isNotBlank() }) }

    fun send() {
        val text = command.trim()
        if (text.isEmpty()) return
        history = (listOf(text) + (history - text)).take(10)
        prefs.put("history", history.joinToString("\n"))
        output = "Executando…"
        scope.launch {
            val result = ShizukuShell.run(context, "sh", "-c", text)
            output = if (result == null) "Sem conexão com o Shizuku"
            else "${result.second}\n[saída ${result.first}]"
        }
    }

    PageScaffold("Executar comando", back) {
        Column(Modifier.padding(16.dp)) {
            Text("O comando roda com privilégios de shell. Use por sua conta e risco.")
            OutlinedTextField(
                value = command, onValueChange = { command = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                label = { Text("Comando") },
                trailingIcon = {
                    IconButton(onClick = ::send) {
                        Icon(Icons.AutoMirrored.Filled.Send, "Executar")
                    }
                }
            )
            if (output.isEmpty()) history.forEach {
                Text(it, Modifier.fillMaxWidth().clickable { command = it }.padding(vertical = 8.dp))
            } else SelectionContainer {
                Text(output, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
fun LogScreen(back: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("Carregando…") }
    LaunchedEffect(Unit) {
        text = ShizukuShell.log(context)?.ifEmpty { "Nenhuma ação ainda." }
            ?: "Sem conexão com o Shizuku"
    }
    PageScaffold("Registro de ações", back) {
        SelectionContainer { Text(text, Modifier.padding(16.dp)) }
    }
}

@Composable
fun DiagnosticScreen(back: () -> Unit) {
    val context = LocalContext.current
    var report by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { report = diagnose(context) }
    PageScaffold("Diagnóstico", back) {
        Column(Modifier.padding(16.dp)) {
            val text = report
            if (text == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                Button(onClick = { copy(context, text) }) { Text("Copiar resumo") }
                val scope = rememberCoroutineScope()
                var saved by remember { mutableStateOf<String?>(null) }
                FilledTonalButton(onClick = {
                    saved = "Coletando…"
                    scope.launch { saved = save(context, fullReport(context, text)) }
                }) { Text("Salvar relatório completo") }
                saved?.let { Text(it) }
                Text("O completo tem nomes de apps e pode citar músicas e links abertos.")
                Spacer(Modifier.height(12.dp))
                SelectionContainer { Text(text, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

@Composable
fun GuideScreen(back: () -> Unit) {
    PageScaffold("Guia", back) {
        Text(
            """
            Toque em um app para ver as ações. Segure para marcar vários.

            O Pulso só age nos apps da lista. Ao sair de um deles, o tempo em segundo plano começa a contar. Depois vem o standby e, após o tempo inativo, a parada forçada. Tirar o app dos recentes força a parada.

            Apps com serviço e notificação são poupados, a não ser que sejam agressivos.

            Permitir sincronização: o app não entra em standby e não é parado enquanto tiver notificação ou serviço.

            Ícones: proibido = na lista; nuvem = sincronização; raio = agressivo; nota = tocando; coração = fora da otimização de bateria.

            O motor roda enquanto a notificação Pulso ativo existir. No Xiaomi, ative o início automático e deixe a bateria sem restrições. Depois de reiniciar o celular, inicie o Shizuku e abra o Pulso.
            """.trimIndent(),
            Modifier.padding(16.dp)
        )
    }
}
