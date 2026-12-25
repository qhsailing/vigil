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

Built for unrooted daily-driver HyperOS devices that want clear push visibility without unlocking the bootloader, running background services, or leaving debugging enabled:

- **No root, locked bootloader friendly** — strictly read-only by default, with core checks and system settings shortcuts ready out of the box; on HyperOS / MIUI, Vigil also checks whether Google Play services is in the unrestricted battery list and offers an optional one-time Shizuku helper to append it.
- **Grant once, then turn debugging off** — after completing the optional [one-time diagnostic grant](#one-time-diagnostic-access) via Shizuku or ADB, stop Shizuku and turn off debugging and Developer options completely.
- **Zero-background architecture** — runs no background services, jobs, or wake locks; periodic refreshes run only while the UI or Quick Settings tile is visible (details in [Privacy and Boundaries](#privacy--boundaries)).
- **Quick Settings tile & launcher shortcut** — check live `FCM · Connected / Disconnected / Unknown` status and trigger rate-limited reconnects from Quick Settings, or long-press the app icon to try opening **FCM diagnostics** with no extra grant.
- **Focused per-app diagnostics** — inspect Autostart, notification permission, force-stopped state, battery policy, and Recents lock in one place; only detected push blockers on watched apps sort to the top and light up the bottom-nav red dot.

---

## Interface

- **Connection**: live FCM verdict, session uptime, and **Last 24 hours** stability metrics; **Environment** for network, Play services, auto-sync, HyperOS unrestricted list, and sleep/freeze policies; and a **Watched apps** summary.
- **Apps**: watch messaging apps and VPN/proxy clients, see issues pinned first, and jump straight to each app’s system settings.
- **Settings & About**: one-time Shizuku/ADB diagnostic access, HyperOS **Play services unrestricted list** status and one-time add flow, Quick Settings tile, appearance themes, and verified in-app updates.

| Connection | Apps | Settings |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/connection.webp"><img src="docs/screenshots/en/connection.webp" width="248" alt="Connection tab showing live FCM status, 24-hour stability, HyperOS Play services unrestricted-list alert in Environment, Watched apps summary, and bottom-nav red dots"></a> | <a href="docs/screenshots/en/apps.webp"><img src="docs/screenshots/en/apps.webp" width="248" alt="Apps tab showing watched apps with Autostart and notification alerts highlighted in red, neutral unrestricted battery list rows, and bottom-nav red dots"></a> | <a href="docs/screenshots/en/settings.webp"><img src="docs/screenshots/en/settings.webp" width="248" alt="Settings tab showing ready diagnostic access, HyperOS Play services unrestricted list card with one-time Shizuku action, Quick Settings tile, and theme selector"></a> |

| Choose apps | App details | About Vigil |
| :---: | :---: | :---: |
| <a href="docs/screenshots/en/app-picker.webp"><img src="docs/screenshots/en/app-picker.webp" width="248" alt="Choose apps screen with search, All / FCM/GCM / Watched filter chips, and instant checkboxes"></a> | <a href="docs/screenshots/en/app-details.webp"><img src="docs/screenshots/en/app-details.webp" width="248" alt="App details sheet with push checks, neutral battery policy guidance, and direct system settings buttons"></a> | <a href="docs/screenshots/en/about.webp"><img src="docs/screenshots/en/about.webp" width="248" alt="About Vigil screen showing version 1.3.0 (15), in-app update check, documentation links, and environment copy utility"></a> |

*Screenshots captured on an Android 17 emulator in simulated HyperOS mode with sample app statuses.*

---

## Quick Start

### 1. Install and update

- **Requirements**: Android 13 (API 33) or newer on HyperOS / MIUI and stock Android devices with Google Play services (Android 7.0–12 devices can use [v1.0.5](https://github.com/qhsailing/vigil/releases/tag/v1.0.5)). Follows system locale automatically in English, Simplified Chinese, and Traditional Chinese.
- **Install**: Download the signed `Vigil.apk` from the [latest GitHub Release](https://github.com/qhsailing/vigil/releases/latest).
- **In-app updates**: Vigil checks the latest GitHub Release automatically when you open the app (showing a changelog dialog and red dots on the **Settings** tab, the **About** entry, and the logo in About when a new version is available), and you can also check anytime in **Settings → About → Check for updates**. When a release provides a signed APK and `SHA-256`, **Install update** downloads it, verifies the `SHA-256`, package ID, strictly higher `versionCode`, and that its signing certificate matches the installed app, then opens Android’s system installer to confirm (first-time updates may ask to allow installing unknown apps). Same-certificate upgrades normally keep your watched list and diagnostic grants.

### 2. Out-of-the-box vs one-time setup

Seeing `FCM connection: unknown` on first launch is normal — core checks work immediately, while live FCM telemetry and sleep/freeze checks unlock after one optional grant:

| Capability tier | What works |
| --- | --- |
| **Out of the box (no diagnostic grant)** | Per-app checks (Autostart, notifications, unrestricted battery list, Android battery exemption, force-stopped, readable Recents lock), core **Environment** checks (push network, Play services status & battery exemption, auto-sync, plus **Play services unrestricted list** on HyperOS / MIUI), system settings shortcuts, and **Open FCM diagnostics** |
| **One-time diagnostic grant** | Live **FCM connection** verdicts (`Connected` / `Disconnected`), **Session uptime**, **Last 24 hours** stats (when exposed by Play services), rolling 24h Play services freeze & **System deep sleep** checks, per-app read-only freeze & unacknowledged FCM broadcast hints on HyperOS app rows and details (when Play services is enabled), live Quick Settings tile refreshes, and fallback Recents lock reads |
| **Optional: Play services unrestricted list (HyperOS / MIUI)** | Read-only check works with no extra diagnostic grant, pinning an alert + **Add to unrestricted list** (when Shizuku is running), **Start Shizuku to add** (when Shizuku is installed but stopped), or **Open unrestricted list** button in **Environment**, a red dot on **Settings**, and a `Play services unlisted` subtitle on live Quick Settings tile verdicts when Play services is missing from `MILLET_NO_RESTRICT_APP`. Confirm once via Shizuku or copy the safe single-line **Add via ADB** command in Settings to append only `com.google.android.gms` |

<a id="one-time-diagnostic-access"></a>
<a id="3-complete-the-one-time-diagnostic-grant-and-turn-off-debugging"></a>

### 3. Grant once, then turn debugging off

Full commands, multi-user/work-profile notes, and revoke steps live in [One-Time Diagnostic Grants](docs/DIRECT_DIAGNOSTIC_ACCESS.md#english).

- **Method A — On-device via Shizuku (no computer)**: Temporarily enable Developer options and wireless debugging, then install and start Shizuku (if Shizuku isn’t installed, tapping **Grant via Shizuku** offers a **Get Shizuku** shortcut). Open **Settings → Diagnostic access → Grant via Shizuku** and confirm **Grant diagnostic access**. On HyperOS, if **Play services unrestricted list** shows `Not listed`, you can also run **Add to unrestricted list via Shizuku** in the card right below while Shizuku is running.
- **Method B — Computer via ADB (no Shizuku)**: Tap the ungranted prompt at the top of **Connection** (or open **Settings → Diagnostic access**) → **Grant via ADB → Copy command** (pre-filled for your current user ID) and run the single-line command over USB debugging.
- **Sideloaded “restricted settings” note**: If **Diagnostic access** warns that restricted settings are still blocked in App info, open **Settings → About → System app info** and enable **Allow restricted settings** so HyperOS background permission sync does not downgrade usage access later.
- **Turn debugging off**: Once **Connection** shows live status and **Diagnostic access** reads `Ready · works without Shizuku or debugging`, stop (or uninstall) Shizuku and turn off wireless debugging, USB debugging, and Developer options completely.

### 4. Watch apps (including VPN / proxy) and add the Quick Settings tile

- **Choose watched apps**: Open **Apps → Choose apps** and pick your messaging, social, and email apps. Keep the default **All** filter (not just **FCM/GCM**) so you can also watch your **VPN or proxy client** and check its Autostart, battery policy, and Recents lock.
- **Add the tile**: Open **Settings → Quick Settings tile → Add FCM status tile** (if your ROM suppresses the dialog, edit Quick Settings manually and drag **Vigil** in). The tile refreshes every 5 seconds only while expanded and stops when collapsed; tapping triggers a rate-limited reconnect and attempts to open Play services’ FCM diagnostics.

---

## What Vigil Checks

| Check | What Vigil reads | Alert level & shortcuts |
| --- | --- | --- |
| **Live FCM & stability** | Current-user GMS connection (`Connected` / `Disconnected` / `unknown`), **Session uptime**, and **Last 24 hours** disconnects, max push delay, and main reason | Top-bar manual refresh; **Try reconnect** appears when not connected (shared 1-minute rate limit); **Open FCM diagnostics** attempts to open Google’s diagnostic screen |
| **Environment** | Push server network, Google Play services, system auto-sync, unified Play services background keep-alive (combining Android battery exemption, HyperOS unrestricted list, and 24h background freezes with `network suspended` tag), and **System deep sleep** | Actionable issues highlight in red, pin on top, and expose direct buttons (when HyperOS’s unrestricted list omits Play services, Vigil also lights a red dot on **Settings**, shows `Play services unlisted` on live Quick Settings tile verdicts, offers an in-place confirmation prompt via **Add to unrestricted list** when Shizuku is running, offers **Start Shizuku to add** to launch Shizuku directly when installed but stopped, or jumps to **Settings** — where **Add via ADB** is also available — when Shizuku is absent, and exposes it as a second button alongside **Battery optimization** on dual anomalies instead of sending you to a system battery page that hides Play services’ toggle); idle freezes when battery-exempt and shortened deep sleep stay calm **tips** |
| **Autostart, notifications & state** | HyperOS **Autostart**, Android **Notification permission**, and **Force-stopped** state | Detected issues (`Disabled` / `Partially enabled`, `Denied`, or `Force-stopped: Yes`) highlight in red, flag **Needs review**, sort first, and show a red dot on **Apps** for watched apps (unknown stays neutral); jumps to **App settings** and **Notification settings** |
| **Battery & unrestricted list** | HyperOS **Unrestricted battery list** (`MILLET_NO_RESTRICT_APP`) and **Android battery exemption** (Doze) | Both stay **neutral** and never flag **Needs review** (see [FAQ 5](#5-why-arent-unrestricted-battery-or-recents-lock-flagged-red-and-why-can-an-app-still-miss-alerts) for when Unrestricted battery helps and how read-only detail-sheet hints work); jumps to **Battery settings** |
| **Recents task lock** | HyperOS multi-user **Recents lock** with live updates | Stays **neutral** with no false alarms; protects VPN / proxy or non-FCM apps from “Clear all”; jumps to Security Center’s lock list or manual steps |

*Expanded Environment rows are all tappable (5 rows when Play services is enabled, or 4 when unavailable). When the push server is unreachable, the network row attempts to open **VPN settings** (falling back to network settings if unavailable); in other states it prefers Android’s Internet panel. On HyperOS builds where the unrestricted list is readable, tapping **Play services background keep-alive** confirms adding Play services in place when unlisted and Shizuku is running, offers a direct **Open Shizuku** prompt (with an **Open Settings** fallback) when Shizuku is installed but stopped, jumps to **Settings** when Shizuku is absent or Play services is already listed, or opens the freeze explanation dialog (and opens Android’s battery optimization list if Doze exemption is missing, with a second button for the unrestricted list on dual anomalies), while builds where the list is unavailable keep the system battery settings shortcut.*

---

## FAQ and Troubleshooting

### 1. Why does Vigil show "FCM connection: unknown" or lose access later?

- **Not granted yet**: Expected before setup — complete [Quick Start Step 3](#3-grant-once-then-turn-debugging-off).
- **Worked earlier, then reverted to `unknown`**: On sideloaded installs, HyperOS permission sync can downgrade usage access if restricted settings stayed blocked. Open **Settings → About → System app info** and enable **Allow restricted settings** — if usage access was already revoked, **Grant via Shizuku** re-enables automatically (or re-run **Grant via ADB**; while grants are still ready and only the warning shows, the Shizuku button stays disabled while ADB remains available).
- **Still `unknown` while grants are ready**: Tap top-bar refresh and compare with **Open FCM diagnostics**; Vigil never uses network reachability to fake `Connected`.

### 2. Why does Environment report "Background freezes in 24h", and why is there no "Unrestricted" switch for Play services?

- **Check Last 24 hours first**: If disconnects are rare and max push delay is short, brief screen-off freezes scheduled by HyperOS rarely disrupt delivery.
- **Missing “Unrestricted” toggle**: Some HyperOS 4 CN builds manage Play services as a privileged system component and hide its **Unrestricted** battery toggle in system settings, even though the underlying freezer whitelist (`MILLET_NO_RESTRICT_APP`) still governs `greezer` freezing and omits Play services by default.
- **Adding Play services to HyperOS’s underlying list**: When Shizuku is running, confirm adding Play services directly from the alert in **Environment** (when Shizuku is installed but stopped, tap **Start Shizuku to add** right from **Environment** to launch Shizuku and return; or open **Settings → Play services unrestricted list** to add via Shizuku or copy the single-line **Add via ADB** command without Shizuku), then turn Shizuku and Developer options off. On some HyperOS builds, installing or uninstalling any app, changing any app’s battery policy, or some reboots/OS updates may cause PowerKeeper to reset `MILLET_NO_RESTRICT_APP` (routine updates of already-installed apps normally keep it listed) — if that happens, briefly start Shizuku again (or run the ADB command from **Settings**), add Play services back, and turn debugging off afterward. Note that HyperOS bedtime **Sleep mode** still temporarily freezes background processes (including Play services and unrestricted apps) after ~30 minutes of stationary overnight idle (varies by build) and resumes them on exit. See the [Push Freeze & Delay Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#english-guide) for deeper diagnostics.

### 3. How do I fix frequent disconnects, long push delays, or heartbeat timeouts?

1. **Check proxy routing and node stability**: Make sure `mtalk.google.com` and `alt1`–`alt8-mtalk.google.com` (TCP `5228`, `5229`, `5230`, `443`) are **not matched to `DIRECT`** on networks that cannot reach Google reliably, and avoid nodes with aggressive idle NAT timeouts.
2. **Relax limits on your VPN / proxy app**: Watch it from **Apps → Choose apps** (**All** filter), then enable **Autostart**, **Unrestricted** battery policy, and optionally **Recents lock**.
3. **Compare Wi-Fi vs mobile data**: Tap **Push server network** inside **Environment** (when reachable or offline) to open the Internet panel and isolate router or carrier NAT drops.

### 4. What does "Deep sleep threshold is shortened to about 50s" affect?

Stock Android typically waits ~30–64 minutes before Deep Doze; Vigil displays a tip whenever entry delay is under 5 minutes. At the Android Deep Doze layer, **high-priority FCM** (most instant messaging) can still wake the device as long as the target app is not frozen by HyperOS `greezer`, whereas **normal-priority FCM** (some email or non-urgent alerts) may be batched — per-app battery exemption does not change FCM priority. Check that Battery Saver or scheduled Sleep mode is off; only if you previously wrote custom `device_idle_constants`, follow [Step 3 of the Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#step-3-diagnose-deep-sleep-shortened-under-1-minute-and-check-reversible-adb-reset) for reversible ADB checks.

### 5. Why aren't Unrestricted battery or Recents lock flagged red, and why can an app still miss alerts?

- **Why battery & lock stay neutral**: Not every watched app needs Unrestricted battery or Recents lock, and setting all everyday apps Unrestricted increases standby drain and bypasses runaway-CPU freeze protection, so Vigil does not automatically flag them red.
- **When to enable Unrestricted battery on HyperOS**: On some HyperOS 4 builds, when a background process stays alive in memory and is frozen by `greezer` under default Smart battery optimization, the system may skip even **high-priority FCM** broadcasts (`Greezer Denial`) instead of thawing the process — especially affecting apps with a Notification Listener or other resident service, as well as cached messaging and social apps. Set **Unrestricted** battery for **VPN / proxy apps**, **non-FCM always-on apps**, and **pure-FCM messaging or alert apps** that must receive real-time alerts while idle — then **open the app once** afterward so any already-frozen process thaws, and re-check **Settings → Play services unrestricted list** in case PowerKeeper reset HyperOS’s list. Apps using **Android system sync** (like **Gmail** or **Google Calendar**), domestic **MiPush** apps, and non-urgent apps usually don’t need it. Reserve **Recents lock** for VPN / proxy or non-FCM apps that must survive “Clear all”.
- **Read-only runtime hints on app rows & details**: On granted HyperOS devices with Play services enabled (reusing existing diagnostic reads without extra `dumpsys` calls), calm badges on the **Apps** list and a matching card in app details surface when an unrestricted app’s existing process is still frozen (with an **Open app** shortcut when launchable) or when an unlisted app recently logged an unacknowledged FCM broadcast (noting whether it is also currently frozen). Default-optimized apps with no unacknowledged FCM broadcast — such as Gmail — stay clean with no extra badge or card. Returning from an app's **Battery settings** shortcut on HyperOS also alerts you with a quick **Add now** (when Shizuku is running) or **Review** action if changing battery policy removed Play services from the unrestricted list.
- **How to clear Force-stopped**: If an app shows `Force-stopped: Yes (open the app once to resume)`, tap **Open app** right below it in the detail sheet (or launch it manually) to clear Android’s stopped state.
- **Still missing alerts while Connected**: Review **Last 24 hours** disconnects (multi-hour overnight gaps that recover in the morning are commonly caused by HyperOS bedtime **Sleep mode**, which freezes background processes after ~30 minutes of stationary idle, varies by build), check whether the app needs **Unrestricted** battery on HyperOS to avoid `greezer` drops, verify system notification channels and in-app mute/DND settings, confirm `Force-stopped: No`, and consider signing out/in while connected to refresh app-side push registration (see [Discussion #46](https://github.com/qhsailing/vigil/discussions/46)). For full diagnosis, watch both affected apps and your VPN/proxy client, then use **Settings → Troubleshooting → Export logs** (or **Settings → About → Export logs**) to generate a redacted log.

### 6. Can Shizuku and Developer options stay off? Do updates keep grants, and how do I revoke?

- **Yes, keep them off**: Once granted, Vigil runs fixed read-only queries under its own UID, so you can stop or uninstall Shizuku and disable debugging and Developer options completely (if HyperOS’s unrestricted list is ever reset later, briefly start Shizuku once to add Play services back, then turn it off again).
- **Updates & reboots**: Reboots, in-app updates, and same-certificate `adb install -r` upgrades normally preserve grants and watched apps (cloud backup is disabled, so new devices need one-time setup).
- **Revoking & diagnostics**: Revoke anytime via [One-Time Diagnostic Grants · Revoke](docs/DIRECT_DIAGNOSTIC_ACCESS.md#revoke) or by uninstalling. Use **Settings → About → Copy diagnostic environment** for a compact device header, or watch affected apps plus your VPN/proxy client and use **Export logs** (**Settings → Troubleshooting** or **Settings → About**) to share, save to **Downloads**, or copy a redacted `.txt` diagnostic log (device IDs, emails, notification content, channel/group names, Wi-Fi names, MACs, and public IPs are stripped locally; device model, ROM build, push/network/sync/freeze states, and watched app package names, labels, and anonymized channel states are included — review before sharing publicly).

---

<a id="privacy--boundaries"></a>

## Privacy and Boundaries

- **Read-only by default, transparent foreground analytics**: Does not modify system whitelists or battery policies out of the box (diagnostic setup only grants Vigil’s own diagnostic permissions). Tapping **Export logs** parses read-only diagnostic snapshots strictly on-device, strips device IDs, email addresses, notification content, channel/group names, Wi-Fi names, MACs, and public IPs, and outputs device model, ROM build, push/network/sync/freeze states, and watched app package names, labels, and anonymized channel states; temporary `.txt` files stay inside app cache (auto-pruned after 1 hour or on next launch, keeping at most 3 files) until you explicitly choose to share, save to **Downloads** (via `MediaStore.Downloads`, requiring no storage permission), or copy them — nothing is uploaded automatically, and any copy saved to **Downloads** persists there (not auto-deleted by Vigil, even after uninstall) until you delete it manually. The only optional system-policy write runs when you explicitly tap and confirm adding Play services to HyperOS’s unrestricted list (from **Settings**, **Environment**, or the post-battery reset alert): a temporary Shizuku helper verifies the caller, re-reads `MILLET_NO_RESTRICT_APP` before writing and aborts if it changed (best-effort append; avoid installing/uninstalling apps or editing battery settings at the moment of confirmation), appends only `com.google.android.gms`, and requests immediate helper teardown (if cleanup times out, Vigil prompts you to stop Shizuku manually). For users without Shizuku, the same Settings card also displays a read-only **Add via ADB** single-line command that you can run manually on a trusted computer to invoke Vigil’s fixed `GmsGuardAdbHelper` entry point with the same best-effort read-check-append-verify routine. Official signed releases include zero-SDK, strictly foreground-only anonymous usage stats (sent via HTTPS to PostHog or the release’s configured proxy) to improve HyperOS and popular-app compatibility — regular events are tied only to a random sandbox UUID and carry the device model, full ROM build, ROM region, and coarse diagnostic/feature states while omitting hardware IDs, app package names, raw search input, clipboard contents, and raw `dumpsys` logs (`$ip` is overwritten to `0.0.0.0`), whereas watched-app package names and compatibility states omit the installation UUID, device model, full ROM build, and ROM region, use UTC day-level timestamps, and send in staggered single-event requests with one-time random IDs so they are not tied to your install ID in analytics. Debug and source builds compiled without analytics credentials send nothing (full event catalog and proxy notes in [Anonymous Usage Analytics](docs/ANALYTICS.md#english)).
- **Network requests**: Probes `mtalk.google.com` on initial foreground entry, when catching up a pending check on resume, on foreground network changes, or on manual refresh/reconnect; contacts GitHub Releases only in the foreground when opening the app to check for updates (with HTTP ETag revalidation) or when you tap **Check for updates** or **Install update**; in official signed builds configured with analytics credentials, dispatches lightweight JSON requests exclusively while in the foreground (no new requests once backgrounded; no-op in Debug and unconfigured source builds).
- **Zero background persistence & honest verdicts**: Declares no foreground service permission, background jobs, boot receivers, persistent notifications, or wake locks. Periodic 5-second FCM refreshes run only while **Connection** or the Quick Settings tile is visible (while the process naturally remains in memory, a default-network change may trigger a single FCM re-check). Automatic verdicts expire after 15 seconds on the monotonic clock, and network reachability never reports FCM as `Connected`.
- **Diagnostic scope**: Vigil inspects device push state and links to system settings; final notification delivery also depends on proxy routing, GMS, notification channels, and each app’s server policy.

---

<a id="install-build--documentation"></a>

## Documentation and Build Info

> You can open this guide on your phone anytime from **Settings → About → Documentation & guides**.

- [HyperOS Push Freeze & Delay Troubleshooting Guide](docs/PUSH_TROUBLESHOOTING.md#english-guide) — 5-step diagnosis & reversible Deep Doze ADB checks
- [One-Time Diagnostic Grants & Validation Scope](docs/DIRECT_DIAGNOSTIC_ACCESS.md#english) — Shizuku/ADB grant, multi-user, and revoke commands
- [Building, Signing & Android 17 CI Validation](docs/BUILDING.md) — reproducible builds, signing, and CI checks
- [HyperOS 4 On-Device Verification Checklist](docs/HYPEROS_CHECKS.md) — real-device smoke checklist
- [Anonymous Usage Analytics](docs/ANALYTICS.md#english) — transparent event catalog, privacy boundaries, and optional edge proxy setup
- [Community discussion: app-side push policy case (Discussion #46)](https://github.com/qhsailing/vigil/discussions/46)

**Build stack**: `com.vigil.app` · Material Components `1.14.0` (Material 3 Views) · Shizuku API `13.1.5` · R8 code & resource shrinking · ABI-neutral pure DEX (64-bit compatible, no native libraries) · AGP `9.5.1` · Gradle `9.9.1` · JDK `21` (Java `17` source) · `minSdk 33` · `compileSdk 37.2` · `targetSdk 37`.

Licensed under MIT — see [LICENSE](LICENSE). Based on [ReedGAOOO/FCMGuard-HyperOS](https://github.com/ReedGAOOO/FCMGuard-HyperOS), with HyperOS policy research informed by [dingwen07/hyperos-fcm-fix](https://github.com/dingwen07/hyperos-fcm-fix).
