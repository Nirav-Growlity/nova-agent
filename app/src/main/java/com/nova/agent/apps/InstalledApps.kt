package com.nova.agent.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Launcher apps on the phone (needs the <queries> LAUNCHER entry in the manifest). */
class InstalledApps(private val context: Context) {
    @Volatile private var cache: List<LaunchableApp> = emptyList()
    @Volatile private var loadedAt = 0L

    suspend fun list(): List<LaunchableApp> = withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() - loadedAt > CACHE_MS || cache.isEmpty()) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            cache = pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
                .map { LaunchableApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                .filter { it.packageName != context.packageName }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase() }
            loadedAt = System.currentTimeMillis()
        }
        cache
    }

    fun launchIntent(packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)

    /** Visible only for packages the manifest's <queries> names (or that match a queried intent). */
    fun isInstalled(packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)); true
    }.getOrDefault(false)

    /** Packages with an activity that startActivity can reach with [intent] (CATEGORY_DEFAULT). */
    fun handlers(intent: Intent): Set<String> =
        context.packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            .map { it.activityInfo.packageName }
            .toSet()

    fun label(packageName: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0)).loadLabel(pm).toString()
    }.getOrNull()

    fun invalidate() { loadedAt = 0 }

    private companion object { const val CACHE_MS = 5 * 60_000L }
}
