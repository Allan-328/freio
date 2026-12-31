package dev.freio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.provider.MediaStore
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import rikka.shizuku.Shizuku

private class Check(val name: String, val ok: Boolean, val detail: String)

/**
 * Confere, no próprio aparelho, cada leitura de que o motor depende. Como o exvent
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
        appendLine("Exvent: diagnóstico")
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
    line("Exvent") {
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

/** Tudo que ajuda a depurar, já filtrado para não ficar enorme. */
suspend fun fullReport(context: Context, summary: String): String {
    val out = StringBuilder(summary)
    val prefs = Prefs(context)
    out.appendLine("\n=== definições ===")
    listOf("method" to 0, "background" to 5, "inactive" to 5).forEach { (key, default) ->
        out.appendLine("$key=${prefs.int(key, default)}")
    }
    listOf("enabled", "noActivity", "music", "autoAggressive", "appOps").forEach {
        out.appendLine("$it=${prefs.flag(it, it in listOf("enabled", "noActivity", "music"))}")
    }
    out.appendLine("lista=${prefs.list}\nsync=${prefs.set("sync")}\nagressivos=${prefs.set("aggressive")}")
    out.appendLine("\n=== estado do motor ===")
    val now = android.os.SystemClock.elapsedRealtime()
    Engine.status.forEach { (pkg, s) ->
        out.appendLine("$pkg: ${s.text} ${s.at?.let { duration((it - now).coerceAtLeast(0)) }.orEmpty()}")
    }
    out.appendLine("\n=== registro ===\n" + prefs.text("log"))
    out.appendLine("\n=== quedas do Shizuku ===\n" + prefs.text("shizukuLog"))
    out.appendLine("\n=== logcat na última volta do Shizuku ===\n" + prefs.text("shizukuCause"))
    out.appendLine("\n=== histórico ===\n" + prefs.text("events").lines().take(60).joinToString("\n"))
    listOf(
        "reinícios do sistema" to
            "dumpsys dropbox | grep -E 'system_server_watchdog|SYSTEM_RESTART' | tail -n 20",
        "atividades" to "dumpsys activity activities | grep -E 'Resumed|Task\\{|ActivityRecord\\{|mode='",
        "recentes" to "dumpsys activity recents | grep -E 'Recent #|realActivity|mActivityComponent'",
        "mídia" to "dumpsys media_session | grep -E 'package=|PlaybackState|active='",
        "notificações" to "cmd notification list",
        "serviços" to "dumpsys activity services | grep -E 'ServiceRecord\\{|isForeground'",
        "standby" to prefs.list.joinToString("; ") { "echo $it \$(am get-inactive $it)" },
        "memória e bateria" to "dumpsys deviceidle whitelist | head -n 40",
        "log do app" to "logcat -d -t 2000 --pid=${android.os.Process.myPid()} | grep -E ' [EWF] ' | grep -v -E 'InsetsSource|BpBinder|setInheritRt|HWUI|Bitmap|Unknown chunk' | tail -n 100"
    ).forEach { (name, command) ->
        val result = ShizukuShell.run(context, "sh", "-c", "($command) 2>&1 | head -n 250")
        out.appendLine("\n=== $name ===\n" + (result?.second ?: "sem Shizuku"))
    }
    return out.toString()
}

fun save(context: Context, text: String): String = runCatching {
    if (Build.VERSION.SDK_INT < 29) {
        copy(context, text.take(100_000))
        return "Copiado para a área de transferência"
    }
    val name = "Exvent-diagnostico-${System.currentTimeMillis() / 1000}.txt"
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
    }
    val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
    context.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
    "Salvo em Downloads: $name"
}.getOrElse { "Não foi possível salvar: $it" }

fun copy(context: Context, text: String) = context.getSystemService(ClipboardManager::class.java)
    .setPrimaryClip(ClipData.newPlainText("exvent", text))
