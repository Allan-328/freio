package dev.freio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Ações de um app. Abre inteira e fecha com um gesto só. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    app: AppItem, proc: Proc?, status: Status?, now: () -> Long,
    inList: Boolean, sync: Boolean, aggressive: Boolean, whitelisted: Boolean,
    dismiss: () -> Unit, setList: (Boolean) -> Unit, toggle: (String, Boolean) -> Unit,
    close: () -> Unit, setDisabled: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val launch = remember(app.pkg, app.disabled) {
        context.packageManager.getLaunchIntentForPackage(app.pkg)
    }

    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app.pkg, 56.dp)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(app.label, style = MaterialTheme.typography.titleLarge)
                    Text(
                        app.pkg, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        when {
                            app.disabled -> "Desativado"
                            inList && status != null -> status.text + status.at
                                ?.let { " " + duration((it - now()).coerceAtLeast(0)) }.orEmpty()
                            proc != null -> "Aberto"
                            else -> "Fechado"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (proc != null) Text(
                        "${proc.count} processo(s) · ${memory(proc.rssKb)} · aberto " +
                            since((now() - proc.startedAt).coerceAtLeast(0)),
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (whitelisted) Text(
                        "Sem otimização de bateria: ignora o standby, mas pode ser fechado.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickAction(
                    "Abrir", rememberVectorPainter(Icons.Filled.PlayArrow),
                    launch != null && !app.disabled, Modifier.weight(1f)
                ) {
                    launch?.let { context.startActivity(it) }
                    dismiss()
                }
                QuickAction(
                    "Fechar", painterResource(R.drawable.ic_bolt),
                    !app.locked && proc != null, Modifier.weight(1f), close
                )
                QuickAction(
                    "Info", rememberVectorPainter(Icons.Filled.Info), true, Modifier.weight(1f)
                ) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${app.pkg}")
                        )
                    )
                    dismiss()
                }
            }

            Group {
                if (!app.locked || inList) Toggle(
                    "Fechar automaticamente", "Entra na sua lista", inList, setList
                )
                if (inList && !app.locked) {
                    Toggle("Deixar sincronizar", "Não fecha enquanto tiver notificação", sync) {
                        toggle("sync", it)
                    }
                    Toggle("Modo agressivo", "Fecha mesmo com notificação fixa", aggressive) {
                        toggle("aggressive", it)
                    }
                }
                if (app.locked) ListItem(
                    colors = transparent(),
                    leadingContent = { Icon(Icons.Filled.Lock, null) },
                    headlineContent = { Text("App protegido") },
                    supportingContent = { Text("Essencial para o celular; o Exvent não fecha") }
                )
            }

            Group {
                if (!app.locked || app.disabled) ListItem(
                    colors = transparent(),
                    modifier = Modifier.clickable {
                        if (app.disabled) setDisabled(false)
                        else if (app.kind != Kind.USER) confirm = true
                        else setDisabled(true)
                    },
                    leadingContent = { Icon(painterResource(R.drawable.ic_block), null) },
                    headlineContent = {
                        Text(if (app.disabled) "Reativar app" else "Desativar app")
                    },
                    supportingContent = {
                        Text(if (app.disabled) "Volta a funcionar" else "Não roda até você reativar")
                    }
                )
                ListItem(
                    colors = transparent(),
                    modifier = Modifier.clickable {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("pacote", app.pkg))
                        toast(context, "Nome do pacote copiado")
                    },
                    leadingContent = { Icon(Icons.Filled.Share, null) },
                    headlineContent = { Text("Copiar nome do pacote") }
                )
            }
        }
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Desativar app do sistema?") },
        text = { Text("Isso pode quebrar funções do celular. Dá para reativar em Desativados.") },
        confirmButton = {
            TextButton(onClick = { confirm = false; setDisabled(true) }) { Text("Desativar") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } }
    )
}

@Composable
private fun transparent() =
    ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)), content = content
)

@Composable
private fun Toggle(title: String, summary: String, checked: Boolean, set: (Boolean) -> Unit) =
    ListItem(
        colors = transparent(),
        modifier = Modifier.clickable { set(!checked) },
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = { Switch(checked, onCheckedChange = set) }
    )

@Composable
private fun QuickAction(
    label: String, icon: Painter, enabled: Boolean, modifier: Modifier, onClick: () -> Unit
) = FilledTonalButton(
    onClick = onClick, enabled = enabled, modifier = modifier,
    shape = RoundedCornerShape(20.dp), contentPadding = PaddingValues(vertical = 12.dp)
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null)
        Text(label)
    }
}
