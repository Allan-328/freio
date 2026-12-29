package dev.freio

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.InputStream
import kotlin.concurrent.thread

/**
 * Comandos com privilégio de shell pelo newProcess do Shizuku.
 *
 * O UserService, caminho recomendado, não sobe em alguns aparelhos com Android 16.
 * O newProcess é privado nesta versão da API (por isso a reflexão) e roda dentro do
 * próprio servidor do Shizuku, sem criar um processo Java para o app.
 */
object Shell {
    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
    }

    /*
     * A saída vai primeiro para um arquivo e só depois para o app. Ligado direto ao
     * app, um dumpsys fica parado quando o app não lê (processo congelado), e com ele
     * o system_server, que escreve segurando a trava global: o watchdog então
     * reinicia o Android.
     */
    private const val VIA_FILE =
        "f=/data/local/tmp/.exvent.\$\$; \"\$@\" >\"\$f\" 2>&1 </dev/null; c=\$?; " +
            "exec 3<\"\$f\"; rm -f \"\$f\"; cat <&3; exit \$c"

    fun ready(): Boolean = runCatching {
        Shizuku.pingBinder() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Bloqueia: chamar fora da main thread. Devolve (código de saída, saída). */
    fun exec(vararg cmd: String): Pair<Int, String> = runCatching {
        check(ready()) { "Shizuku não está pronto" }
        val process = newProcess.invoke(
            null, arrayOf("sh", "-c", VIA_FILE, "sh", *cmd), null, null
        ) as Process
        val out = StringBuffer()
        val err = StringBuffer()
        fun drain(stream: InputStream, into: StringBuffer) = thread(isDaemon = true) {
            runCatching {
                stream.bufferedReader().forEachLine {
                    if (into.length < 4_000_000) into.appendLine(it)
                }
            }
        }
        val readers = listOf(drain(process.inputStream, out), drain(process.errorStream, err))
        // Sem waitFor(tempo): o processo remoto não lança a exceção que ele espera
        var code = -1
        val waiter = thread(isDaemon = true) { runCatching { code = process.waitFor() } }
        waiter.join(20_000)
        readers.forEach { it.join(2_000) }
        runCatching { process.destroy() }
        code to (out.toString() + err.toString())
    }.getOrElse { -1 to (it.cause ?: it).toString() }
}
