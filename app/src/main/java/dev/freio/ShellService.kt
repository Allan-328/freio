package dev.freio

import kotlin.system.exitProcess

/** Roda no processo do Shizuku, com privilégios de shell (ou root). */
class ShellService : IShell.Stub() {
    override fun destroy() { exitProcess(0) }

    override fun forceStop(pkg: String, userId: Int) =
        run("am", "force-stop", "--user", "$userId", pkg)

    override fun standby(pkg: String, userId: Int) =
        run("am", "set-inactive", "--user", "$userId", pkg, "true")

    // Argumentos separados, sem "sh -c": o nome do pacote nunca é interpretado.
    private fun run(vararg cmd: String): Boolean = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        p.waitFor() == 0
    }.getOrDefault(false)
}
