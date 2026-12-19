package com.nova.agent.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nova.agent.core.AppGraph
import com.nova.agent.service.VoiceService

/** Runtime permissions, special access, and the OnePlus / OxygenOS battery steps. */
@Composable
fun SetupScreen(graph: AppGraph) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val permissions = arrayOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.SEND_SMS,
    )
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh++
        if (granted(context, Manifest.permission.RECORD_AUDIO)) VoiceService.start(context)
    }
    @Suppress("UNUSED_EXPRESSION") refresh // recompose on resume / result

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Setup", style = MaterialTheme.typography.headlineSmall)

        Text("1. Permissions", style = MaterialTheme.typography.titleMedium)
        Status("Microphone (wake word, speech)", granted(context, Manifest.permission.RECORD_AUDIO))
        Status("Notifications (status, inline reply)", granted(context, Manifest.permission.POST_NOTIFICATIONS))
        Status("Contacts (fixes misheard names)", granted(context, Manifest.permission.READ_CONTACTS))
        Status("Nearby devices (Bluetooth headset mic)", granted(context, Manifest.permission.BLUETOOTH_CONNECT))
        Status("Phone calls (Nova dials after you say yes)", granted(context, Manifest.permission.CALL_PHONE))
        Status("SMS (Nova sends texts after you say yes)", granted(context, Manifest.permission.SEND_SMS))
        Button(onClick = { request.launch(permissions) }) { Text("Grant permissions") }

        HorizontalDivider()
        Text("2. Opening apps from the background", style = MaterialTheme.typography.titleMedium)
        Text("Android blocks apps in the background from opening other apps. These two permissions let Nova open Maps when the screen is off, locked, or another app is open.",
            style = MaterialTheme.typography.bodySmall)
        val nm = context.getSystemService(NotificationManager::class.java)
        Status("Full-screen notifications (screen off / locked)", nm.canUseFullScreenIntent())
        OutlinedButton(onClick = {
            open(context, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}")))
        }) { Text("Allow full-screen notifications") }
        Status("Display over other apps (phone unlocked, other app open)", Settings.canDrawOverlays(context))
        OutlinedButton(onClick = {
            open(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
        }) { Text("Allow display over other apps") }

        HorizontalDivider()
        Text("3. Keep Nova alive (OnePlus / OxygenOS)", style = MaterialTheme.typography.titleMedium)
        val power = context.getSystemService(PowerManager::class.java)
        Status("Battery optimization off", power.isIgnoringBatteryOptimizations(context.packageName))
        OutlinedButton(onClick = {
            @Suppress("BatteryLife")
            open(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
        }) { Text("Turn off battery optimization") }
        Text(
            "Then in Nova's App info (button below):\n" +
                "• Battery → choose \"Unrestricted\" (OxygenOS may call it \"Don't optimize\"), and turn on \"Allow background activity\".\n" +
                "• Turn on \"Auto launch\" / \"Allow auto-launch\" if your OxygenOS build shows it (Settings → Apps → Auto launch).\n" +
                "• Open Recents, long-press Nova's card (or pull it down) and choose \"Lock\" so swiping all apps away doesn't kill it.\n" +
                "• If \"Hey Google\" / Gemini voice match is on, it can take the mic away from Nova. Turn it off if Nova stops hearing you.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = {
            open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        }) { Text("Open Nova's App info") }

        HorizontalDivider()
        Text("4. Keys", style = MaterialTheme.typography.titleMedium)
        Text("Paste your Claude API key and Picovoice AccessKey on the Settings tab, then tap Start listening.",
            style = MaterialTheme.typography.bodySmall)

        HorizontalDivider()
        Text("5. Your voice", style = MaterialTheme.typography.titleMedium)
        val enrolled by graph.voiceCheck.enrolled.collectAsState()
        Status("Voiceprints enrolled: ${enrolled.size} of 4", enrolled.isNotEmpty())
        Text("On the Voice tab, record your voice on the phone mic and on your earphones, in your normal voice and in a whisper. " +
            "After that Nova ignores other voices.", style = MaterialTheme.typography.bodySmall)

        HorizontalDivider()
        Text("6. Earbud button (silent trigger)", style = MaterialTheme.typography.titleMedium)
        val handler = remember(refresh) { voiceCommandHandler(context) }
        Status("Earbud long-press opens Nova", handler == context.packageName)
        Text(
            "Long-pressing the button on Bluetooth earbuds (or a wired headset) asks the phone to \"start voice " +
                "recognition\". Point that at Nova and it listens without the wake word, quietly. Tap below and pick " +
                "Nova, then \"Always\". If Google or Gemini answers instead, it is set as the default for this: open " +
                "its App info → Open by default → clear defaults (or set Digital assistant app to None), then try again. " +
                "Listening must be on (Settings tab), and the Whisper model on the Voice tab makes whispered commands work best.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Now handled by: ${handler ?: "nobody yet (the phone will ask)"}", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { open(context, Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
            Text("Choose Nova for the button")
        }

        HorizontalDivider()
        Text("7. Reading notifications", style = MaterialTheme.typography.titleMedium)
        Status("Notification access", remember(refresh) { graph.phoneNotifications.isGranted() })
        Text(
            "Lets Nova read your notifications when you ask (\"read my WhatsApp messages\"). Nova only looks when " +
                "asked, hides OTPs, codes and phone numbers, and sends the text to Claude to summarise. On the phone speaker it " +
                "asks first. Android may show a warning: this access can read all notifications. If the switch is greyed " +
                "out (Nova installed from a file), open Nova's App info → ⋮ → Allow restricted settings, then try again.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = { open(context, graph.phoneNotifications.settingsIntent()) }) {
            Text("Allow notification access")
        }
    }
}

/** Package that gets ACTION_VOICE_COMMAND without asking, or null if the phone shows a chooser. */
private fun voiceCommandHandler(context: Context): String? {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_VOICE_COMMAND)
    val handlers = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.toSet()
    // With no default, resolveActivity returns the chooser, which isn't one of the handlers.
    return pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.takeIf { it in handlers }
}

@Composable
private fun Status(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✅" else "⬜", Modifier.padding(end = 8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }.onFailure {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
}
