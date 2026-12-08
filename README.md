<div align="center">
  <img src="docs/assets/vigil-logo.svg" width="96" height="96" alt="Vigil logo" />
  <h1>Vigil</h1>
  <p><strong>No-root, zero-background push diagnostics for HyperOS — check live FCM status from Quick Settings, spot background limits, and jump straight to the right system settings.</strong></p>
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
    <a href="docs/PUSH_TROUBLESHOOTING.md#english-guide">Troubleshooting</a> ·
    <strong>English</strong> / <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

---

## Highlights

Built for unrooted daily-driver HyperOS devices that want clear push visibility without sacrificing battery life, banking compatibility, or system cleanliness:

- **No root, locked bootloader friendly** — no private system writes; basic push checks and settings shortcuts work out of the box.
- **Grant once, then turn debugging off** — complete the optional [one-time diagnostic grant](docs/DIRECT_DIAGNOSTIC_ACCESS.md) via Shizuku or ADB once, then stop Shizuku and disable wireless debugging and Developer options completely.
- **Zero-background design** — no foreground service, no persistent notification, and no background polling or wake locks. Checks run only while the app or Quick Settings panel is open.
- **Quick Settings tile** — pull down the notification shade to view live FCM status, or tap to trigger a rate-limited reconnect and open Google Play services’ FCM diagnostics.
- **Per-app health & direct shortcuts** — inspect Autostart, battery optimization, the unrestricted list, Recents lock, and notification permission in one place, with attention items sorted first and deep links to each app’s exact system settings.

---

## Interface

- **Connection** shows live FCM status, session uptime, and 24-hour stability at the top; a unified **Environment** card for network, Play services, auto-sync, and sleep/freeze policies in the middle; and a compact **Watched apps** entry at the bottom.
- **Apps** lets you choose watched apps, review push and background status at a glance, and jump directly to each app’s system settings.
- **Settings & About** handle one-time Shizuku or ADB grants, the Quick Settings tile, appearance themes, and verified in-app updates.

| Connection | Apps | Settings |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/connection.webp"><img src="docs/screenshots/en/connection.webp" width="248" alt="Connection tab with live FCM status, 24-hour stability, Environment card, and Watched apps summary"></a> | <a href="docs/screenshots/en/apps.webp"><img src="docs/screenshots/en/apps.webp" width="248" alt="Apps tab with watched app checks and a bottom-nav badge for apps needing review"></a> | <a href="docs/screenshots/en/settings.webp"><img src="docs/screenshots/en/settings.webp" width="248" alt="Settings tab with Shizuku and ADB diagnostic access, Quick Settings tile, and theme controls"></a> |

| Choose apps | App details | About Vigil |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/app-picker.webp"><img src="docs/screenshots/en/app-picker.webp" width="248" alt="Full-screen app picker with search, FCM filter, and instant selection"></a> | <a href="docs/screenshots/en/app-details.webp"><img src="docs/screenshots/en/app-details.webp" width="248" alt="App details sheet with push checks, background checks, and direct system settings links"></a> | <a href="docs/screenshots/en/about.webp"><img src="docs/screenshots/en/about.webp" width="248" alt="About screen with version info, in-app update check, and project links"></a> |

*Screenshots captured on an Android emulator with sample app statuses.*

### Quick Settings tile & launcher shortcut

- **Quick Settings tile**: Refreshes every 5 seconds only while the panel is visible (lit `Connected`, grey `Disconnected`, or `?` `Unknown`) and stops immediately when collapsed. Tapping triggers a rate-limited reconnect request and opens Google Play services’ diagnostics.
- **Launcher shortcut**: Long-press the **Vigil** icon and select **FCM diagnostics** to open Google’s diagnostic screen with zero extra permissions.

---

## What Vigil checks

Supports Android 13 (API 33) and newer. Basic checks and settings shortcuts work immediately; automatic FCM status and foreground sleep/freeze checks use the optional [one-time diagnostic grant](docs/DIRECT_DIAGNOSTIC_ACCESS.md).

| Check | What Vigil reads | Shortcuts & notes |
| --- | --- | --- |
| **Live FCM & stability** | Current-user GMS connection state (`Connected`, `Disconnected`, or `Unknown`), session uptime, and 24-hour disconnects, max push delay, and main disconnect reason | Opens Google Play services’ FCM diagnostics; top-bar refresh button and on-demand **Try reconnect** (rate-limited to 1/min when not connected) |
| **Environment** | Push server reachability, Google Play services state, system auto-sync, Play services battery exemption, plus foreground rolling 24-hour HyperOS freeze (with network-suspended tags) and Deep Doze policy checks | Separates **actionable issues** (pinned on top with matching settings buttons) from **non-root system tips** (calmly grouped without red alarms); expand to open any relevant settings screen or read tips |
| **Autostart & notifications** | HyperOS Autostart state, Android notification permission (`POST_NOTIFICATIONS`), and force-stopped state (`FLAG_STOPPED`) | Apps needing attention sort first and feed the bottom-nav badge; links straight to that app’s details and notification settings |
| **Battery & unrestricted list** | HyperOS unrestricted list (`MILLET_NO_RESTRICT_APP`) and Android battery optimization exemption (Doze) | Distinguishes the system reference list from Doze exemption and warns about delayed normal-priority alerts when unexempt; links straight to that app’s battery settings |
| **Recents task lock** | HyperOS multi-user `locked_apps` state with live updates | Locking protects an app when clearing Recents; standard FCM still delivers unlocked, so it stays neutral without false alarms. Opens HyperOS Security Center’s lock-task screen |

Launchable apps without FCM/GCM component declarations can also be watched and inspected.

---

## One-time diagnostic access

To enable automatic live FCM status with 24-hour stability, foreground sleep/freeze diagnostics, and fallback `locked_apps` reads on restricted devices, grant Vigil diagnostic access once using either method:

1. **On-device via Shizuku (no computer required)**: Start Shizuku, open **Settings → Diagnostic access → Grant via Shizuku**, and confirm. Vigil grants only its fixed read-only permissions (`DUMP`, `PACKAGE_USAGE_STATS`, `GET_USAGE_STATS`, plus best-effort `ACCESS_RESTRICTED_SETTINGS` for itself), verifies access, and retires the helper automatically.
2. **Manual via ADB (no Shizuku required)**: Open **Settings → Diagnostic access → Grant via ADB** to view, copy, or share the exact commands for your user profile.

Once verified, Vigil runs its fixed read-only queries under its own UID, so you can **stop Shizuku and disable USB debugging, wireless debugging, and Developer options completely**. See [One-Time Diagnostic Grants](docs/DIRECT_DIAGNOSTIC_ACCESS.md) for full grant, revoke, and verification details.

---

## Privacy & boundaries

- **Strictly read-only, no telemetry**: Never writes to system whitelists or battery policies and collects no analytics. Push server checks run only on foreground network changes or manual refresh; GitHub Releases is contacted only when you check for or install updates.
- **Zero background services**: Declares no foreground service permission, persistent notification, or scheduled wakeups. Passive updates pause if Android reclaims the process and resume when you open Vigil or expand the tile.
- **Honest verdicts**: Automatic FCM verdicts expire after 15 seconds and clear immediately on network or permission changes. Network reachability never reports FCM as Connected.
- **Diagnostic scope**: Vigil inspects device push health and links to system settings; it cannot guarantee delivery for every third-party app (network/VPN routing, GMS, notification channels, and app-specific policies all apply).

---

## Install, build & documentation

- **Requirements & updates**: Supports Android 13 (API 33)+ in English, Simplified Chinese, and Traditional Chinese (following system locale). Open **About → Check for updates** to download updates in-app with automatic signature and SHA-256 verification.
- **Build & packaging**: Package ID `com.vigil.app`, Material Components 1.14.0 (Material 3 Views), R8 code/resource shrinking, ABI-neutral pure DEX (64-bit compatible, no native libraries). Built with AGP 9.5.1, Gradle 9.9.1, JDK 21, `compileSdk 37.2`, and `targetSdk 37`.
- **Documentation**:
  - [HyperOS Push Freeze & Delay Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#english-guide)
  - [One-Time Diagnostic Grants & Validation Scope](docs/DIRECT_DIAGNOSTIC_ACCESS.md)
  - [Building, Signing & Android 17 CI Validation](docs/BUILDING.md)
  - [HyperOS 4 On-Device Verification Checklist](docs/HYPEROS_CHECKS.md)
  - [FAQ: Why Muse (`com.facebook.aura`) background notifications fail on Xiaomi / HyperOS](https://github.com/qhsailing/vigil/discussions/46)

Licensed under MIT — see [LICENSE](LICENSE). HyperOS system-policy research informed by [dingwen07/hyperos-fcm-fix](https://github.com/dingwen07/hyperos-fcm-fix).
