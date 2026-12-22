package com.nova.agent.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.nova.agent.core.EventLog
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Android's side of [AccessibilitySwitch], faked in tests. */
interface AccessibilityPort {
    /** The user granted WRITE_SECURE_SETTINGS from a computer, so Nova may turn its service on. */
    val canSwitch: Boolean
    /** Android's list of enabled accessibility services, "pkg/class:pkg/class". */
    var enabledServices: String
    /** Asks the running service to turn itself off. Needs no permission. */
    fun disableSelf()
}

/**
 * Keeps Nova's accessibility service off except while a `use_app` task runs. Payment apps may
 * refuse to work while an automation app has accessibility access, so outside a task the service is really
 * off, not just idle.
 *
 * Turning it on needs WRITE_SECURE_SETTINGS, which the user grants once over adb. Without the grant
 * nothing is automatic: the service stays however the user set it in Android's settings.
 */
class AccessibilitySwitch<S : Any>(
    private val port: AccessibilityPort,
    /** This app's service, as "package/full.class.Name". */
    private val component: String,
    private val instance: StateFlow<S?>,
    private val log: EventLog,
) {
    private val mutex = Mutex()

    val isAutomatic: Boolean get() = port.canSwitch
    val isEnabled: Boolean get() = EnabledServices.contains(port.enabledServices, component)

    /** Runs [block] with the connected service, or null if Android didn't connect it. */
    suspend fun <T> withService(block: suspend (S?) -> T): T = mutex.withLock {
        var turnedOn = false
        try {
            if (!isEnabled && port.canSwitch) {
                awaitGone() // never hand out a service Android is still tearing down
                runCatching { port.enabledServices = EnabledServices.add(port.enabledServices, component) }
                    .onSuccess { turnedOn = true; log.info("Accessibility on for this task") }
                    .onFailure { log.error("Couldn't turn accessibility on (${it.javaClass.simpleName})") }
            }
            val service = if (isEnabled) withTimeoutOrNull(CONNECT_WAIT_MS) { instance.first { it != null } } else null
            block(service)
        } finally {
            // Nova turned it on, so Nova turns it off, even if the grant was taken away meanwhile.
            if (turnedOn || port.canSwitch) withContext(NonCancellable) { turnOff() }
        }
    }

    /**
     * Turns off a service left on: Nova was killed mid-task, the user turned it on by hand, or the
     * permission was only just granted. Does nothing during a task or without the grant.
     */
    suspend fun turnOffIfIdle() {
        if (!port.canSwitch || !mutex.tryLock()) return
        try {
            withContext(NonCancellable) { turnOff() }
        } finally {
            mutex.unlock()
        }
    }

    /** The "Turn off for payments" button: works without the grant, but only the user can turn it on again. */
    fun turnOffNow() = port.disableSelf()

    private suspend fun turnOff() {
        if (!isEnabled && instance.value == null) return
        if (isEnabled) runCatching { port.enabledServices = EnabledServices.remove(port.enabledServices, component) }
            .onFailure { log.error("Couldn't change the accessibility setting (${it.javaClass.simpleName})") }
        // The write failed (the grant was taken away) or the phone ignored it: this needs no grant.
        if (isEnabled) port.disableSelf()
        val gone = awaitGone()
        if (gone && !isEnabled) log.info("Accessibility off") else log.error("Accessibility is still on; turn it off in Setup, step 8")
    }

    private suspend fun awaitGone(): Boolean =
        withTimeoutOrNull(DISCONNECT_WAIT_MS) { instance.first { it == null }; true } ?: false

    private companion object {
        const val CONNECT_WAIT_MS = 5_000L
        const val DISCONNECT_WAIT_MS = 2_000L
    }
}

/** Edits Android's colon-separated service list, leaving everyone else's entries as they are. */
object EnabledServices {
    fun contains(list: String, component: String) = entries(list).any { full(it) == full(component) }

    fun add(list: String, component: String) =
        if (contains(list, component)) list else (entries(list) + component).joinToString(":")

    fun remove(list: String, component: String) =
        entries(list).filterNot { full(it) == full(component) }.joinToString(":")

    private fun entries(list: String) = list.split(':').filter { it.isNotBlank() }

    /** "pkg/.Name" and "pkg/pkg.Name" are the same service. */
    private fun full(entry: String): String {
        val pkg = entry.substringBefore('/')
        val cls = entry.substringAfter('/', "")
        return if (cls.startsWith(".")) "$pkg/$pkg$cls" else entry
    }
}

class AndroidAccessibilityPort(private val context: Context) : AccessibilityPort {
    override val canSwitch: Boolean
        get() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    // Android keeps the separate "accessibility_enabled" flag in step with this list by itself.
    override var enabledServices: String
        get() = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        set(value) {
            check(Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value)) {
                "Android refused the write"
            }
        }

    override fun disableSelf() {
        NovaAccessibilityService.instance.value?.disableSelf()
    }
}
