package dev.freio

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Kind { USER, SYSTEM, CORE, OS }

data class AppItem(
    val pkg: String, val label: String, val icon: ImageBitmap, val kind: Kind,
    val uid: Int, val api: Int, val enabled: Boolean, val suspended: Boolean,
    val stopped: Boolean, val locked: Boolean, val installed: Long, val updated: Long,
    val apkSize: Long, val lastUsed: Long, val totalUsed: Long
)

class AppRepository(private val context: Context) {
    /** O que só muda quando o app é atualizado. */
    private class Fixed(val label: String, val icon: ImageBitmap, val core: Boolean, val size: Long)

    private val cache = HashMap<String, Fixed>()

    fun load(): List<AppItem> {
        val pm = context.packageManager
        val protected = protectedPackages(context)
        // Vazio até o acesso de uso ser concedido pelo Shizuku
        val usage = runCatching {
            context.getSystemService(UsageStatsManager::class.java)
                .queryAndAggregateUsageStats(0, System.currentTimeMillis())
        }.getOrDefault(emptyMap())
        return pm.getInstalledPackages(0).mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            val pkg = info.packageName
            val fixed = cache.getOrPut("$pkg:${info.lastUpdateTime}") {
                val drawable = app.loadIcon(pm)
                val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                drawable.setBounds(0, 0, 96, 96)
                drawable.draw(Canvas(bitmap))
                Fixed(
                    app.loadLabel(pm).toString(), bitmap.asImageBitmap(),
                    pm.checkSignatures("android", pkg) == PackageManager.SIGNATURE_MATCH,
                    File(app.sourceDir).length()
                )
            }
            val kind = when {
                app.uid % 100_000 < 10_000 -> Kind.OS
                fixed.core -> Kind.CORE
                app.flags and ApplicationInfo.FLAG_SYSTEM != 0 -> Kind.SYSTEM
                else -> Kind.USER
            }
            AppItem(
                pkg, fixed.label, fixed.icon, kind, app.uid, app.targetSdkVersion, app.enabled,
                suspended = app.flags and ApplicationInfo.FLAG_SUSPENDED != 0,
                stopped = app.flags and ApplicationInfo.FLAG_STOPPED != 0,
                locked = kind == Kind.OS || pkg in protected,
                installed = info.firstInstallTime, updated = info.lastUpdateTime,
                apkSize = fixed.size,
                lastUsed = usage[pkg]?.lastTimeUsed?.takeIf { it > 1_000_000_000_000 } ?: 0,
                totalUsed = usage[pkg]?.totalTimeInForeground ?: 0
            )
        }
    }
}

enum class Sort(val label: String) {
    NAME("App"), UPDATED("Hora de atualização"), LAST_USED("Última vez usado"),
    USAGE("Tempo de uso"), INSTALLED("Hora de instalação"), API("API"), UID("UID"),
    SIZE("Tamanho do APK"), MEMORY("Uso de memória")
}

fun List<AppItem>.sortedWith(sort: Sort, running: Map<String, Proc>): List<AppItem> {
    val byName = sortedBy { it.label.lowercase() }
    return when (sort) {
        Sort.NAME -> byName
        Sort.UPDATED -> byName.sortedByDescending { it.updated }
        Sort.LAST_USED -> byName.sortedByDescending { it.lastUsed }
        Sort.USAGE -> byName.sortedByDescending { it.totalUsed }
        Sort.INSTALLED -> byName.sortedByDescending { it.installed }
        Sort.API -> byName.sortedByDescending { it.api }
        Sort.UID -> byName.sortedBy { it.uid }
        Sort.SIZE -> byName.sortedByDescending { it.apkSize }
        Sort.MEMORY -> byName.sortedByDescending { running[it.pkg]?.rssKb ?: 0 }
    }
}

fun duration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%02d:%02d".format(s / 60, s % 60)
}

fun date(ms: Long): String = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(ms))
