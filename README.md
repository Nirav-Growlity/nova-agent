# Nova

A hands-free Android agent. Say **"Hey Nova, navigate to Phoenix Mall"** with earphones in and the screen off, or type **"open insta"** from a widget, and Nova does it on your phone. It asks when unsure, confirms risky actions, and **never completes a payment**.

Kotlin · Jetpack Compose · Glance · single module · no backend. Claude (`claude-haiku-5-5`) is called straight from the phone with the official Anthropic Java SDK.

> **Milestone 1** (this code): voice loop in Earphone and Phone mode, five text channels, two real tools (`start_navigation`, `open_app`), the safety policy, debug tooling. Later milestones are in the [Roadmap](#roadmap).

---

## Setup

### 1. Toolchain

| | Version |
|---|---|
| JDK | 17 (`D:\android\jdk17`) |
| Android SDK | platform `android-37.0`, compileSdk/targetSdk 37, minSdk 33 |
| Gradle | 9.6.0 (wrapper) |
| Android Gradle Plugin | 9.5.3 (built-in Kotlin; Kotlin 2.5.0 via the Compose compiler plugin) |
| Compose BOM | 2026.09.00 (Compose 1.12.1). The 2026.11+ BOMs need compileSdk **37.1**; switch once you install that platform. |
| Anthropic Java SDK | `com.anthropic:anthropic-java:3.25.0` |
| Porcupine | `ai.picovoice:porcupine-android:4.0.2` |

To keep Gradle and Kotlin daemon temp files off C:, add `-Djava.io.tmpdir=D:/android/tmp` to `org.gradle.jvmargs` and `kotlin.daemon.jvmargs` in `D:\android\gradle-home\gradle.properties`. That's the user-level file, so the repo stays portable for CI. Build:

```powershell
$env:JAVA_HOME="D:\android\jdk17"; $env:GRADLE_USER_HOME="D:\android\gradle-home"
$env:TEMP="D:\android\tmp"; $env:TMP="D:\android\tmp"
.\gradlew assembleDebug          # app\build\outputs\apk\debug\app-debug.apk
.\gradlew testDebugUnitTest      # ActionPolicy, denylist, app matcher, yes/no parser
D:\android\sdk\platform-tools\adb install -r app\build\outputs\apk\debug\app-debug.apk
```

**Prebuilt APK:** the `Release` workflow (`.github/workflows/release.yml`) runs the unit tests and builds the APK on every pull request and push to `main`. When you push a `v*` tag, or start it manually from the Actions tab, it also attaches the APK to a GitHub Release. That APK is debug-signed and has no custom `.ppn`, since `.ppn` files are tied to your Picovoice account and kept out of git. Its wake word is therefore "Jarvis" until you build with your own "Hey Nova" file.

### 2. Picovoice: AccessKey and "Hey Nova"

1. Sign in at <https://console.picovoice.ai/> and copy your **AccessKey**.
2. Open **Porcupine**, type the phrase `Hey Nova`, choose language **English** and platform **Android**, train it, and download the `.ppn`.
3. Copy it into `app/src/main/assets/keywords/` (any file name; one containing "nova" is preferred) and rebuild.
   Until you do, the wake word is the built-in **"Jarvis"**. Settings → Tests shows which one is loaded.

### 3. Keys

Open Nova → **Settings**, paste the **Claude API key** (from <https://platform.claude.com/>) and the **Picovoice AccessKey**, and tap **Save** for each. They're encrypted with an AES-256/GCM key held in the Android Keystore, and only the ciphertext is stored, in DataStore. Keys are never in source, BuildConfig, resources, git or logs, and app backup is disabled. Tap **Test Claude** to check the key.

### 4. Permissions and OnePlus battery settings

Open the **Setup** tab and work down it:

1. **Grant permissions**: microphone, notifications, contacts (fixes misheard names), nearby devices (Bluetooth headset mic).
2. **Allow full-screen notifications**: lets Nova open Maps when the screen is off or locked. Keep the *Open apps* notification channel at its default (High). Lowering it turns screen-off launches into tap-to-open.
3. **Allow display over other apps**: lets Nova open Maps while you're in another app.
4. **Turn off battery optimization**, then in **App info**:
   - Battery → **Unrestricted** (some OxygenOS builds call it "Don't optimize") and **Allow background activity** on.
   - **Auto launch** on, if your OxygenOS build has it (Settings → Apps → Auto launch).
   - In Recents, lock Nova's card so "clear all" doesn't kill it.
   - If "Hey Google"/Gemini voice match is on and Nova stops hearing you, turn it off. A system hotword can silence other apps' mics; the Debug tab logs "Mic silenced by another app" when that happens.

Then tap **Start listening** on the Settings tab. The persistent notification shows the mode (Earphone/Phone), the state, a **Type** inline reply and **Stop**.

### 5. Add the widget and tile

- Home screen → Widgets → **Nova** (Type + Mic).
- Quick Settings → edit → drag **Nova** in. Tap = type, long-press = talk.
- Share any text or link → **Send to Nova**.

---

## Architecture

```mermaid
flowchart LR
  subgraph Triggers
    W[Porcupine wake word] --> V[SpeakerVerifier<br/>pass-through in M1]
    PTT[Widget Mic / QS long-press] --> STT
    V -->|release mic| STT[SpeechToText<br/>Android SpeechRecognizer en-IN, 5-best]
    T[Chat · Widget Type · Notification reply · QS tap · Share] --> P
  end
  STT --> P[NovaPipeline<br/>single state machine]
  P --> A[ClaudeAgent<br/>manual tool loop]
  A -->|tool_use| X[ActionExecutor]
  X --> POL{ActionPolicy<br/>SAFE / SENSITIVE / FORBIDDEN}
  POL -->|confirm / cancel window| P
  POL -->|allow| L[ActivityLauncher<br/>direct · full-screen intent · overlay · tap]
  X -->|tool_result| A
  A -->|reply| P
  P --> TTS[TtsSpeaker en-US, ducking] & UI[Chat / sheet / notification]
  AM[AudioModeManager<br/>AudioDeviceCallback] -.mode.-> P & POL
```

**State machine** (`pipeline/NovaPipeline.kt`, the only place that drives an interaction):

```
IDLE_LISTENING ─wake─▶ VERIFYING ─owner─▶ TRANSCRIBING ─▶ THINKING ⇄ ACTING
                                                            │
                                     SPEAKING ◀─────────────┘
                                        │ question? ─▶ FOLLOW_UP (≈8 s, no wake word) ─▶ THINKING
                                        └──────────────▶ IDLE_LISTENING
Text enters at THINKING · push-to-talk enters at TRANSCRIBING · STOPPED = wake word off (text still works)
```

### Packages (`com.nova.agent`)

| Package | Owns |
|---|---|
| `core` | `AppGraph` (hand-wired DI), `EventLog` (Debug screen), `ConversationStore`, `InputChannel`, `LockState` |
| `security` | `SecretStore`: Keystore AES/GCM + DataStore |
| `settings` | `SettingsRepository`: mode override, sensitivities, speech toggles, saved places |
| `audio` | `AudioModeManager` (auto Earphone/Phone + override), `MicRouter` (`setCommunicationDevice`), `AudioCapture` (Nova's own `AudioRecord`, NS/AEC, mic-silenced detection), `AudioFocusController`, `Earcon` |
| `voice` | `wake/` Porcupine behind `WakeWordEngine` · `speaker/` `SpeakerVerifier` + pass-through · `stt/` `SpeechToText` + Android engine + shared-audio pipe · `tts/` `TtsSpeaker` |
| `pipeline` | `NovaPipeline` (state machine, mic handoff, follow-up, confirm, cancel window), `PromptBroker` (one pending question any surface can answer), `Replies` (yes/no/cancel) |
| `agent` | `ClaudeAgent` (manual loop, caching, stop reasons), `SystemPrompt` (byte-stable), `UserTurn` (per-request `<context>` + N-best `<speech>`) |
| `tools` | `NovaTool` (schema + tier + executor), `ToolRegistry`, `StartNavigationTool`, `OpenAppTool`, `AskUserTool` |
| `policy` | `ActionPolicy`, `PaymentDenylist`, request/decision types |
| `exec` | `ActionExecutor` (policy → confirm → cancel window → execute), `ActivityLauncher`, `LaunchTrampolineActivity` |
| `apps`, `context` | `InstalledApps` + `AppMatcher` (fuzzy), `ContactsSource`, `PlacesSource` |
| `service` | `VoiceService` (FGS microphone), `NovaNotifications` |
| `input`, `widget`, `ui` | Floating input / push-to-talk / notification sheets, QS tile, Glance widget, Chat · Settings · Debug · Setup |

### Key design decisions

- **One gate for actions.** Tools never act directly. They return a `ToolPlan.Action` holding an `ActionRequest` (what, which package, which UI text or field) and an `execute` lambda. `ActionExecutor` is the only caller of `execute`, and it always calls `ActionPolicy.evaluate` first. Payment refusals are deterministic Kotlin, not prompt text.
- **Policy inputs are future-proof.** `PolicyContext` carries channel, audio mode, lock state, speaker confidence and a whisper flag. Low-confidence voice and unsure whispers are already limited to SAFE. M2/M3 only need to supply real values.
- **Claude loop.** A manual loop on `client.messages()`: strict tools, `OutputConfig.Effort.LOW`, no sampling parameters. Tool input is read via `toolUse._input().convert(Map::class.java)`. `stop_reason` is checked every turn: `refusal` and `max_tokens` roll the turn back so no half-written tool call is ever run. The system prompt and tools are cached (`systemOfTextBlockParams` + `CacheControlEphemeral`) and never contain per-request data. A second, automatic breakpoint caches the growing conversation during tool loops. Check `cacheRead`/`cacheWrite` on the Debug tab.
- **Mis-hearings.** All N-best hypotheses go to Claude together with contact names, app labels and saved places, so "call shooty" can resolve to Shruti. The same lists bias the recognizer.
- **Mic handoff.** Porcupine reads from Nova's `AudioRecord`, which is released before `SpeechRecognizer` starts and reopened afterwards. *Shared* recognizer audio (Settings) instead pipes Nova's mic into the recognizer through `EXTRA_AUDIO_SOURCE`, which avoids clipping the first word and keeps headset routing and noise suppression. Not every recognizer honours that extra, so it is opt-in.
- **Bluetooth.** A headset mic needs the SCO / LE-Audio voice link, which drops music to call quality. Settings → *Wake-word mic in Earphone mode* chooses between the headset (best pickup, worse music) and the phone mic (music unaffected; the link only comes up while you give a command). While the link is up, Nova speaks on the voice-communication path so replies land in the earphones.
- **Background launches** (see below) are handled in one class and every launch logs its path.

### Starting apps from the background on Android 14–17

Android blocks activity starts from apps without a visible window. A foreground service doesn't count. `ActivityLauncher` picks a path and logs it on the Debug tab as `LAUNCH … via <PATH>`:

| Situation | Path | Needs |
|---|---|---|
| A Nova window is showing (chat, floating input, notification-reply sheet, push-to-talk card) | `DIRECT` | nothing. This is why every text channel runs inside a translucent Nova activity, including the notification inline reply. |
| Screen off or locked (voice) | `FULL_SCREEN_INTENT` → an opaque, show-when-locked trampoline starts the target and asks for unlock (a translucent window would not cover the keyguard) | "Full-screen notifications" permission, notifications enabled, and the **Open apps** channel left at High/Urgent. If any of these is off, Nova uses a tap-to-open notification instead of firing a full-screen intent that would do nothing. |
| Unlocked, another app in front (voice) | `OVERLAY`: a 1×1 overlay window makes Nova visible for the launch | "Display over other apps". Android 15+ honours it only while an overlay is showing. |
| None of the above allowed | `TAP_NOTIFICATION`: "Open Google Maps" heads-up; Nova tells you to tap it | nothing |

On a secure lock screen, Maps opens behind the keyguard and shows after you unlock. **Record what you see on the Nord 6** in the test table below. If OxygenOS blocks a path, the Debug line shows which one was tried.

### APK size

The debug APK is ~100 MB because the Anthropic Java SDK ships thousands of generated model classes and debug builds aren't shrunk. For a release, turn on `isMinifyEnabled`. `proguard-rules.pro` already has the Jackson, Kotlin-reflection and Porcupine JNI keep rules. Narrowing `-keep class com.anthropic.**` to the packages you use is the main size lever; test thoroughly when you do, since Jackson needs the model classes intact.

---

## What to test on the phone

Install, finish **Setup**, paste both keys, add a saved place (e.g. `Home = <your address>`), tap **Start listening**. Keep the **Debug** tab handy: every interaction logs channel, mode, mic and output, all transcripts, Claude usage (with cache hits), policy decisions, the launch path and per-stage latency.

| # | Mode | Steps | Expect |
|---|---|---|---|
| a | **Earphone**, screen off | BT earphones in, notification says *Earphone mode*. Lock the phone, screen off. Say "Hey Nova" ("Jarvis" without the .ppn), beep, "navigate to Phoenix Mall Whitefield". | Spoken "Navigating to …", ~3 s cancel window ("cancel" stops it), then Maps navigation (Debug: `FULL_SCREEN_INTENT`). Reply in the earphones. |
| a2 | Earphone | Same, but "navigate to the mall". | Nova asks which one; answer without the wake word within ~8 s. |
| b | **Phone**, on a desk | No headset; notification says *Phone mode*. Screen off. Same command from ~1 m away. | Same, reply from the speaker at moderate volume; Debug shows `NS+AEC` effects if the device has them. |
| c1 | Text, widget | Widget → **Type** → "navigate to home". | Sheet shows "Navigating to …" with a Cancel button, then Maps (`DIRECT`). Spoken only in Earphone mode (Settings toggle). |
| c2 | Text, notification | Pull down the notification → **Type** → "navigate to home". On a locked phone it asks you to unlock first. | Small Nova sheet, then Maps (`DIRECT`). |
| d | Voice + text | "Hey Nova, open insta"; type "open youtube music"; try "open phonepe". | Opens the app; if both Instagram and Instagram Lite exist it asks which; **PhonePe is refused** with "That's a payment step, over to you." |
| e | Mode switching | Connect and disconnect earphones while idle. | Notification and Chat header switch modes; Debug logs "Audio mode → …". Manual override in Settings wins. |
| f | Unlocked, other app open | In YouTube, say the wake word + "navigate home". | With overlay permission: `OVERLAY` opens Maps. Without it: heads-up "Open Google Maps" to tap. |
| g | QS tile, share | Tile tap/long-press. Share a link into Nova. | Floating input / push-to-talk; shared text shows in the sheet. |

**What I couldn't verify without the device:** everything audio and launch-related, as listed below. The code compiles, the unit tests pass, and the logic is in place, but none of it has run on real hardware yet.

- Porcupine detection quality, and the right sensitivity per mode.
- Whether OxygenOS's on-device recognizer has en-IN. If not, Nova requests the model download and falls back to the online recognizer; Debug shows `on-device` or `online`.
- Whether the recognizer follows the Bluetooth SCO mic in *Direct* mode.
- Whether *Shared* recognizer audio is honoured.
- TTS routing over SCO vs A2DP.
- Which background-launch paths OxygenOS on Android 17 allows, and whether the opaque trampoline turns the screen on and shows the unlock prompt over the keyguard.
- Whether `setCommunicationDevice` picks the right sink for your earphones. Debug logs "no communication device" or "refused" if not.
- Whether long-press on the QS tile opens push-to-talk (some OEM shades show tile details instead).
- Glance widget rendering.

---

## Roadmap

| Milestone | What | Where it plugs in |
|---|---|---|
| **M2 Voice check** | Picovoice Eagle enrollment (normal + whispered, both modes); silently drop other voices; real confidence into `ActionPolicy` | `EagleSpeakerVerifier : SpeakerVerifier` in `AppGraph`; the wake-word pre-roll buffer is already captured |
| **M3 Whisper mode** | RMS/voicing detector, gain/AGC, on-device Whisper (sherpa-onnx), higher wake sensitivity, quiet replies; media-button long-press trigger | `WhisperSpeechToText : SpeechToText`; `PolicyContext.whisper` is already enforced; `pushToTalk()` is the trigger entry point |
| **M4 Phone actions** | Call, SMS/WhatsApp (SENSITIVE), music, alarms/timers, read notifications; fuzzy contacts/places; learn from corrections | New `NovaTool`s in `ToolRegistry`; confirmation and Phone-mode unlock rules already in `ActionExecutor`/`ActionPolicy` |
| **M5 Any app** | `NovaAccessibilityService` observe→act loop (`read_screen`, `tap`, `type_text`, `scroll`, …), vision fallback, playbooks, 25-step / 2-min limits, pocket-safety overlay | Each tap/type becomes an `ActionRequest` with `uiTexts` / `fieldHints` / `isPasswordField`; the payment, secret-field and irreversible-action rules are already implemented and unit-tested. Accessibility services are also exempt from the background-launch block. |
| **M6 Memory & routines** | Places/people/preferences, routines, optional default digital assistant | `PlacesSource`/`ContactsSource` and the `<context>` block; becoming the assistant (`VoiceInteractionService`) also lifts background-launch limits and turns off competing hotwords |

## Privacy notes

- Requests go from the phone straight to the Claude API. Each request includes the transcript, contact names (up to 200), installed app labels and saved places, so Claude can resolve names. Phone numbers and message contents are not sent.
- Wake-word detection runs on-device (Porcupine). Speech recognition is on-device when the phone supports it, otherwise Google's recognizer.
- The Debug log stays in memory and is never written to disk.
