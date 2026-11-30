# Task Manager (Gaming Mode)

Lightweight Android task manager powered by [Shizuku](https://shizuku.rikka.app/), extended with **Gaming Mode** to keep background/social apps from auto-restarting while you game.

## Features

- **Normal Mode (`[ gaming: OFF ]`)**:
  - Lists running user apps (or all background UID processes via `[ show: all ]`) sorted by RSS memory.
  - Individual `[ stop ]` and multi-select `[ force stop selected ]` using `am force-stop --user 0`.
- **Gaming Mode (`[ gaming: ON ]`)**:
  - Turns stop actions into **Freeze** (`pm disable-user --user 0` followed by `am force-stop --user 0`), preventing FCM push/background services from restarting the app until Gaming Mode is turned OFF.
  - **Write-ahead tracking**: frozen package names are persisted to `SharedPreferences` (`gaming_mode`) before disabling so you never lose track of frozen apps.
  - **Gaming Preset (`[ preset (N) ]`)**: save your frequent background apps (e.g. social/chat apps) for 1-tap freeze when turning Gaming Mode ON.
  - **Persistent Notification (`GamingService`)**: ongoing status notification with a 1-tap **`Turn OFF & restore`** button (`pm enable --user 0`) directly from the shade.
  - **Protected Packages (`StopPolicy`)**: prevents stopping or freezing system packages, persistent apps, launcher, active keyboard, dialer, Shizuku, or local ADB helpers.
- **Local Terminal Bridge (`BridgeService` + `cli/taskman`)**:
  - Optional localhost-only (`127.0.0.1:38765`) paired bridge with `status`, `processes`, `stop`, `gaming`, `freeze`, `unfreeze`, and XOS memory policy helpers.

## Requirements

- Android 8.0+ (SDK 26+; built for `targetSdk 36`).
- Shizuku running (ADB / UID 2000) and granted to **Task Manager**.

## Building

Requires JDK 11+ and Android SDK (`aapt2`, `d8`, `zipalign`, `apksigner`, `android.jar`).

1. Generate a local keystore (kept out of git):
   ```sh
   keytool -genkeypair -keystore taskman.keystore -alias taskman \
     -keyalg RSA -keysize 2048 -validity 36500
   ```
2. Create a gitignored `local.env` in the repo root:
   ```sh
   KEYSTORE="$DIR/taskman.keystore"
   KEY_ALIAS="taskman"
   KEYSTORE_PASS="your-keystore-password"
   KEY_PASS="your-key-password"
   ```
3. Build and verify:
   ```sh
   ./build.sh
   ```
   Output APK: `build/taskman.apk`.

## CLI Usage

Copy `cli/taskman` to your `PATH` (e.g., `~/.local/bin/taskman`):

```sh
taskman pair
taskman status
taskman gaming status
taskman gaming on --preset
taskman freeze com.example.app -y
taskman unfreeze com.example.app
taskman gaming off
```
