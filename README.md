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
    <a href="#quick-start">Quick Start</a> ·
    <a href="#faq-and-troubleshooting">FAQ &amp; Troubleshooting</a> ·
    <a href="docs/PUSH_TROUBLESHOOTING.md#english-guide">Deep Troubleshooting</a> ·
    <strong>English</strong> / <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

---

## Highlights

Built for unrooted daily-driver HyperOS devices that want clear push visibility without unlocking the bootloader, rooting, running background services, or leaving debugging switches enabled:

- **No root, locked bootloader friendly** — strictly read-only by default, with core checks and system settings shortcuts out of the box; on HyperOS / MIUI, Vigil also checks whether `com.google.android.gms` is in the unrestricted battery list and offers an optional one-time Shizuku helper to append it.
- **Grant once, then turn debugging off** — complete the optional [one-time diagnostic grant](docs/DIRECT_DIAGNOSTIC_ACCESS.md#english) via Shizuku or ADB (and optionally add Play services to HyperOS’s unrestricted list once via Shizuku), then stop Shizuku and disable debugging and Developer options completely.
- **Zero-background architecture** — no foreground service, no persistent notification, no background jobs, no boot receivers, no background polling, and no wake locks; active refreshes run only while the UI or Quick Settings panel is visible.
- **Quick Settings tile & launcher shortcut** — pull down Quick Settings to check live FCM status and trigger rate-limited reconnects, or long-press the app icon and tap **FCM diagnostics** with zero extra permissions.
- **Per-app health & direct shortcuts** — inspect Autostart, notification permission, the unrestricted battery list, Android battery exemption, and Recents lock in one place, with apps needing review sorted first and quick jumps to system settings.

---

## Interface

- **Connection** shows live FCM status, session uptime, and **Last 24 hours** stats at the top; a unified **Environment** card for network, Play services, auto-sync, and sleep/freeze policies in the middle; and a **Watched apps** entry at the bottom.
- **Apps** lets you choose watched apps, review push and background settings at a glance, and jump directly to each app’s system settings.
- **Settings & About** handle one-time Shizuku or ADB grants, the HyperOS **Play services unrestricted list** check and one-time add flow, the Quick Settings tile, appearance themes, and verified in-app updates.

| Connection | Apps | Settings |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/connection.webp"><img src="docs/screenshots/en/connection.webp" width="248" alt="Connection tab with live FCM status, 24-hour stability, Environment card, and Watched apps summary"></a> | <a href="docs/screenshots/en/apps.webp"><img src="docs/screenshots/en/apps.webp" width="248" alt="Apps tab with watched app checks and a bottom-nav badge for apps needing review"></a> | <a href="docs/screenshots/en/settings.webp"><img src="docs/screenshots/en/settings.webp" width="248" alt="Settings tab with Shizuku and ADB diagnostic access, Quick Settings tile, and theme controls"></a> |

| Choose apps | App details | About Vigil |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/app-picker.webp"><img src="docs/screenshots/en/app-picker.webp" width="248" alt="Full-screen app picker with search, FCM filter, and instant selection"></a> | <a href="docs/screenshots/en/app-details.webp"><img src="docs/screenshots/en/app-details.webp" width="248" alt="App details sheet with push checks, background checks, and direct system settings links"></a> | <a href="docs/screenshots/en/about.webp"><img src="docs/screenshots/en/about.webp" width="248" alt="About screen with version info, in-app update check, and project links"></a> |

*Screenshots captured on an Android emulator with sample app statuses.*

---

## Quick Start

### 1. Download, install, and update

- **Requirements**: Supports Android 13 (API 33) and newer on HyperOS / MIUI and stock Android devices with Google Play services (Android 7.0–12 devices can use [v1.0.5](https://github.com/qhsailing/vigil/releases/tag/v1.0.5)). UI automatically follows system locale in English, Simplified Chinese, and Traditional Chinese.
- **Install**: Download the signed `Vigil.apk` from the [latest GitHub Release](https://github.com/qhsailing/vigil/releases/latest) and install it (allow unknown-app installs if prompted).
- **In-app updates**: Open **Settings → About → Check for updates**. When a release includes a verified APK asset and `SHA-256`, tap **Install update** to verify package ID, higher version code, signing certificate, and integrity automatically before installing (otherwise **Open release** lets you verify manually). Same-certificate updates normally preserve your watched apps and diagnostic grants.

### 2. Out-of-the-box checks vs one-time diagnostic grant

Seeing `FCM connection: unknown` on first launch is normal — core checks work immediately, while automatic live FCM status and sleep/freeze checks require one optional setup step:

| Setup state | What works |
| --- | --- |
| **Out of the box (no grant required)** | Per-app checks (Autostart, notification permission, unrestricted battery list, Android battery exemption, force-stopped state, and Recents lock where directly readable), core **Environment** checks (push network, Play services enabled & battery exemption, system auto-sync, plus **Play services unrestricted list** on HyperOS / MIUI), system settings shortcuts, **Open FCM diagnostics**, and the launcher **FCM diagnostics** shortcut |
| **After one-time diagnostic grant** | Adds automatic live **FCM connection** verdicts (`Connected` / `Disconnected`), **Session uptime** and **Last 24 hours** stats (when Play services exposes parsable telemetry), foreground rolling 24-hour Play services freeze and **System deep sleep** checks, live Quick Settings tile refreshes, and fallback Recents lock reads on restricted ROMs |
| **Optional: Play services unrestricted list (HyperOS / MIUI, one-time Shizuku)** | Read-only status check works out of the box with zero permissions and pins an alert in **Environment** plus a red dot badge on the **Settings** tab whenever Play services is missing from `MILLET_NO_RESTRICT_APP`. Tap **Open unrestricted list** (or open the **Settings** tab) and confirm **Add to unrestricted list via Shizuku** to append only `com.google.android.gms` once; the helper exits immediately so you can turn off Shizuku and Developer options right away |

<a id="one-time-diagnostic-access"></a>

### 3. Complete the one-time diagnostic grant and turn off debugging

**Which method to choose**: Prefer no computer? Use **Method A** via Shizuku (an open-source tool for on-device grants; if it isn’t installed, tapping **Grant via Shizuku** provides a **Get Shizuku** shortcut). Already have a computer with ADB (`platform-tools`) installed? Use **Method B**. Full details live in [One-Time Diagnostic Grants](docs/DIRECT_DIAGNOSTIC_ACCESS.md#english).

**Method A — On-device via Shizuku (no computer required)**
1. Temporarily enable Developer options and wireless debugging, then install and start Shizuku.
2. Open **Settings → Diagnostic access → Grant via Shizuku** and confirm **Grant diagnostic access**.
3. Wait until it shows **App diagnostic access is ready**; Vigil retires its temporary helper automatically.

**Method B — Manual via ADB (no Shizuku required; computer with ADB needed)**
1. Open **Settings → Diagnostic access → Grant via ADB** and tap **Copy commands** (pre-filled with your active user ID, including secondary or work profiles).
2. Connect your phone with USB debugging enabled and run the 4 fixed grant commands (granting only Vigil’s own diagnostic permissions; all checks remain strictly read-only, and allowing restricted settings is optional).

> **HyperOS sideload “restricted settings” note**: Vigil tries to allow restricted settings for itself so HyperOS background permission sync does not downgrade usage access later. If the **Diagnostic access** status reads *Ready · restricted settings are still blocked in App info; the system may revoke access later*, open **Settings → About → System app info** and enable **Allow restricted settings** from the overflow menu.

**Verify and turn debugging off**: Return to the **Connection** tab — you should now see `FCM connection: Connected` (or `Disconnected`) along with **Last checked** (if it still says `unknown`, see [FAQ 1](#1-why-does-vigil-show-fcm-connection-unknown-or-lose-access-later)). Once the **Diagnostic access** status reads `Ready · works without Shizuku or debugging`, **stop (or uninstall) Shizuku and turn off wireless debugging, USB debugging, and Developer options completely**.

### 4. Add watched apps and VPN or proxy tools

1. Open **Apps → Choose apps** and select the messaging, social, and email apps you rely on for timely notifications.
2. **Include your VPN or proxy app**: The picker defaults to the **All** filter (do not stay only on **FCM/GCM**, or you will miss proxy clients without FCM receivers). Adding your proxy app to **Watched apps** lets you check its Autostart, battery policy, and Recents lock state and jump to system settings to relax background limits.
3. Back in **Apps**, apps flagged **Needs review** sort to the top. Tap any card to open its **App settings** (for Autostart), **Notification settings**, **Battery settings** (falls back to App info if unavailable), and **Recents lock** (opens HyperOS Security Center’s lock list, or shows manual steps if unavailable).

### 5. Add the Quick Settings tile and read the Connection tab

- **Add the tile**: Open **Settings → Quick Settings tile → Add FCM status tile** (if your ROM suppresses the prompt, pull down Quick Settings, tap Edit, and drag **Vigil** into active tiles). The tile refreshes every 5 seconds only while expanded (`FCM · Connected`, `FCM · Disconnected`, or `FCM · Unknown`) and stops when collapsed; tapping runs a best-effort rate-limited reconnect (when Play services and network are available) and attempts to open Play services’ FCM diagnostics.
- **Read the Connection tab top-to-bottom**:
  - **Top FCM card**: Displays the live verdict, **Last checked**, plus **Session uptime** and **Last 24 hours** stats (**Disconnects**, **Max push delay**, **Main disconnect reason**) when reported by Play services. Tap the top-bar refresh icon anytime; when not connected, **Try reconnect** appears (shared 1-minute rate limit).
  - **Middle Environment card**: Separates **actionable issues** (e.g., `1 issue`, pinned on top in red with badge priority and buttons such as **Network settings**, **VPN settings**, **Sync settings**, **Play services settings**, or **Open unrestricted list** on HyperOS) from **non-root system tips** (e.g., `1 tip`, shown calmly without red alarms). Expand the environment details to tap any row (6 items on HyperOS with Play services enabled, 5 on stock Android, or 4 when Play services is missing or disabled and its keep-alive and unrestricted-list rows hide; the network row opens **VPN settings** when the push server is unreachable, and otherwise opens Android’s Internet connectivity panel before falling back to Wi-Fi/wireless settings).
  - **Bottom Watched apps card**: Opens the app picker when 0 apps are watched; once apps are watched, shows watched and **Needs review** counts and opens the **Apps** tab.

---

## What Vigil Checks

| Check | What Vigil reads & alert level | Shortcuts & notes |
| --- | --- | --- |
| **Live FCM & stability** | Current-user GMS state (`FCM connection: Connected`, `Disconnected`, or `unknown`), plus **Session uptime** and **Last 24 hours** stats when parsable from Play services | **Open FCM diagnostics** attempts to launch Google’s diagnostic screen; top-bar refresh and on-demand **Try reconnect** when not connected |
| **Environment** | **Push server network**, **Google Play services**, **System auto-sync**, **Play services background keep-alive** (24h freezes, longest duration, `network suspended` tag), **Play services unrestricted list** (HyperOS / MIUI), and **System deep sleep** | Actionable issues highlight in red, pin on top, and take badge priority (Play services missing from HyperOS’s unrestricted list also adds a red dot to the **Settings** tab and jumps directly to the Settings card); when Play services is already battery-exempt, freezes and shortened deep sleep stay calm tips; every expanded row is tappable |
| **Autostart & notifications** | HyperOS **Autostart**, Android **Notification permission**, and force-stopped state | Any issue highlights in red, sorts first, and shows a red dot on the **Apps** tab (triggered only for watched, scanned apps with confirmed issues; unknown stays neutral); opens **App settings** and **Notification settings** |
| **Battery & unrestricted list** | HyperOS **Unrestricted battery list** and **Android battery exemption** (Doze) | Both stay neutral and do not flag **Needs review** (reserve **Unrestricted battery** for VPN / proxy or non-FCM always-on apps; see [FAQ 6](#6-what-is-the-difference-between-recents-lock-unrestricted-battery-list-android-battery-exemption-and-force-stopped)); **Battery settings** opens battery controls or falls back to App info |
| **Recents task lock** | HyperOS multi-user **Recents lock** with live updates | Stays neutral with no false alarms; protects an app when clearing Recents (useful for VPN / proxy or non-FCM always-on apps); **Recents lock** opens Security Center’s lock list or manual instructions |

---

## FAQ and Troubleshooting

### 1. Why does Vigil show "FCM connection: unknown" or lose access later?

- **Not granted yet**: Before one-time setup, the header shows `Grant diagnostic access in Settings for automatic checks.` Follow [Quick Start Step 3](#3-complete-the-one-time-diagnostic-grant-and-turn-off-debugging).
- **Worked earlier, then reverted to `unknown`**: On sideloaded installs where restricted settings stayed blocked, HyperOS background permission sync can automatically downgrade usage access. Open **Settings → About → System app info**, enable **Allow restricted settings**, then return to **Settings → Diagnostic access** — Vigil automatically re-enables **Grant via Shizuku** (or run the **Grant via ADB** commands again) without revoking permissions first.
- **Still `unknown` while grants are ready**: A read may have timed out or a newer Play services build changed its output format. Tap the top-bar refresh icon and compare against **Open FCM diagnostics**; Vigil never uses network reachability to fake `Connected`.

### 2. Why does Environment report "Background freezes in 24h" while Play services has no "Unrestricted" switch?

- **Check Last 24 hours first**: HyperOS periodically triggers background freezes during screen-off idle. If **Disconnects** is low and **Max push delay** is short, occasional brief freezes rarely disrupt delivery, so Vigil classifies them as a calm **tip**.
- **Why Play services has no “Unrestricted” switch**: Some HyperOS builds (such as certain HyperOS 4 CN builds) manage Google Play services as a privileged system component and omit the battery **Unrestricted** toggle on its details screen. Not seeing that toggle is normal; just confirm **Environment** does not warn that Play services lacks Android battery exemption (if your ROM exposes the switch, set it to **Unrestricted**).
- **About `network suspended` and HyperOS’s unrestricted list**: This tag means network-freeze markers appeared in Play services’ freeze logs (it does not prove an individual FCM socket was cut; if a ROM omits timestamps, the count falls back to untimestamped dump entries). On HyperOS / MIUI builds where `greezer` frequently freezes Play services and drops FCM after screen-off, open **Settings → Play services unrestricted list** to see whether Play services is listed and, if needed, tap **Add to unrestricted list via Shizuku** once (afterward you can turn off Shizuku and Developer options immediately). Routine app updates normally keep Play services listed, but changing any app’s battery policy (or uninstalling an unrestricted app) in system settings may reset HyperOS’s list — return to **Settings** to add it back in one tap if needed. Also check Question 3 and the [Push Freeze & Delay Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#english-guide).

### 3. How do I fix high 24-hour disconnects, long max push delay, or closed and timed-out connections?

When **Main disconnect reason** repeatedly shows **Connection closed by network or server** or **Connection heartbeat timed out**, check these three items first:

1. **Verify push routing rules and node stability**: Confirm `mtalk.google.com` and `alt1-mtalk.google.com`–`alt8-mtalk.google.com` (TCP ports `5228`, `5229`, `5230`, `443`) are **not accidentally matched to `DIRECT`** on networks that cannot reach Google reliably, and route them over a stable node without aggressive NAT idle timeouts or frequent node switching.
2. **Check your VPN or proxy app’s background settings**: Add your proxy client in **Apps → Choose apps** (using the **All** filter), open system settings to enable **Autostart** and **Unrestricted** battery policy to reduce screen-off restrictions, and optionally lock it in Recents so “Clear all” does not close it.
3. **Compare Wi-Fi vs mobile data**: Switch networks from Quick Settings (or, when **Push server network** is reachable/offline, expand **Environment** and tap it to open the Internet panel) to rule out router or carrier NAT timeouts.

### 4. What does "Deep sleep threshold is shortened to about 50s" affect, and can I restore it?

- **Real impact**: Stock Android normally waits ~30–64 minutes of stationary screen-off time before Deep Doze; Vigil surfaces a tip whenever the total entry delay is under 5 minutes (commonly ~50s on some HyperOS builds). During deep sleep, **high-priority FCM** (most instant messaging) can still wake apps, while **normal-priority FCM** (such as some email or non-urgent alerts) may be deferred and batched at the system and Play services layer — per-app battery exemption does not change FCM priority or guarantee immediate delivery.
- **What to check**:
  1. Confirm **Battery Saver**, **Ultra Battery Saver**, or scheduled **Sleep mode** power-saving rules are not active.
  2. Only if you confirm that you or an older optimizer script wrote custom `device_idle_constants`, follow [Step 3 of the Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#step-3-diagnose-deep-sleep-shortened-under-1-minute-and-check-reversible-adb-reset) to back up the value first and run reversible ADB checks (if it already returns `null`, active timings come from firmware or device defaults and have no general persistent non-root switch).

### 5. FCM is Connected and app checks pass: why does an app still miss alerts or deliver them only when opened?

1. **Use Last 24 hours to check background stability**: Unlocking the screen often reconnects Wi-Fi or VPN back to `Connected`; check **Disconnects** and **Max push delay** to help spot frequent drops or long delays while idle.
2. **Check system notification settings and in-app mute separately**: Make sure system Do Not Disturb or Sleep mode is not silencing alerts. Tap **Notification settings** inside Vigil’s app detail sheet to confirm message channels, lock-screen alerts, and banners are enabled, then check inside the target app itself that chats or notifications are not muted or set to Do Not Disturb.
3. **Confirm the app is not force-stopped**: Verify the app detail sheet reads `Force-stopped: No`.
4. **Check app-side push registration**: After phone migration or re-enabling GMS, an app’s push registration can still be affected by its own client or server policy. For apps that re-register push tokens on sign-in, try signing out and back in while `FCM connection: Connected` (or toggle notifications inside the app).

### 6. What is the difference between Recents lock, Unrestricted battery list, Android battery exemption, and Force-stopped?

- **Recents lock**: Protects an app from “Clear all” in Recents. Standard high-priority FCM wakes unlocked apps, so `Not locked` stays neutral; lock is mainly helpful for VPN / proxy or non-FCM always-on apps.
- **Unrestricted battery list vs Android battery exemption**: On HyperOS, setting an app’s battery policy to **Unrestricted** toggles both `MILLET_NO_RESTRICT_APP` (HyperOS’s freezer whitelist) and Android’s Doze exemption. Standard FCM apps generally do not need **Unrestricted battery** (high-priority FCM wakes them as long as Autostart and notifications are enabled, and per-app battery exemption does not change FCM priority or guarantee immediate delivery for normal-priority FCM during Deep Doze). Keeping everyday apps Unrestricted increases standby drain and prevents the system from freezing runaway background CPU bugs, so Vigil keeps both rows neutral and recommends Unrestricted only for VPN / proxy apps or non-FCM apps that keep their own background connection.
- **Force-stopped: Yes (open the app once to resume)**: Indicates Android’s stopped state, in which normal background push delivery typically cannot wake the app; launch the app once to clear it.

### 7. Can Shizuku and Developer options stay off after granting? Do updates keep grants, and how do I revoke?

- **Yes, turn everything off**: Once diagnostic access is ready (and, if desired on HyperOS, Play services has been added to the unrestricted list), Vigil runs its fixed read-only queries under its own UID and requires no background Shizuku service — you can stop or uninstall Shizuku and turn off wireless debugging, USB debugging, and Developer options completely. If changing another app’s battery policy in system settings later resets HyperOS’s unrestricted list, start Shizuku briefly once to add Play services back and turn it off again.
- **Reboots & updates normally keep grants**: Reboots, in-app **Check for updates**, and same-certificate `adb install -r` upgrades normally preserve diagnostic grants and your watched list (OEM policies or uninstalling can still clear them; cloud backup is disabled, so a new device needs one-time setup again).
- **Revoking & reporting issues**: Revoke anytime via the commands in [One-Time Diagnostic Grants · Revoke](docs/DIRECT_DIAGNOSTIC_ACCESS.md#revoke) (or by uninstalling); cached FCM verdicts clear back to `unknown`. When filing an issue, tap **Settings → About → Copy diagnostic environment** to copy the app version, Android and HyperOS/MIUI versions, and device model.

---

<a id="privacy--boundaries"></a>

## Privacy and Boundaries

- **Read-only by default, no telemetry**: Strictly read-only out of the box and collects no analytics. Only when you explicitly tap **Add to unrestricted list via Shizuku** in **Settings** on HyperOS and confirm will Vigil run a one-time Shizuku helper call to append only `com.google.android.gms` into `MILLET_NO_RESTRICT_APP` (exiting the helper immediately when done). Vigil probes `mtalk.google.com` only on foreground network changes or manual refresh, and contacts GitHub Releases only when you tap **Check for updates** or **Install update**.
- **Zero-background architecture**: Declares no foreground service permission, boot receiver, background job, persistent notification, background polling, or wake locks. Active 5-second refreshes run only while the Connection tab or Quick Settings tile is visible (a default-network change may trigger a single refresh while the process naturally remains in memory), pause if Android reclaims the process, and resume when you open Vigil or expand the tile.
- **Accurate verdicts**: Automatic FCM verdicts expire after 15 seconds, re-verify permissions on read and render, and refresh or clear on network or usage-access changes. Network reachability never reports FCM as Connected.
- **Diagnostic scope**: Vigil inspects device push health and links to system settings; it cannot guarantee delivery for every third-party app (network/proxy routing, GMS, notification channels, and each app’s own server policies all apply).

---

<a id="install-build--documentation"></a>

## Documentation and Build Info

> You can also open this guide on your phone anytime from **Settings → About → Documentation & guides**.

- **Guides & references**:
  - [HyperOS Push Freeze & Delay Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#english-guide) (includes reversible ADB checks for shortened Deep Doze)
  - [One-Time Diagnostic Grants & Validation Scope](docs/DIRECT_DIAGNOSTIC_ACCESS.md#english)
  - [Building, Signing & Android 17 CI Validation](docs/BUILDING.md)
  - [HyperOS 4 On-Device Verification Checklist](docs/HYPEROS_CHECKS.md)
  - [Community discussion: app-side push policy case (Discussion #46)](https://github.com/qhsailing/vigil/discussions/46)
- **Build & packaging**: Package ID `com.vigil.app`, Material Components 1.14.0 (Material 3 Views), R8 code and resource shrinking, ABI-neutral pure DEX (64-bit compatible, no native libraries). Built with AGP 9.5.1, Gradle 9.9.1, JDK 21, `minSdk 33`, `compileSdk 37.2`, and `targetSdk 37`.

Licensed under MIT — see [LICENSE](LICENSE). HyperOS system-policy research informed by [dingwen07/hyperos-fcm-fix](https://github.com/dingwen07/hyperos-fcm-fix).
