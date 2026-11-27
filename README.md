# Meta Glasses Hub — Unified Voice Launcher for Non-Display Meta Smart Glasses

A single unified Android host app (**Kotlin + Jetpack Compose + Meta Wearables DAT 1.1.0**) that lets you launch, use, and switch between all of your **non-display Meta smart glasses** apps (**Ray-Ban Meta / Oakley Meta**) purely by **voice from the glasses** — while your phone stays locked in your pocket.

---

## Why One Unified Hub?

Instead of juggling separate companion APKs that fight over Bluetooth SCO audio, Meta DAT camera sessions, and Android background-launch limits, **Meta Glasses Hub** acts as a lightweight **Glasses OS**:

- **One Meta AI registration & `Permission.CAMERA` approval** shared by every applet.
- **One persistent Pocket Foreground Service** (`GlassesHubService`) keeping Bluetooth audio, TTS, Meta DAT telemetry, and voice routing alive with the phone screen off.
- **Exclusive vs. Ambient Applet Slots**:
  - **Exclusive slot** (owns POV camera + active mic): **Gemini Vision** (Camera QA or Gemini Live) *or* **Keep Groceries** — switching cleanly stops the previous app and hands off the camera/mic automatically.
  - **Ambient slot** (audio ducking only): **Maps Bridge** keeps speaking turn-by-turn Google Maps cues even while you're shopping in Keep Groceries or talking to Gemini Vision.
- **Plug-in `GlassesApplet` architecture**: Adding any future glasses app takes implementing `GlassesApplet` and adding one entry to `AppletRegistry` — voice launch aliases, switching, status readouts, and launcher UI cards update automatically.

---

## Built-In Applets

| Applet | Slot | What You Can Say |
| :--- | :--- | :--- |
| **Gemini Vision** | Exclusive | *"Open Vision"*, *"Ask Vision what brand this is"*, *"Start Gemini Live"* (supports voice escape via live transcript: *"End live session"* or *"Switch to groceries"*) |
| **Keep Groceries** | Exclusive | *"Open Groceries"*, *"Shopping list"*, then *"What's next"*, *"Check off milk"*, *"Add oat milk"*, *"Scan this"* |
| **Maps Bridge** | Ambient | *"Start Maps"*, *"Navigate to Trader Joe's"*, *"Repeat"*, *"ETA"*, *"Stop Maps"* |
| **Global Hub Commands** | Always available | *"Switch to [app]"*, *"Close app"* / *"Go home"*, *"Stop everything"*, *"List apps"*, *"Status"* / *"Battery"*, *"Check for updates"*, *"Pull updates"* |

---

## Built-In Published App Updater (Pull Latest APKs to Phone)

**Meta Glasses Hub** automatically checks your published GitHub repositories (`meta-glasses-hub`, `gemini-vision-meta-glasses`, `meta-keep-groceries`, `meta-maps-bridge`, plus any auto-discovered or extra `owner/repo` entries in Settings):

- Checks **both** latest **GitHub Releases** (`*.apk`) and tracked **`dist/*.apk`** commits on `main`, picking whichever is newer.
- Downloads the latest APK directly onto your phone with live progress and opens Android's Package Installer via `FileProvider`.
- Works out of the box for **public** repos (like `meta-glasses-hub`), and supports **private** repos when you add a GitHub Personal Access Token (`repo` / `contents:read`) in **Hub Settings**.
- Voice triggers: say **"Check for updates"** or **"Pull updates"** (or **"Update [app name]"**) right from your glasses.

---

## Three Hands-Free Wake Triggers

1. **Native `"Hey Meta, start Glasses Hub"`** (`Wearables.startVoiceInvocationsStream` + `LaunchApp`): Zero extra battery drain when configured with a Meta Wearables Developer Center Beta App ID.
2. **Always-On Voice Wake Word (`"Hey Glasses"` / `"Jarvis"`)**: Works immediately in Meta Developer Mode — supports one-breath commands like *"Hey Glasses, open Groceries"* and automatically pauses when `DonState == DOFFED` or hinges fold closed.
3. **Capacitive Temple Tap (`MediaSession` AVRCP)**: Single/Double tap summons the Voice Launcher; Triple tap closes the active applet (or speaks status & battery).

---

## Adding a Future Glasses App

1. Create a class implementing `GlassesApplet` (`core/applet/GlassesApplet.kt`) with your `id`, `displayName`, `slot` (`EXCLUSIVE` or `AMBIENT`), `voiceAliases`, and `onStart` / `onVoiceCommand` / `onStop`.
2. Register it in `HubCoordinator.registry` (`core/HubCoordinator.kt`).

That's it — the Voice Launcher automatically routes your new app's voice aliases, handles camera/mic handoffs, and renders its card in the companion UI.

---

## Build & Install

```powershell
# Run JVM unit tests, build debug APK, and export to dist/meta-glasses-hub-debug.apk
.\gradlew.bat testDebugUnitTest build

# Install onto a connected Android phone
adb install -r dist\meta-glasses-hub-debug.apk
```
