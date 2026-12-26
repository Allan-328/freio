package dev.freio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    report.appendLine("Serviço do Freio: " + (result?.second?.trim() ?: "NÃO CONECTOU"))
    if (result == null) {
        report.appendLine("Último erro: ${ShizukuShell.lastError}")
        if (ShizukuShell.ready()) {
            report.appendLine("--- log do sistema ---")
            report.appendLine(withContext(Dispatchers.IO) { systemLog() })
        }
    }
    return report.toString()
}

/**
 * Plano B só para diagnóstico: sem o serviço, lê o log pelo newProcess do Shizuku
 * (privado nesta versão da API) para descobrir por que o serviço não subiu.
 */
private fun systemLog(): String = runCatching {
    val method = Shizuku::class.java.getDeclaredMethod(
        "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
    )
    method.isAccessible = true
    val command = "logcat -d -t 3000 | grep -iE 'dev\\.freio|UserService|ShizukuServer' | tail -n 60"
    val process = method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
    process.inputStream.bufferedReader().readText().take(12_000).also { process.destroy() }
        .ifBlank { "(nada sobre o Freio no log)" }
}.getOrElse { "não foi possível ler o log: $it" }

fun copy(context: Context, text: String) = context.getSystemService(ClipboardManager::class.java)
    .setPrimaryClip(ClipData.newPlainText("Freio", text))
