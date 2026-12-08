<div align="center">
  <img src="docs/assets/vigil-logo.svg" width="96" height="96" alt="Vigil logo" />
  <h1>Vigil</h1>
  <p><strong>No-root, zero-background push &amp; background diagnostics for HyperOS — check live FCM status from a Quick Settings tile, wake connections on demand, and jump straight to the right system settings.</strong></p>
  <p>
    <a href="https://github.com/qhsailing/vigil/releases/latest"><img src="https://img.shields.io/github/v/release/qhsailing/vigil?style=flat-square&label=Release" alt="Latest Release" /></a>
    <img src="https://img.shields.io/badge/Root-Not%20Required-2E7D32?style=flat-square" alt="No root required" />
    <img src="https://img.shields.io/badge/Background-Zero-00695C?style=flat-square" alt="Zero background" />
    <img src="https://img.shields.io/badge/Android-13%2B-3DDC84?style=flat-square" alt="Android 13+" />
    <a href="LICENSE"><img src="https://img.shields.io/github/license/qhsailing/vigil?style=flat-square" alt="MIT License" /></a>
  </p>
  <p>
    <strong><a href="https://github.com/qhsailing/vigil/releases/latest/download/Vigil.apk">Download Latest APK</a></strong> ·
    <a href="docs/DIRECT_DIAGNOSTIC_ACCESS.md">One-Time Setup</a> ·
    <strong>English</strong> / <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

---

## Why Vigil

If your phone is already rooted, Magisk and LSPosed modules can hook system services directly. Vigil is built for everyone else — unrooted daily-driver HyperOS devices that want clear push visibility and fast recovery without sacrificing battery, banking compatibility, or system cleanliness:

- **No root, locked bootloader friendly** — no bootloader unlock, no Magisk/LSPosed, no private system-setting writes. Basic checks and settings shortcuts work out of the box.
- **Grant once, then turn everything off** — for automatic live FCM status, complete the optional [one-time diagnostic grant](docs/DIRECT_DIAGNOSTIC_ACCESS.md) via Shizuku or ADB once. After verification, Vigil queries under its own UID so you can stop Shizuku and disable wireless debugging and Developer options completely — avoiding security alerts from banking, payment, or work apps.
- **Zero-background design** — no foreground service, no persistent notification, no background polling or wake locks. You don't need to keep another background watchdog alive just to inspect push health.
- **Quick Settings tile — glanceable status & one-tap wakeup** — pull down the notification shade to see live FCM status (`Connected`, `Disconnected`, or `Unknown`) without opening the app. The tile refreshes only while the panel is expanded and stops immediately when collapsed; tapping it triggers a rate-limited reconnect wakeup and opens Google Play services’ FCM diagnostics directly.
- **Per-app push health & direct settings shortcuts** — inspect each watched app’s HyperOS Autostart, battery no-restrictions (`MILLET_NO_RESTRICT_APP`) and Doze exemption, Recents task lock (`locked_apps`), notification permission, and force-stopped state on one screen. Apps needing attention sort first with a bottom-nav badge, and each check deep-links straight to that app’s exact notification, battery, app info, or lock-task settings page.

---

## What Vigil checks

Supports Android 13 (API 33) and newer. Basic checks and direct settings shortcuts work immediately; automatic FCM status uses the optional [one-time diagnostic grant](docs/DIRECT_DIAGNOSTIC_ACCESS.md).

| Check | What Vigil reads | Shortcuts and details |
| --- | --- | --- |
| **1. GMS / FCM Live Connection & Stability** | Reads current-user GMS service connection state with a semantic status indicator, clearly distinguishing `Connected`, `Disconnected`, and `Unknown`; when available from the same `GcmService` dump, surfaces current session uptime and an inset 24-hour stability panel (disconnect count, max push delay, and main disconnect reason) | Fixed button opens Google Play services’ FCM diagnostics; top-bar refresh action, launcher long-press shortcut, and rate-limited (1/min) **Try reconnect** action right inside the connection card along with the last reconnect attempt timestamp when shown (sends a best-effort GMS heartbeat request and does not guarantee a reconnect; shown whenever not connected; network reachability never claims GMS Connected, and optional stability telemetry clears immediately on grant revocation or on the next refresh after the 15-second validity window expires) |
| **2. App Autostart (`Autostart`)** | Reads HyperOS Autostart status (`Enabled`, `Disabled`, `Partially enabled`, or `Unknown`) | Disabled/partial apps sort first with clear error emphasis and feed the bottom-nav attention badge; opens the exact app’s settings page |
| **3. Battery Policy & No-Restrictions List (`MILLET_NO_RESTRICT_APP` & Doze)** | Read-only check of HyperOS `MILLET_NO_RESTRICT_APP` membership alongside AOSP Doze exemption | Explicitly separates the system reference list from HyperOS’s full battery policy and adds a conditional note when per-app Doze exemption is off (normal-priority alerts such as email may be deferred while idle); deep-links directly to that app’s battery page without falling back to a global app list |
| **4. Recents Task Lock (`locked_apps`)** | Read-only parser for HyperOS’s multi-user `locked_apps` setting, displaying `Locked`, `Not locked`, or `Unknown` with live updates on change | Locking keeps the task when clearing recent apps; standard FCM can still deliver with the lock off, so lock status stays neutral and never triggers false alarms. Direct shortcut opens HyperOS Security Center’s lock-task settings (falling back to guided instructions when unavailable) |
| **5. Environment (Network & System Push Policies)** | Unified read-only check combining Google push server reachability, Google Play services availability, master system auto-sync (`READ_SYNC_SETTINGS`, live-observed when supported), Play services Doze exemption, and (when diagnostic access is granted and Vigil is in the foreground) `dumpsys greezer` Play services background freezes and `dumpsys deviceidle` Deep Doze entry delay | Progressive-disclosure card separating **actionable configuration issues** (offline/unreachable network, disabled Play services, auto-sync off, unexempt Play services battery optimization — pinned on top without expanding, paired with matching settings buttons) from **non-root system advisories** (HyperOS `greezer` freezes when Play services is already exempt, shortened `deviceidle` Deep Doze threshold — shown calmly as tips without red error alarms). Expanding lets you tap any applicable check to open its corresponding system settings screen (network, VPN, Play services, auto-sync, Play services battery, diagnostic access) or read mitigation tips |

For every watched app, Vigil also checks **Android notification permission (`POST_NOTIFICATIONS`)** and the **force-stopped flag (`FLAG_STOPPED`)**, with direct links to that app’s own notification, battery, and details screens. Launchable apps without FCM/GCM component declarations can also be watched and inspected.

---

## Interface and screenshots

- **Connection** is organized into three sections: the FCM connection hero card (live status, 24-hour stability panel, diagnostics, and on-demand reconnect), a unified expandable **Environment** card (network, Play services, auto-sync, and sleep/freeze policies—actionable issues pinned on top with direct settings shortcuts, non-root system advisories shown calmly as tips, and all applicable rows tappable when expanded), and a compact **Watched apps** shortcut card at the bottom.
- **Apps** lets you search for apps to watch and open their push and background checks, with shortcuts to app-specific system settings.
- **Settings** is where you can grant diagnostic access, add the Quick Settings tile, and change the theme. Open **About** to check for updates, find project links, or copy diagnostic information.

| Connection | Apps | Settings |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/connection.webp"><img src="docs/screenshots/en/connection.webp" width="248" alt="FCM connection status, watched-app summary, and network check"></a> | <a href="docs/screenshots/en/apps.webp"><img src="docs/screenshots/en/apps.webp" width="248" alt="Watched apps with diagnostic results and a badge for apps needing review"></a> | <a href="docs/screenshots/en/settings.webp"><img src="docs/screenshots/en/settings.webp" width="248" alt="Diagnostic access via Shizuku, Quick Settings tile, and appearance controls"></a> |

| Choose apps | App details | About Vigil |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/app-picker.webp"><img src="docs/screenshots/en/app-picker.webp" width="248" alt="Full-screen app picker with search, filters, and checkboxes"></a> | <a href="docs/screenshots/en/app-details.webp"><img src="docs/screenshots/en/app-details.webp" width="248" alt="Per-app push and background checks with direct links to system settings"></a> | <a href="docs/screenshots/en/about.webp"><img src="docs/screenshots/en/about.webp" width="248" alt="Vigil version, update check, and project support links"></a> |

*Android emulator screenshots with sample app statuses.*

### Quick Settings tile and launcher shortcut

- The Quick Settings tile refreshes every 5 seconds only while the panel is visible (lit/`Connected`, grey disconnected/`Disconnected`, or question mark/`Unknown`), stops polling when hidden, and clears cached lit state on collapse. Tapping sends a rate-limited best-effort GMS heartbeat reconnect request and opens Google diagnostics.
- Long-press the **Vigil** launcher icon and select **FCM diagnostics** to jump straight to Google’s diagnostic screen with zero extra permissions.

---

## Zero-Background & One-Time Independent Grant

### Zero-Background Guarantees & Honest Limits

- Vigil declares no foreground service permission, shows no persistent notification, and runs no background timers or wake locks.
- System-list (`MILLET_NO_RESTRICT_APP`), Recents lock (`locked_apps`), master auto-sync, and default-network observers are always on while Android keeps the process alive; network reachability probes and privileged `dumpsys` reads (`greezer`, `deviceidle`, and the restricted-device `locked_apps` fallback) run only while Vigil is in the foreground (or manually refreshed), while direct unprivileged `locked_apps` reads continue to refresh on observer changes. Process freezing or reclamation pauses passive updates until you open Vigil or expand the Quick Settings tile.
- Automatic connection verdicts expire after 15 monotonic seconds and invalidate immediately on network or permission changes. Unreadable or unsupported outputs stay `Unknown`.
- Vigil is a diagnostic tool — it does not promise continuous offline monitoring or guaranteed message delivery (network/VPN routing, Google services, notification channels, and app-specific push policies all apply).

### One-Time Independent Diagnostic Access (No Running Shizuku Needed)

To enable automatic GMS connection status (with optional stability telemetry), foreground system sleep/freeze diagnostics (`greezer` and `deviceidle`), and read-only fallback inspection of `locked_apps` when direct settings access is restricted, you can grant Vigil its own diagnostic permissions once:

1. **On-device one-time grant via Shizuku (no computer required)**: Start Shizuku via wireless debugging, open **Vigil → Settings → Diagnostic access**, and tap **Grant via Shizuku**. Vigil requests Shizuku permission if needed, binds its temporary helper, and opens the permission confirmation dialog automatically. The helper verifies the actual Binder caller UID and package name before granting only `DUMP`, `PACKAGE_USAGE_STATS`, and `GET_USAGE_STATS` (and attempting to allow `ACCESS_RESTRICTED_SETTINGS` for Vigil itself so OEM permission sync does not revoke usage access), then verifies access and retires the helper.
2. **Manual one-time grant via ADB (no Shizuku required)**: Open **Vigil → Settings → Diagnostic access → Grant via ADB** to view, copy, or share the exact commands for your current user profile. Full grant and revoke commands are also documented in [One-Time Diagnostic Grants](docs/DIRECT_DIAGNOSTIC_ACCESS.md) (`0` is the primary user; use `adb shell pm list users` to find secondary or work profile user IDs).

Once verified, Vigil executes its fixed read-only queries under **its own UID**, allowing you to **stop Shizuku and turn off USB debugging, wireless debugging, and Developer options completely**. See [grant/revoke instructions and validation scope](docs/DIRECT_DIAGNOSTIC_ACCESS.md).

---

## Build, Verification & License

- **Toolchain**: AGP 9.5.1, SHA-256-verified Gradle 9.9.1, JDK 21 / Java 17 source level, `compileSdk 37.2`, `targetSdk 37`, `minSdk 33`.
- **UI & Packaging**: Package ID `com.vigil.app`. Official Material Components 1.14.0 (Material 3 Views), system-following locale, R8 code/resource shrinking, ABI-neutral pure DEX (64-bit compatible without dummy native libraries). Releases publish a single signed `Vigil.apk` with SHA-256 checksums in release notes.
- **Documentation**:
  - [Building, Signing & Android 17 CI Validation](docs/BUILDING.md)
  - [One-Time Diagnostic Grants & Validation Scope](docs/DIRECT_DIAGNOSTIC_ACCESS.md)
  - [HyperOS 4 On-Device Verification Checklist](docs/HYPEROS_CHECKS.md)
  - [FAQ: Why Muse (`com.facebook.aura`) background notifications fail on Xiaomi / HyperOS](https://github.com/qhsailing/vigil/discussions/46)

Licensed under MIT — see [LICENSE](LICENSE). HyperOS system-policy research informed by [dingwen07/hyperos-fcm-fix](https://github.com/dingwen07/hyperos-fcm-fix).
