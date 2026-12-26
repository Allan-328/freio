package dev.freio

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun HistoryScreen(back: () -> Unit) {
    val context = LocalContext.current
    val events = remember { History.parse(Prefs(context).text("events")) }
    val names = remember(events) {
        events.map { it.pkg }.distinct().associateWith { appLabel(context, it) }
    }
    val stats = remember(events) {
        History.stats(events, System.currentTimeMillis() - 24 * HOUR)
    }
    PageScaffold("Histórico", back) {
        if (events.isEmpty()) {
            Text("Nada ainda. O histórico começa a contar nesta versão.", Modifier.padding(16.dp))
            return@PageScaffold
        }
        Header("Últimas 24 horas")
        stats.forEach { app ->
            ListItem(
                leadingContent = { AppIcon(app.pkg, 40.dp) },
                headlineContent = { Text(names.getValue(app.pkg)) },
                supportingContent = {
                    Text(
                        "Fechado ${app.closes}×" +
                            (if (app.alone > 0) " · ${app.alone}× voltou sozinho" else "") +
                            " · último ${date(app.last)}"
                    )
                }
            )
        }
        Header("Últimas ações")
        events.take(60).forEach { event ->
            ListItem(
                headlineContent = { Text(names.getValue(event.pkg)) },
                supportingContent = {
                    Text(
                        (if (event.action == Action.STOP) "Fechado" else "Standby") +
                            if (event.alone) " · tinha voltado sozinho" else ""
                    )
                },
                trailingContent = { Text(date(event.at)) }
            )
        }
    }
}
