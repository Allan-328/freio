package dev.freio

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class Kind { USER, SYSTEM, CORE, OS }

data class AppItem(
    val pkg: String, val label: String, val kind: Kind,
    val uid: Int, val api: Int, val enabled: Boolean, val suspended: Boolean,
    val stopped: Boolean, val locked: Boolean, val installed: Long, val updated: Long,
    val apkSize: Long, val lastUsed: Long, val totalUsed: Long
) {
    val disabled get() = !enabled || suspended
    val sortKey = label.lowercase()
}

class AppRepository(private val context: Context) {
    /** O que só muda quando o app é atualizado. */
    private class Fixed(val label: String, val core: Boolean, val size: Long)

    private val cache = ConcurrentHashMap<String, Fixed>()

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
                Fixed(
                    app.loadLabel(pm).toString(),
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
                pkg, fixed.label, kind, app.uid, app.targetSdkVersion, app.enabled,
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

/** Ícones são carregados só quando a linha aparece, fora da thread da tela. */
private object Icons96 {
    val cache = LruCache<String, ImageBitmap>(400)

    fun load(context: Context, pkg: String): ImageBitmap? = runCatching {
        val drawable = context.packageManager.getApplicationIcon(pkg)
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, 96, 96)
        drawable.draw(Canvas(bitmap))
        bitmap.asImageBitmap().also { cache.put(pkg, it) }
    }.getOrNull()
}

@Composable
fun AppIcon(pkg: String, size: Dp) {
    val context = LocalContext.current.applicationContext
    val icon by produceState(Icons96.cache.get(pkg), pkg) {
        value = Icons96.cache.get(pkg)
            ?: withContext(Dispatchers.IO) { Icons96.load(context, pkg) }
    }
    val bitmap = icon
    if (bitmap != null) Image(bitmap, null, Modifier.size(size))
    else Box(
        Modifier.size(size).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    )
}

fun appLabel(context: Context, pkg: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
}.getOrDefault(pkg)

enum class Sort(val label: String) {
    NAME("App"), UPDATED("Hora de atualização"), LAST_USED("Última vez usado"),
    USAGE("Tempo de uso"), INSTALLED("Hora de instalação"), API("API"), UID("UID"),
    SIZE("Tamanho do APK"), MEMORY("Uso de memória")
}

fun List<AppItem>.sortedWith(sort: Sort, running: Map<String, Proc>): List<AppItem> {
    val byName = sortedBy { it.sortKey }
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

fun since(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "agora há pouco"
        minutes < 60 -> "há $minutes min"
        minutes < 48 * 60 -> "há ${minutes / 60} h"
        else -> "há ${minutes / 1440} dias"
    }
}

fun memory(kb: Long): String =
    if (kb < 1024 * 1024) "${kb / 1024} MB" else "%.1f GB".format(kb / 1048576.0)

fun date(ms: Long): String = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(ms))
