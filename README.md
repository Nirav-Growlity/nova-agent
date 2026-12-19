# Nova

A hands-free Android agent. Say **"Hey Nova, navigate to Phoenix Mall"** with earphones in and the screen off, or type **"open insta"** from a widget, and Nova does it on your phone. It asks when unsure, confirms risky actions, and **never completes a payment**.

Kotlin · Jetpack Compose · Glance · single module · no backend. Claude (`claude-haiku-5-5`) is called straight from the phone with the official Anthropic Java SDK.

> **Built so far:** Milestone 1 (voice loop in Earphone and Phone mode, five text channels, two real tools `start_navigation` and `open_app`, the safety policy, debug tooling), Milestone 2 ([voice check](#voice-check-m2): only your voice, via Picovoice Eagle) and Milestone 3 ([whisper mode](#whisper-mode-m3): whisper detection, on-device Whisper, quiet replies, earbud-button trigger). Later milestones are in the [Roadmap](#roadmap).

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
| Eagle (voice check) | `ai.picovoice:eagle-android:3.0.2` |
| sherpa-onnx (Whisper) | `com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.4` from JitPack (the repo is restricted to that group in `settings.gradle.kts`). The APK is arm64-v8a only. |

To keep Gradle and Kotlin daemon temp files off C:, add `-Djava.io.tmpdir=D:/android/tmp` to `org.gradle.jvmargs` and `kotlin.daemon.jvmargs` in `D:\android\gradle-home\gradle.properties`. That's the user-level file, so the repo stays portable for CI. Build:

```powershell
$env:JAVA_HOME="D:\android\jdk17"; $env:GRADLE_USER_HOME="D:\android\gradle-home"
$env:TEMP="D:\android\tmp"; $env:TMP="D:\android\tmp"
.\gradlew assembleDebug          # app\build\outputs\apk\debug\app-debug.apk
.\gradlew testDebugUnitTest      # policy, denylist, matcher, voice check, whisper detector, endpointer, gain…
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

### 6. Whisper mode and the earbud button (M3)

- **Voice** tab → *Whisper mode* → **Download** the on-device Whisper model (99 MB, once; Wi-Fi recommended).
- **Setup** tab → step 6 → **Choose Nova for the button**, pick Nova → *Always*. Long-pressing the earbud button then starts Nova without the wake word.

---

## Architecture

```mermaid
flowchart LR
  subgraph Triggers
    W[Porcupine wake word] --> V[SpeakerVerifier<br/>Picovoice Eagle]
    PTT[Widget Mic / QS long-press<br/>earbud button] --> STT
    V -->|release mic| STT[SpeechToText<br/>Android SpeechRecognizer en-IN, 5-best<br/>or record-first + Whisper when whispering]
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
      │                    └─other voice─▶ (dropped silently)
                                                            │
                                     SPEAKING ◀─────────────┘
                                        │ question? ─▶ FOLLOW_UP (≈8 s, no wake word) ─▶ THINKING
                                        └──────────────▶ IDLE_LISTENING
Text enters at THINKING · push-to-talk and the earbud button enter at TRANSCRIBING · ENROLLING = Voice tab holds the mic · STOPPED = wake word off (text still works)
```

### Packages (`com.nova.agent`)

| Package | Owns |
|---|---|
| `core` | `AppGraph` (hand-wired DI), `EventLog` (Debug screen), `ConversationStore`, `InputChannel`, `LockState` |
| `security` | `KeystoreCipher` (AES/GCM, key in Android Keystore), `SecretStore` (API keys in DataStore) |
| `settings` | `SettingsRepository`: mode override, sensitivities, speech toggles, saved places |
| `audio` | `AudioModeManager` (auto Earphone/Phone + override), `MicRouter` (`setCommunicationDevice`), `AudioCapture` (Nova's own `AudioRecord`, NS/AEC, mic-silenced detection), `AudioFocusController`, `Earcon` |
| `voice` | `wake/` Porcupine behind `WakeWordEngine` · `speaker/` `SpeakerVerifier`, Eagle (`EagleEngine`, `EagleSpeakerVerifier`), pure `SpeakerScoring`, encrypted `VoiceProfileStore`, `VoiceEnrollment`, `VoiceCheck` · `stt/` `SpeechToText` + Android engine + shared-audio pipe · `whisper/` pure `AudioFeatures`, `WhisperDetector`, `Endpointer`, `Gain`, `WhisperSession`, plus `ClipRecorder`, `WhisperModelStore` (download + SHA-256), `WhisperSpeechToText` (sherpa-onnx) · `tts/` `TtsSpeaker` |
| `pipeline` | `NovaPipeline` (state machine, mic handoff, follow-up, confirm, cancel window), `PromptBroker` (one pending question any surface can answer), `Replies` (yes/no/cancel), `SpeakerTrust` (voice confidence for a whole conversation), `WhisperRouting` (which listen path, how loud to reply) |
| `agent` | `ClaudeAgent` (manual loop, caching, stop reasons), `SystemPrompt` (byte-stable), `UserTurn` (per-request `<context>` + N-best `<speech>`) |
| `tools` | `NovaTool` (schema + tier + executor), `ToolRegistry`, `StartNavigationTool`, `OpenAppTool`, `AskUserTool` |
| `policy` | `ActionPolicy`, `PaymentDenylist`, request/decision types |
| `exec` | `ActionExecutor` (policy → confirm → cancel window → execute), `ActivityLauncher`, `LaunchTrampolineActivity` |
| `apps`, `context` | `InstalledApps` + `AppMatcher` (fuzzy), `ContactsSource`, `PlacesSource` |
| `service` | `VoiceService` (FGS microphone), `NovaNotifications` |
| `input`, `widget`, `ui` | Floating input / push-to-talk / notification sheets, `VoiceTriggerActivity` (earbud button), QS tile, Glance widget, Chat · Voice · Settings · Debug · Setup |

### Key design decisions

- **One gate for actions.** Tools never act directly. They return a `ToolPlan.Action` holding an `ActionRequest` (what, which package, which UI text or field) and an `execute` lambda. `ActionExecutor` is the only caller of `execute`, and it always calls `ActionPolicy.evaluate` first. Payment refusals are deterministic Kotlin, not prompt text.
- **Policy inputs are future-proof.** `PolicyContext` carries channel, audio mode, lock state, speaker confidence and a whisper flag. Low-confidence voice and unsure whispers are limited to SAFE. M2 supplies real speaker confidence, M3 a real whisper flag.
- **Claude loop.** A manual loop on `client.messages()`: strict tools, `OutputConfig.Effort.LOW`, no sampling parameters. Tool input is read via `toolUse._input().convert(Map::class.java)`. `stop_reason` is checked every turn: `refusal` and `max_tokens` roll the turn back so no half-written tool call is ever run. The system prompt and tools are cached (`systemOfTextBlockParams` + `CacheControlEphemeral`) and never contain per-request data. A second, automatic breakpoint caches the growing conversation during tool loops. Check `cacheRead`/`cacheWrite` on the Debug tab.
- **Mis-hearings.** All N-best hypotheses go to Claude together with contact names, app labels and saved places, so "call shooty" can resolve to Shruti. The same lists bias the recognizer.
- **Mic handoff.** Porcupine reads from Nova's `AudioRecord`, which is released before `SpeechRecognizer` starts and reopened afterwards. *Shared* recognizer audio (Settings) instead pipes Nova's mic into the recognizer through `EXTRA_AUDIO_SOURCE`, which avoids clipping the first word and keeps headset routing and noise suppression. Not every recognizer honours that extra, so it is opt-in.
- **Bluetooth.** A headset mic needs the SCO / LE-Audio voice link, which drops music to call quality. Settings → *Wake-word mic in Earphone mode* chooses between the headset (best pickup, worse music) and the phone mic (music unaffected; the link only comes up while you give a command). While the link is up, Nova speaks on the voice-communication path so replies land in the earphones.
- **Background launches** (see below) are handled in one class and every launch logs its path.

### Voice check (M2)

Picovoice Eagle (`ai.picovoice:eagle-android`, same AccessKey as Porcupine) compares your voice with voiceprints you record on the **Voice** tab.

- **Four voiceprints**: phone mic and earphone mic, each in a normal voice and a whisper. A Bluetooth call-profile mic and the phone mic hear a voice very differently, and a whisper has no voicing. Enrollment records through the same path Nova listens on (VOICE_RECOGNITION, NS/AEC on the phone mic, the Bluetooth voice link for earphones). It checks where the audio really came from, pauses other audio, and aborts if a call or another assistant takes the mic. Audio is only ever compared with voiceprints from the same mic.
- **What is checked**: the wake phrase (the last ~1.5 s before detection), before anything audible happens. In *Shared* recognizer mode the command, follow-ups and spoken answers are checked too.
- **Decisions** (`SpeakerScoring`, unit-tested):

  | Eagle says | Nova does |
  |---|---|
  | mean score below the reject line (default 0.3, Voice tab → Tuning) | someone else: dropped silently, no beep, no reply, logged on Debug |
  | accepted | confidence = a low quantile across windows, so "owner starts the sentence, someone else finishes it" can't borrow the owner's score |
  | not enough voice to judge, voiceprints unreadable or from an older Eagle, Eagle can't start | allowed, but confidence 0: SAFE actions only. Nova never goes deaf, and never treats these as "voice check off". |
  | best match is a whispered voiceprint | the policy's whisper flag is set (SENSITIVE needs ≥ 0.8) |

- **One trust value per conversation** (`SpeakerTrust`): every check can only lower it, and `ActionPolicy` reads the current value when it decides. A spoken "yes" that Eagle scored must meet the policy's bar itself; a "cancel" is always honoured.
- **Push-to-talk** counts as the owner only while the phone is unlocked; locked, it starts unverified. Typed input skips voice check (it already needs an unlocked phone).
- **Known gap, Direct recognizer mode** (the default): only the wake phrase is checked, so someone could speak the command after you say the wake word. The Voice tab offers to switch to *Shared*. No M1/M2 tool is SENSITIVE, so this matters from M4 (calls, messages), where SENSITIVE voice actions should require Shared mode or an unlocked phone.
- **Privacy**: voiceprints are encrypted with their own Keystore key (`nova_voiceprints_v1`), stay in app storage, are excluded from backup and transfer, and never appear in logs (Debug shows scores only).

### Whisper mode (M3)

- **Detecting a whisper** (`WhisperDetector`, unit-tested): a whisper is speech that is clearly above the background but has **no pitch**, and is quiet. Per 32 ms frame Nova measures the level (RMS, dBFS) and voicing (the strongest autocorrelation at a 70–400 Hz pitch period). The background is a low percentile of the frame levels. If under 25 % of the speech frames are voiced and the speech is below −22 dBFS, it's a whisper. Every verdict is logged on Debug as `WHISPER?` with its numbers, so the thresholds can be tuned.
- **What is checked**: the wake phrase (last 2 s of the pre-roll) always; in *Shared* recognizer mode also the command, follow-ups and answers; in record-first mode every recorded clip. In *Direct* mode a command whispered after a normal "Hey Nova" goes unnoticed (Nova never has that audio).
- **Record-first + Whisper**: when the request is whispered (and the model is downloaded), Nova doesn't hand the mic to SpeechRecognizer. Its own capture keeps running (no gap after the wake word), an `Endpointer` ends the clip after ~1 s of silence (max 12 s), `Gain` lifts it to about −20 dBFS (max +30 dB, soft-limited), and sherpa-onnx runs **Whisper tiny.en (int8)** on the phone. Eagle checks the raw clip, never the boosted one. Whisper's "[BLANK_AUDIO]" tags and invented filler ("Thank you.") are discarded. The model loads when a whisper is first detected and is freed when whisper state ends.
- **Model download**: three files from a pinned Hugging Face commit, each streamed to `.part`, checked against its size and SHA-256, then renamed. A file under its real name is always a verified one. Plain `HttpURLConnection`, stored in `noBackupFilesDir`.
- **Whisper state**: for 3 minutes after a whisper, Porcupine sensitivity is raised by 0.2 (to at most 0.9), push-to-talk and follow-ups record first, and earcons are quiet. A normal-voice wake word goes back to the normal recognizer.
- **Quiet replies** (`WhisperRouting`): Earphone mode speaks at 30 % volume; Phone mode doesn't speak at all, and the reply shows in the notification and chat.
- **Policy**: `PolicyContext.whisper` is set when the request was detected as a whisper or matched a whispered voiceprint, and Claude is told (`whisper: yes`). `ActionPolicy` then needs voice confidence ≥ 0.8 for anything beyond SAFE. Voiceprints are mostly recorded in a normal voice, so Eagle often rejects your own whisper. A rejected whisper is therefore kept as **unverified** (SAFE only) instead of dropped. A whisper that nobody could check (voice check off, no voiceprints) also counts as unverified. Push-to-talk on an unlocked phone stays trusted.
- **Earbud button** (`VoiceTriggerActivity`): a long-press makes Android send `ACTION_VOICE_COMMAND` to the app chosen for it. Nova records first (if the model is there) with quiet earcons. Any app can send that intent, so the activity reads no extras, shows nothing, finishes at once and works only while the listening service runs. The request is trusted like the wake word, never like push-to-talk: the recorded command is checked by Eagle. Wired headsets send a different intent when locked (`VOICE_SEARCH_HANDS_FREE`); that one isn't handled yet.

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

The debug APK is ~135 MB: ~100 MB of unshrunk dex (the Anthropic Java SDK ships thousands of generated model classes) plus ~29 MB of ONNX Runtime and sherpa-onnx native code for Whisper (arm64 only; the Whisper model itself is downloaded, not bundled). For a release, turn on `isMinifyEnabled`. `proguard-rules.pro` already has the Jackson, Kotlin-reflection and Porcupine JNI keep rules. Narrowing `-keep class com.anthropic.**` to the packages you use is the main size lever; test thoroughly when you do, since Jackson needs the model classes intact.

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

**Voice check (M2).** On the Voice tab, enroll all four voiceprints (earphones connected for the earphone ones). Debug shows a `VOICE CHECK` line for every wake word and, in Shared mode, every command.

| # | Steps | Expect |
|---|---|---|
| v1 | Voice tab → **Test my voice** in each mode, in your normal voice and whispering. | Your scores are well above the reject line. Set **Reject below** under the lowest score you ever get (keep a margin). |
| v2 | Ask someone else to say the wake word + "navigate home", in both modes. | Nothing happens: no beep, no reply. Debug: `VOICE CHECK (wake_word) rejected`. If they get through, raise **Reject below** a little and retest v1. |
| v3 | Switch to *Shared* recognizer audio. You say the wake word, someone else says the command. | Dropped silently (`VOICE CHECK (utterance) rejected`). In Direct mode this gets through. That's the documented gap. |
| v4 | Whisper "Hey Nova, open YouTube". | Opens (SAFE). Debug shows a whisper voiceprint match, or "not enough voice" (SAFE only). |
| v5 | Delete all voiceprints. | Nova answers any voice again (M1 behaviour); Voice tab says voice check is off. |
| v6 | During enrollment, switch to another app. | Enrollment stops (mic is released when Nova leaves the screen). |

**Whisper mode (M3).** Download the Whisper model first (Voice tab). Watch the `WHISPER?` lines on Debug; they show the voiced share, speech level and background level for every check.

| # | Steps | Expect |
|---|---|---|
| w1 | Say "Hey Nova, open YouTube" normally, then whisper it, in both modes (phone ~20 cm from your mouth for Phone mode). | Normal: `WHISPER? normal voice`, voiced ≥ 0.5. Whisper: `whisper`, voiced < 0.25. Note the numbers if it gets this wrong. Porcupine may miss a whispered "Hey Nova" at normal sensitivity; start with w3 if so. |
| w2 | Whispered request in **Earphone** mode: "Hey Nova" (whispered), then "navigate home" (whispered). | Debug: AUDIO ROUTE `record-first (Whisper)`, `TRANSCRIPT (Whisper tiny.en …)`, latency lines `record`, `whisper decode`. Reply in the earphones at low volume. |
| w3 | Same in **Phone** mode. | No spoken reply; the answer shows in the notification and chat. |
| w4 | After a whisper, wait < 3 min and whisper "Hey Nova" again. | Wakes more easily (status shows the raised sensitivity). After 3 min it drops back (Debug: "Whisper model unloaded"). |
| w5 | Delete all voiceprints, then whisper "open YouTube". | Opens (it's SAFE). Claude's context shows `speaker_confidence: 0.00`: an unchecked whisper is unverified, so from M4 on anything above SAFE gets "I couldn't confirm it's you…" (covered by unit tests now). |
| w6 | Setup step 6 → choose Nova. Long-press the earbud button, whisper "open YouTube". | Quiet beep, record-first, YouTube opens. With listening off: nothing happens, Debug says why. |
| w7 | Voice tab: cancel a model download halfway, then download again; then delete the model. | Resumes (finished files are kept), shows Ready; delete frees the space and whispers fall back to the normal recognizer. |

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
- **M3:** the whisper thresholds on real mics (w1); whether Porcupine fires on a whispered wake phrase at all (it may need the earbud button to start whisper state); Whisper tiny.en accuracy on Indian-English whispers and its latency on the Nord 6 (Debug `whisper load` / `whisper decode`); whether the Bluetooth stack sends `VOICE_COMMAND` to Nova on a long-press, or the default assistant keeps it, and whether some earbuds play an error tone because Nova doesn't call `BluetoothHeadset.startVoiceRecognition`; whether NS on the phone mic flattens whispers (it stays on in Phone mode); the model download over mobile data and the Hugging Face CDN redirect.
- **M2:** Eagle's real score ranges on the Nord 6 (the 0.3 / 0.5 / 0.8 thresholds are starting points until v1/v2 are done), whether whispered enrollment reaches 100 % at voice threshold 0.1, `minProcessSamples` (logged on Debug at Eagle start), whether the Bluetooth link reports its route in time for the enrollment mic check, and whether partly-silent windows at the edges of a command pull your confidence under 0.5 (you'd see "accepted, confidence 0.4x" on Debug; widen the windows or raise the quantile in `SpeakerScoring` if so).

---

## Roadmap

| Milestone | What | Where it plugs in |
|---|---|---|
| **M2 Voice check** ✅ | Picovoice Eagle enrollment (normal + whispered, both modes); silently drop other voices; real confidence into `ActionPolicy` | Done: `EagleSpeakerVerifier`, Voice tab, `SpeakerTrust`. See [Voice check](#voice-check-m2) |
| **M3 Whisper mode** ✅ | RMS/voicing detector, gain/AGC, on-device Whisper (sherpa-onnx), higher wake sensitivity, quiet replies; media-button long-press trigger | Done: `voice/whisper/`, `WhisperRouting`, record-first listening, `VoiceTriggerActivity`. See [Whisper mode](#whisper-mode-m3) |
| **M4 Phone actions** | Call, SMS/WhatsApp (SENSITIVE), music, alarms/timers, read notifications; fuzzy contacts/places; learn from corrections | New `NovaTool`s in `ToolRegistry`; confirmation and Phone-mode unlock rules already in `ActionExecutor`/`ActionPolicy`. Close the Direct-mode voice-check gap before shipping SENSITIVE voice tools. |
| **M5 Any app** | `NovaAccessibilityService` observe→act loop (`read_screen`, `tap`, `type_text`, `scroll`, …), vision fallback, playbooks, 25-step / 2-min limits, pocket-safety overlay | Each tap/type becomes an `ActionRequest` with `uiTexts` / `fieldHints` / `isPasswordField`; the payment, secret-field and irreversible-action rules are already implemented and unit-tested. Accessibility services are also exempt from the background-launch block. |
| **M6 Memory & routines** | Places/people/preferences, routines, optional default digital assistant | `PlacesSource`/`ContactsSource` and the `<context>` block; becoming the assistant (`VoiceInteractionService`) also lifts background-launch limits and turns off competing hotwords |

## Privacy notes

- Requests go from the phone straight to the Claude API. Each request includes the transcript, contact names (up to 200), installed app labels and saved places, so Claude can resolve names. Phone numbers and message contents are not sent.
- Wake-word detection (Porcupine) and voice check (Eagle) run on-device; Picovoice only validates the AccessKey online. Voiceprints never leave the phone. Speech recognition is on-device when the phone supports it, otherwise Google's recognizer. Whispers are transcribed fully on-device by Whisper; the only network use is the one-time model download from Hugging Face.
- The Debug log stays in memory and is never written to disk.
