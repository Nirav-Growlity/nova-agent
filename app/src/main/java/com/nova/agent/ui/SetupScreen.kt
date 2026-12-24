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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.nova.agent.assistant.AssistantRole
import com.nova.agent.core.AppGraph
import com.nova.agent.service.NovaAccessibilityService
import com.nova.agent.service.NovaNotifications
import com.nova.agent.service.VoiceService
import com.nova.agent.voice.speaker.VoiceProfileKind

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

    val nm = context.getSystemService(NotificationManager::class.java)
    val power = context.getSystemService(PowerManager::class.java)
    val enrolled by graph.voiceCheck.enrolled.collectAsState()
    var stale by remember { mutableStateOf(emptySet<VoiceProfileKind>()) }
    LaunchedEffect(enrolled) { stale = graph.voiceCheck.needsReenroll(enrolled) }
    val handler = remember(refresh) { voiceCommandHandler(context) }
    val notifAccess = remember(refresh) { graph.phoneNotifications.isGranted() }
    val a11yConnected by NovaAccessibilityService.instance.collectAsState()
    var a11yChecked by remember { mutableIntStateOf(0) }
    val a11yOn = remember(refresh, a11yConnected, a11yChecked) { graph.accessibility.isEnabled }
    val a11yAuto = remember(refresh) { graph.accessibility.isAutomatic }
    // The grant was just given while the service was on: switch over to "only during a task" now.
    LaunchedEffect(refresh) {
        graph.accessibility.turnOffIfIdle()
        a11yChecked++
    }
    val assistantAvailable = remember(refresh) { AssistantRole.isAvailable(context) }
    val isAssistant = remember(refresh) { AssistantRole.isHeld(context) }
    val permOk = permissions.map { granted(context, it) }
    val exactAlarms = remember(refresh) { graph.triggerAlarm.canExact }
    val routineChannel = remember(refresh) {
        nm.areNotificationsEnabled() &&
            nm.getNotificationChannel(NovaNotifications.CHANNEL_ROUTINES)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    val fineLocation = remember(refresh) { graph.locator.hasFine }
    val backgroundLocation = remember(refresh) { graph.locator.hasBackground }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val checks = permOk + listOf(
        nm.canUseFullScreenIntent(),
        Settings.canDrawOverlays(context),
        power.isIgnoringBatteryOptimizations(context.packageName),
        enrolled.isNotEmpty() && stale.isEmpty(),
        handler == context.packageName,
        notifAccess,
        a11yOn || a11yAuto,
    )
    val done = checks.count { it }

    ScreenColumn(
        title = "Setup",
        subtitle = if (done == checks.size) "Everything is set. Nova can hear you, act for you and stay alive in the background."
        else "Work through these once. Each step says why Nova needs it.",
        trailing = {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                ProgressRing(done.toFloat() / checks.size, if (done == checks.size) Nova.ok else Nova.accent, Modifier.size(56.dp), 4.dp)
                Text("$done/${checks.size}", style = MaterialTheme.typography.labelSmall, color = Nova.text)
            }
        },
    ) {
        Step(1, "Permissions", NovaIcons.Mic, permOk.all { it }) {
            CheckRow("Microphone", permOk[0], "Wake word and speech")
            CheckRow("Notifications", permOk[1], "Status and inline reply")
            CheckRow("Contacts", permOk[2], "Fixes misheard names")
            CheckRow("Nearby devices", permOk[3], "Bluetooth headset mic")
            CheckRow("Phone calls", permOk[4], "Nova dials after you say yes")
            CheckRow("SMS", permOk[5], "Nova sends texts after you say yes")
            if (!permOk.all { it }) NovaButton("Grant permissions", { request.launch(permissions) }, icon = NovaIcons.Check)
        }

        Step(2, "Open apps from the background", NovaIcons.Layers, checks[6] && checks[7]) {
            Hint("Android blocks apps in the background from opening other apps. These two permissions let Nova open Maps when the screen is off, locked, or another app is open.")
            CheckRow("Full-screen notifications", checks[6], "Screen off or locked")
            if (!checks[6]) NovaButton("Allow full-screen notifications", {
                open(context, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}")))
            }, tone = Tone.Tonal)
            CheckRow("Display over other apps", checks[7], "Phone unlocked, other app open")
            if (!checks[7]) NovaButton("Allow display over other apps", {
                open(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            }, tone = Tone.Tonal)
        }

        Step(3, "Keep Nova alive", NovaIcons.Battery, checks[8]) {
            Eyebrow("OnePlus / OxygenOS")
            CheckRow("Battery optimization off", checks[8])
            if (!checks[8]) NovaButton("Turn off battery optimization", {
                @Suppress("BatteryLife")
                open(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            }, tone = Tone.Tonal)
            Hint("Then in Nova's App info:")
            Bullet("Battery → \"Unrestricted\" (OxygenOS may say \"Don't optimize\"), and turn on \"Allow background activity\".")
            Bullet("Turn on \"Auto launch\" if your OxygenOS build shows it (Settings → Apps → Auto launch).")
            Bullet("In Recents, long-press Nova's card and choose \"Lock\" so clearing apps doesn't kill it.")
            Bullet("If \"Hey Google\" / Gemini voice match is on, it can take the mic away. Turn it off if Nova stops hearing you.")
            NovaButton("Open Nova's App info", {
                open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }, tone = Tone.Ghost, icon = NovaIcons.Arrow)
        }

        Step(4, "Claude key", NovaIcons.Key, null) {
            Hint("Paste your Claude API key on the Settings tab, then tap Start listening. The wake word and voice check need no key.")
        }

        Step(5, "Your voice", NovaIcons.Voice, enrolled.isNotEmpty() && stale.isEmpty()) {
            CheckRow("Voiceprints enrolled: ${enrolled.size} of 4", enrolled.isNotEmpty() && stale.isEmpty(),
                if (stale.isEmpty()) null else "${stale.size} recorded with the old voice check. Re-enroll on the Voice tab.")
            Hint("On the Voice tab, record your voice on the phone mic and on your earphones, in your normal voice and in a whisper. After that Nova ignores other voices.")
        }

        Step(6, "Earbud button", NovaIcons.Headphones, checks[10]) {
            CheckRow("Earbud long-press opens Nova", checks[10], "Now handled by: ${handler ?: "nobody yet (the phone will ask)"}")
            Hint(
                "The assistant gesture on Bluetooth earbuds (long-press or triple tap, set in the earbuds' app) asks the phone to \"start voice " +
                    "recognition\". Point that at Nova and it listens without the wake word, quietly. Tap below and pick " +
                    "Nova, then \"Always\". If Google or Gemini answers instead, it is set as the default for this: open " +
                    "its App info → Open by default → clear defaults (or set Digital assistant app to None), then try again. " +
                    "It works even with listening off (Nova then listens for that one request), and the Whisper model on the Voice tab makes whispered commands work best.",
            )
            NovaButton("Choose Nova for the button", {
                open(context, Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, tone = Tone.Tonal)
        }

        Step(7, "Reading notifications", NovaIcons.Bell, notifAccess) {
            CheckRow("Notification access", notifAccess)
            Hint(
                "Lets Nova read your notifications when you ask (\"read my WhatsApp messages\"). Nova only looks when " +
                    "asked, hides OTPs, codes and phone numbers, and sends the text to Claude to summarise. On the phone speaker it " +
                    "asks first. Android may show a warning: this access can read all notifications. If the switch is greyed " +
                    "out (Nova installed from a file), open Nova's App info → ⋮ → Allow restricted settings, then try again.",
            )
            if (!notifAccess) NovaButton("Allow notification access", { open(context, graph.phoneNotifications.settingsIntent()) }, tone = Tone.Tonal)
        }

        Step(8, "Use other apps", NovaIcons.Pointer, a11yOn || a11yAuto) {
            CheckRow(
                "Nova accessibility service", a11yOn || a11yAuto,
                when {
                    a11yAuto && !a11yOn -> "Automatic: off now, on only during a task"
                    a11yOn && a11yConnected != null -> "On and connected"
                    a11yOn -> "On, connecting"
                    else -> "Off"
                },
            )
            Hint(
                "Lets Nova do things inside apps when you ask (\"search Swiggy for paneer pizza\", \"turn on dark mode\"). " +
                    "During a task Nova can see the text, buttons and fields of the app in front, and a screenshot when an app " +
                    "has no readable text; it sends that to Claude to decide the next tap. It never reads payment or banking apps, " +
                    "never types passwords, OTPs or card details, and asks you before anything that sends, posts, deletes, books " +
                    "or changes settings. Outside a task it looks at nothing.",
            )
            Hint("While it works a card says \"Nova is acting\". Touch the screen anywhere, press any button or tap Stop to stop it at once.")
            if (!a11yAuto) {
                Hint(
                    "Payment apps such as Google Pay may refuse to work while this is on. To have Nova turn it on only during a " +
                        "task, connect the phone to a computer with USB debugging once and run:",
                )
                Hint("adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
                Hint(
                    "If OxygenOS refuses, turn on Disable system optimization in Developer options (older versions call it Disable " +
                        "permission monitoring), restart and try again. " +
                        "Turn USB debugging off afterwards, and check that this step says Automatic. Reinstalling Nova needs the command again; updating doesn't.",
                )
            } else if (!checks[7]) {
                Hint("Between tasks Nova now needs Display over other apps (step 2) to open apps by voice while you use another app.")
            }
            if (a11yOn && a11yConnected != null) NovaButton("Turn off for payments", { graph.accessibility.turnOffNow() }, tone = Tone.Tonal)
            if (!a11yOn && !a11yAuto) {
                NovaButton("Turn on in accessibility settings", { open(context, accessibilitySettings(context)) }, tone = Tone.Tonal)
                Hint(
                    "Find Nova under Installed apps or Downloaded apps and turn it on. If Android says the setting is restricted " +
                        "(Nova installed from a file), open Nova's App info, tap ⋮, choose Allow restricted settings, then try again. " +
                        "With Advanced Protection on, Android may not allow it at all.",
                )
                NovaButton("Open Nova's App info", {
                    open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }, tone = Tone.Ghost, icon = NovaIcons.Arrow)
            }
        }

        // Optional, so it isn't counted in the progress ring.
        if (assistantAvailable) Step(9, "Default assistant (optional)", NovaIcons.Spark, null) {
            CheckRow("Nova is the default assistant", isAssistant, if (isAssistant) "On" else "Off. Nova works fully without it")
            Hint(
                "Pick Nova as the phone's digital assistant app and the assistant gesture (long-press home or power, or a " +
                    "corner swipe) starts Nova listening. Android also lets the assistant open apps from the background, " +
                    "so step 2 matters less.",
            )
            Hint(
                "The trade-off: it replaces Google Assistant or Gemini, so \"Hey Google\" and their gesture stop working. " +
                    "Nova never reads the screen when you make the gesture. Android also makes the assistant provide speech " +
                    "recognition for other apps; Nova passes those requests to another recognizer on the phone (Google's when installed) and keeps nothing.",
            )
            NovaButton(
                if (isAssistant) "Change the assistant app" else "Choose Nova as the assistant",
                { AssistantRole.openSettings(context) },
                tone = Tone.Tonal,
            )
            Hint(
                "Pick Nova in the list (on some phones, open Digital assistant app first). Leave \"Use screen and app data\" " +
                    "off; Nova doesn't use it. To undo, pick your old assistant there.",
            )
        }

        // Optional: only routines that start by themselves need these (M7).
        Step(if (assistantAvailable) 10 else 9, "Routines that start by themselves (optional)", NovaIcons.Bell, null) {
            Hint(
                "A routine can come up at a time or when you arrive at or leave a remembered place. Nova then shows " +
                    "\"… is ready. Tap to run.\" and nothing runs until you tap it.",
            )
            CheckRow("Routine notifications", routineChannel, "How a routine tells you it's ready")
            if (!routineChannel) NovaButton("Turn on routine notifications", {
                open(
                    context,
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, NovaNotifications.CHANNEL_ROUTINES),
                )
            }, tone = Tone.Tonal)
            CheckRow("Alarms & reminders", exactAlarms, if (exactAlarms) "Routines come up on time" else "Without it Android may be up to an hour late")
            if (!exactAlarms) NovaButton("Allow alarms & reminders", {
                open(context, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
            }, tone = Tone.Tonal)
            CheckRow("Location, all the time", fineLocation && backgroundLocation, "Only for arrive and leave routines")
            Hint(
                "Nova reads where you are when you tap Use where I am now at a place, and when it sets up a place trigger (also after a restart or update), " +
                    "to know if you're already there. Android tells Nova when you cross that place's edge. The location stays on this phone, encrypted. It is never sent to Claude or written to " +
                    "Nova's logs. On phones with Google Play services, Android's location itself comes from Google's location service.",
            )
            if (!fineLocation) {
                NovaButton("Allow location", {
                    askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }, tone = Tone.Tonal)
            } else if (!backgroundLocation) {
                Hint("Then choose Allow all the time in Nova's location permission.")
                NovaButton("Open location permission", {
                    open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                }, tone = Tone.Tonal)
            }
            Hint(
                "On OxygenOS, Auto launch (step 3) lets routines come back after a restart. If you force-stop Nova, its routines " +
                    "stay quiet until you open Nova again.",
            )
        }
    }
}

/** One numbered setup step. [ok] = null means there is nothing Nova can check. */
@Composable
private fun Step(n: Int, title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, ok: Boolean?, content: @Composable () -> Unit) {
    Panel(Modifier.enter(n)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconChip(icon)
            Column(Modifier.weight(1f)) {
                Eyebrow("Step $n")
                Text(title, style = MaterialTheme.typography.titleLarge, color = Nova.text)
            }
            when (ok) {
                true -> StatusPill("Done", Nova.ok)
                false -> StatusPill("To do", Nova.textFaint)
                null -> Unit
            }
        }
        content()
    }
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.padding(top = 8.dp).size(4.dp).background(Nova.textFaint, CircleShape))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Nova.textDim)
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

/** Accessibility settings, scrolled to Nova's entry where the phone supports it. */
private fun accessibilitySettings(context: Context): Intent {
    val component = NovaAccessibilityService.component(context).flattenToString()
    val args = android.os.Bundle().apply { putString(":settings:fragment_args_key", component) }
    return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        .putExtra(":settings:fragment_args_key", component)
        .putExtra(":settings:show_fragment_args", args)
}

private fun granted(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }.onFailure {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
}
