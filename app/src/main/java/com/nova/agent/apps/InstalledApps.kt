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

    fun invalidate() { loadedAt = 0 }

    private companion object { const val CACHE_MS = 5 * 60_000L }
}
