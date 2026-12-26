package dev.freio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import rikka.shizuku.Shizuku

private class Check(val name: String, val ok: Boolean, val detail: String)

/**
 * Confere, no próprio aparelho, cada leitura de que o motor depende. Como o Freio
 * está aberto enquanto isso roda, ele mesmo serve de cobaia.
 */
suspend fun diagnose(context: Context): String {
    val me = context.packageName
    val checks = mutableListOf<Check>()
    val samples = StringBuilder()

    suspend fun check(
        name: String, command: String, sample: String,
        test: (String) -> Pair<Boolean, String>
    ) {
        // Filtra no aparelho: a saída completa não cabe no Binder
        val result = ShizukuShell.run(
            context, "sh", "-c", "$command | grep -E '$sample' | head -c 90000"
        )
        val (ok, detail) = if (result == null) false to "sem conexão com o Shizuku"
        else runCatching { test(result.second) }.getOrElse { false to "erro: ${it.message}" }
        checks += Check(name, ok, detail)
        if (!ok && result != null) {
            samples.appendLine("--- $name ---")
            samples.appendLine(result.second.lineSequence().take(15).joinToString("\n"))
        }
    }

    val connection = connectionReport(context)

    check(
        "App na tela", "dumpsys activity activities", "Task\\{|ActivityRecord\\{|ResumedActivity"
    ) { out ->
        val front = Parse.activities(out, userId)?.first
        (front != null && me in front) to "em primeiro plano: ${front ?: "formato desconhecido"}"
    }
    check("Processos", "ps -A -w -o PID,UID,ETIME,RSS,NAME", ".") { out ->
        val all = Parse.processes(out, userId)
        all.any { it.pkg == me } to "${all.size} processos lidos"
    }
    check(
        "Recentes", "dumpsys activity recents",
        "Recent #|RECENT TASKS|realActivity|mActivityComponent|baseActivity"
    ) { out ->
        val recents = Parse.recents(out)
        (recents != null && me in recents) to "${recents?.size ?: 0} apps nos recentes"
    }
    check("Música", "dumpsys media_session", "MEDIA SESSION|package=|PlaybackState") { out ->
        val (playing, sessions) = Parse.media(out)
        ("MEDIA SESSION" in out) to "sessões: ${sessions.size}, tocando: $playing"
    }
    check("Notificações", "cmd notification list", ".") { out ->
        val apps = Parse.notifications(out)
        apps.isNotEmpty() to "${apps.size} apps com notificação"
    }
    check(
        "Serviços", "dumpsys activity services",
        "ACTIVITY MANAGER SERVICES|ServiceRecord\\{|isForeground"
    ) { out ->
        val apps = Parse.foregroundServices(out)
        apps.isNotEmpty() to "${apps.size} apps com serviço em primeiro plano"
    }

    return buildString {
        appendLine("Freio: diagnóstico")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        append(connection)
        checks.forEach { appendLine("${if (it.ok) "OK    " else "FALHOU"} ${it.name}: ${it.detail}") }
        append(samples)
    }
}

private suspend fun connectionReport(context: Context): String {
    val report = StringBuilder()
    fun line(name: String, value: () -> Any?) {
        report.appendLine("$name: " + runCatching { value() }.getOrElse { "erro $it" })
    }
    line("Freio") {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }
    line("Shizuku respondendo") { Shizuku.pingBinder() }
    line("Versão do Shizuku") { "${Shizuku.getVersion()}.${Shizuku.getServerPatchVersion()}" }
    line("Permissão concedida") {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }
    line("Shizuku uid") { Shizuku.getUid() }
    val result = ShizukuShell.run(context, "id")
    report.appendLine("Comando de teste: " + (result?.second?.trim() ?: "sem Shizuku"))
    report.appendLine("Últimas ações: " + Prefs(context).text("log").lines().take(5))
    return report.toString()
}

fun copy(context: Context, text: String) = context.getSystemService(ClipboardManager::class.java)
    .setPrimaryClip(ClipData.newPlainText("Freio", text))
