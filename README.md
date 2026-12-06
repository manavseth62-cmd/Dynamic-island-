# Dynamic Island for Android

Android app that displays a Dynamic-Island-style pill using an Android Accessibility Service overlay. It does **not** request the general “Display over other apps” permission.

## Build an APK on GitHub

1. Create a new GitHub repository.
2. Upload the **contents** of this project (the `app`, `gradle`, `.github`, and root Gradle files) to the repository root. Do not upload the enclosing `DynamicIsland` folder as an extra nested directory.
3. Open the repository's **Actions** tab.
4. Wait for the **Build APK** workflow to finish successfully. It also runs automatically after each push.
5. Open the completed workflow run, scroll to **Artifacts**, and download `DynamicIsland-debug-APK`.
6. Extract the artifact ZIP; install the APK inside it on your phone.

The workflow builds a **debug APK** for testing. It is not a Play Store release/signing setup.

## Build locally

Open this folder in Android Studio with JDK 17 and let Gradle sync. Then choose **Build > Build Bundle(s) / APK(s) > Build APK(s)**.

## First-time setup (Moto E13 / Android 13)

1. Install and open the app.
2. If Android blocks Accessibility or Notification access for a sideloaded app, open App info > menu (⋮) > **Allow restricted settings**, then return to Settings.
3. Enable **Dynamic Island** under Settings > Accessibility. The service uses `TYPE_ACCESSIBILITY_OVERLAY`; no separate overlay permission is required.
4. Enable **Notification access** for notification and media-session features.
5. Grant the requested runtime permissions for call status, contact lookup, Bluetooth device names, notifications, and flashlight. You can deny optional permissions, but the related feature may be limited.
6. Grant **Write settings** for brightness and **Do Not Disturb access** for DND controls. Disable battery optimization only if the phone keeps stopping the service.

## Feature notes and Android limitations

- Notification display and media controls require Notification access. Some apps do not expose album art, track position, or all transport controls.
- Incoming-call status depends on Android/OEM telephony broadcasts and granted phone permissions. Answer/decline support varies by Android version, dialer, and device policy; this app cannot guarantee call control on every phone.
- Flashlight requires camera permission and a device flash. Brightness and DND actions require their special settings access. Screenshot, lock-screen, and notification-shade actions are provided by Android Accessibility global actions and may vary by device.
- Recording detection reports audio capture sessions visible to Android's `AudioManager`; it cannot detect every kind of screen or system recording.
- Android normally reconnects an enabled Accessibility Service after reboot. There is no fake “auto-start” switch in the app. Battery-management policies may still affect reliability.
- Bluetooth device names may be hidden unless Nearby devices permission is granted. Wired headset broadcasts are device-dependent.

## Project details

- Minimum Android: 7.0 (API 24)
- Target / compile SDK: 34
- Java: 17
- Android Gradle Plugin: 8.5.2
- Kotlin: 1.9.24
- Gradle: 8.7 (provided by the GitHub Actions workflow)

## Important

A successful GitHub Actions build confirms compilation, not real-device behavior. Test each feature on the target phone after granting the relevant permissions.
