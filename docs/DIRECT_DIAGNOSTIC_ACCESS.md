# 一次性诊断授权 / One-time diagnostic grants

Vigil 可以用应用自身的诊断权限读取自动连接状态。授予该权限后即可停止 Shizuku。普通诊断入口、关注应用和设置检查默认免授权。

> Looking for English? Jump to [English](#english). · [返回主文档快速上手](../README.zh-CN.md#首次安装与快速上手) / [README Quick Start](../README.md#quick-start)

## 手机内通过 Shizuku 授权

不需要电脑。先保持开发者选项和必要的调试开关开启，通过无线调试启动 Shizuku；回到 Vigil，进入「设置 → 诊断权限」，点击 **「通过 Shizuku 授权」**。应用会按需请求 Shizuku 授权并临时连接辅助进程，连接就绪后自动弹出 DUMP、PACKAGE_USAGE_STATS 和使用情况访问权限确认说明（取消或拒绝授权会自动释放临时状态）。

「允许 Vigil 调用 Shizuku」与「把系统诊断权限授予 Vigil 自身」是两步。该按钮执行第二步，取消确认不授予权限。助手只接受属于本应用的实际 Binder 调用 UID，由它推导用户编号；包名、两项权限（`DUMP`、`PACKAGE_USAGE_STATS`）与对应 AppOp（`GET_USAGE_STATS`，以及尽力尝试为 Vigil 自身放行 `ACCESS_RESTRICTED_SETTINGS`）均为固定值，不会接受调用方自定义命令或授权对象。Vigil 本身不申请也不使用无障碍服务或通知使用权，放行 `ACCESS_RESTRICTED_SETTINGS` 仅用于避免系统后台权限巡检因侧载受限标记而自动将 `GET_USAGE_STATS` 降级为 `ignore`。

授权完成后，应用会自动释放自己的辅助进程并关闭临时连接，同时在「设置 → 诊断权限」显示「诊断权限已就绪」；之后回到连接页即可自动刷新出实时连接状态与「上次检查」时间，此时你可以停止 Shizuku、关闭 USB／无线调试及开发者选项。若受限设置仍处于拦截状态未能自动放行，授权反馈和「设置 → 诊断权限」都会给出温和提示，以便后续必要时通过 **「设置 → 关于 → 系统应用信息」** 手动允许受限设置。系统可能拒绝部分授权，此时显示未完成；不会把未成功的操作显示为已授权，也不会在撤销后自动重新授权。

普通诊断检查默认保持只读；此处一次性诊断授权仅在用户确认后授予本应用自身诊断权限，不修改 GMS 名单或电池策略。若你后续在 HyperOS / MIUI 设备上主动点击并二次确认将 Play 服务加入防冻结名单（可从「设置 → Play 服务防冻结（省电无限制名单）」发起，或在 Shizuku 运行时直接从首页「运行环境」或电池设置返回提醒发起），Vigil 才会通过同一受控辅助进程的独立固定接口（同样校验调用方 UID 为 `com.vigil.app`，硬编码键名 `MILLET_NO_RESTRICT_APP` 与目标包名 `com.google.android.gms`，不接受外部任意命令或参数）仅追加 Play 服务，并在本次写入完成后立即销毁独立的 `:settings_guard` 辅助进程；之后即可立即停止 Shizuku 并关闭调试，全程无后台任务、无开机自启接收器（注：Android `Settings.System` 不提供原子列表追加 API，辅助进程会在写入前复读并在检测到变化时中止，但写入瞬间若系统同时安装/卸载应用或修改其他应用省电策略仍可能覆盖，因此确认弹窗会提示执行此刻勿同时安装/卸载应用或调整其他应用电池设置）。如果不希望安装 Shizuku，设置页同一卡片也提供只读展示的「通过电脑 ADB 补回」单行命令，由用户在电脑终端自行通过 `app_process` 调用 Vigil 的固定 `GmsGuardAdbHelper` 入口（仅校验 shell/root UID 与目标用户编号，复用与 Shizuku 辅助进程完全相同的尽力追加逻辑：校验键非 `null`、已存在时零写入直接退出、原样保留全部现有条目并仅追加 `com.google.android.gms`，含写前复读与写后校验，不接受任意命令或参数；受限于 Android `Settings.System` 无原子 CAS 接口，同样请勿在执行瞬间同时安装/卸载应用或修改其他应用电池策略）。

## 手动通过 ADB 授权

无需安装 Shizuku。可直接进入 Vigil「设置 → 诊断权限 → 通过电脑 ADB 授权」查看、复制或分享适配当前用户编号的单行授权命令（兼容 macOS、Linux、Windows CMD 与 PowerShell）。覆盖升级前先核对 [签名兼容范围](BUILDING.md#upgrade-compatibility)。将手机连接到可信电脑的 ADB 后，主用户（用户编号 `0`）执行以下命令。

```sh
adb shell "pm grant --user 0 com.vigil.app android.permission.DUMP && pm grant --user 0 com.vigil.app android.permission.PACKAGE_USAGE_STATS && (cmd appops set --user 0 com.vigil.app ACCESS_RESTRICTED_SETTINGS allow || true) && cmd appops set --user 0 com.vigil.app GET_USAGE_STATS allow"
```

`0` 对应设备主用户；如果 Vigil 安装在次级用户、应用双开或工作资料中，先运行 `adb shell pm list users` 查出对应用户编号，并将命令中的 `0` 替换为实际用户编号。其中第 3 段放行 `ACCESS_RESTRICTED_SETTINGS` 为尽力而为（用于避免侧载安装后系统权限巡检自动将 `GET_USAGE_STATS` 降为 `ignore`），已附加 `|| true`，即使部分系统不支持该项也不会中断后续 `GET_USAGE_STATS` 授权。这不是普通运行时权限弹窗。

执行完成后返回连接页或展开磁贴，连接页将自动读取实时状态并显示「上次检查」时间（不再提示前往设置授权），「设置 → 诊断权限」显示「诊断权限已就绪」。此时可关闭无线调试、停止 Shizuku。Android 通常在重启和同签名更新后保留这些授权；卸载、撤销或厂商策略可能使其失效。权限具备比连接状态更广的系统诊断、应用使用信息读取能力，该诊断读取路径仅执行当前用户的固定 GMS 服务读取（含连接稳定性摘要）、前台可见时的系统休眠／冻结只读诊断（`greezer` 与 `deviceidle`）以及直接读取受限时的后台任务锁定（`locked_apps`）只读提取，不提供任意命令或系统策略写入接口；新增的一次性授权仅作用于本应用的诊断权限。

## 撤销

主用户（用户编号 `0`；次级用户或工作资料请先通过 `adb shell pm list users` 确认用户编号）执行：

```sh
adb shell pm revoke --user 0 com.vigil.app android.permission.DUMP
adb shell pm revoke --user 0 com.vigil.app android.permission.PACKAGE_USAGE_STATS
adb shell cmd appops set --user 0 com.vigil.app GET_USAGE_STATS default
# 如侧载安装且需要同步恢复受限设置（授权前为 deny），可按原值改回 deny（或 default）
adb shell cmd appops set --user 0 com.vigil.app ACCESS_RESTRICTED_SETTINGS deny
```

撤销后，应用无法再读取 GMS 连接状态，显示未知。撤销不应保留旧的已连接结论。如果此前仅 `GET_USAGE_STATS` 被系统降级为 `ignore`（`DUMP` 与 `PACKAGE_USAGE_STATS` 仍在），Vigil 的「设置 → 诊断权限」会自动重新开放「通过 Shizuku 授权」按钮，可直接重新授权或按上方 ADB 命令恢复，无需先撤销两项 `pm` 权限。

## 状态和限制

- 仅当 `DUMP`、`PACKAGE_USAGE_STATS` 以及允许或默认模式的 `GET_USAGE_STATS` 均就绪时报告连接状态；缺少任一必要权限或使用情况 AppOp 被拒绝时显示未知。`ACCESS_RESTRICTED_SETTINGS` 为可选/尽力放行项：即使仍被拦截，诊断权限依然可就绪（同时提示受限设置状态）。
- 只有读取到受支持的 GMS 当前字段才报告已连接／已断开（英文界面为 Connected／Disconnected）。网络可达、权限已授予、旧结果均不代替实际连接。
- 缺少任一权限、使用情况 AppOp 被拒绝、查询超时、系统拒绝或 GMS 格式变化都不会伪造连接状态。
- 连接页、快捷面板可见时刷新；无常驻通知、前台服务、定时唤醒。进程无法运行时仍有检查空档。连接正常不保证每个应用的通知必达。

## 验证范围

隔离实验 [Android 17 Google APIs run 43263551987](https://github.com/qhsailing/vigil/actions/runs/43263551987) 在普通应用 UID 10234 下运行，没有安装 Shizuku，也没有借用 shell 权限身份。未授权和仅 DUMP 均被系统拒绝；完整授权后，联网、断网、恢复与真实 Google Diagnostics 一致，关闭无线调试和重启后仍可读取，撤销 DUMP 后被拒绝。源码保存在实验提交 `052addfc81ea5216bb15f2f6c96d4aaa04bc954f`。

正式检查另覆盖实际压缩、非调试 APK 的首页、SystemUI 磁贴和授权撤销。Android 17 Google 模拟器结果不能证明 HyperOS 4 会采用完全相同的权限策略；仍需按 [实机检查表](HYPEROS_CHECKS.md) 核对。

## 关闭调试的受控补测

[Android 17 补测 43347647380](https://github.com/qhsailing/vigil/actions/runs/43347647380)（公开状态元数据见 [GitHub Actions API](https://api.github.com/repos/qhsailing/vigil/actions/runs/43347647380)）在普通应用 UID 10234 下，将 USB、无线调试及开发者选项对应的三个 Global 设置置为 0 后，DUMP 和 PACKAGE_USAGE_STATS 仍保留，自身读取返回 Connected。该实验在隔离分支使用额外的、仅用于控制实验开关的 WRITE_SECURE_SETTINGS；正式应用和授权流程都不请求或授予这项权限。它没有模拟 HyperOS 全部设置控制器，仍需手机核对厂商策略。

## English

### Grant via Shizuku

A connected, authorized Shizuku can perform the one-time grants via **Settings → Diagnostic access → Grant via Shizuku** after a separate in-app confirmation — no computer is required. Its fixed helper verifies the actual caller UID/profile and exact package, grants `DUMP`, `PACKAGE_USAGE_STATS`, and `GET_USAGE_STATS`, and also tries to allow `ACCESS_RESTRICTED_SETTINGS` for Vigil itself (optional, best-effort, regardless of installer source) so OEM permission sync (such as HyperOS `PermissionSyncForegroundService`) does not later downgrade `GET_USAGE_STATS` to `ignore`. Vigil does not request or use Accessibility or Notification Listener permissions; allowing `ACCESS_RESTRICTED_SETTINGS` is strictly to prevent automatic `GET_USAGE_STATS` revocation.

### Grant via ADB

Alternatively, explicitly grant the fixed diagnostic permissions once through trusted ADB with a single-line command that works across macOS, Linux, Windows CMD, and PowerShell (`0` is the primary user; run `adb shell pm list users` to find secondary or work profile user IDs):

```sh
adb shell "pm grant --user 0 com.vigil.app android.permission.DUMP && pm grant --user 0 com.vigil.app android.permission.PACKAGE_USAGE_STATS && (cmd appops set --user 0 com.vigil.app ACCESS_RESTRICTED_SETTINGS allow || true) && cmd appops set --user 0 com.vigil.app GET_USAGE_STATS allow"
```

The optional `ACCESS_RESTRICTED_SETTINGS` step uses `|| true` so unsupported ROMs do not block the following `GET_USAGE_STATS allow` command while sideloaded installs on HyperOS still avoid automatic `GET_USAGE_STATS` downgrades.

Once verified, Vigil reads only the fixed current-user GMS service (including optional connection stability telemetry), foreground-only read-only sleep/freeze diagnostics (`greezer` and `deviceidle`), and (when direct settings access is restricted) the read-only `locked_apps` setting under its own UID, without needing a running Shizuku or wireless debugging. Grants normally survive same-certificate updates and reboots (see [upgrade compatibility](BUILDING.md#upgrade-compatibility)); uninstalling, revocation, or OEM policy can remove them.

If only `GET_USAGE_STATS` is downgraded to `ignore`, **Settings → Diagnostic access** automatically re-enables **Grant via Shizuku** so you can re-grant without revoking `DUMP` or `PACKAGE_USAGE_STATS` first. If `ACCESS_RESTRICTED_SETTINGS` remains denied after granting, diagnostic access can still be ready with a warning in the grant feedback and **Settings → Diagnostic access**, and you can allow restricted settings manually via **Settings → About → System app info** if needed.

### Revoke

For the primary user (`0`; replace with the target profile ID from `adb shell pm list users` if needed):

```sh
adb shell pm revoke --user 0 com.vigil.app android.permission.DUMP
adb shell pm revoke --user 0 com.vigil.app android.permission.PACKAGE_USAGE_STATS
adb shell cmd appops set --user 0 com.vigil.app GET_USAGE_STATS default
# Optional: restore ACCESS_RESTRICTED_SETTINGS to its prior mode (deny for sideloaded HyperOS installs, or default otherwise)
adb shell cmd appops set --user 0 com.vigil.app ACCESS_RESTRICTED_SETTINGS deny
```

### Status and limits

- Vigil reports live connection verdicts only when `DUMP`, `PACKAGE_USAGE_STATS`, and `GET_USAGE_STATS` (allowed or default) are ready; `ACCESS_RESTRICTED_SETTINGS` is optional/best-effort.
- Unknown, unsupported, and expired evidence remain distinct from Disconnected. Diagnostic reads after one-time setup remain strictly read-only and work without Shizuku afterward.
- Separately, on HyperOS / MIUI devices, if you explicitly tap and confirm adding Play services to the unrestricted list (from **Settings → Play services unrestricted list**, or directly from **Environment** / the post-battery reset alert when Shizuku is running), Vigil uses a fixed, caller-UID-verified helper method to read `MILLET_NO_RESTRICT_APP`, append only `com.google.android.gms`, re-check right before writing (aborting if the list changed), and exit the dedicated `:settings_guard` helper immediately — no background jobs, no boot receivers, and Shizuku / debugging can be turned off right afterward (note Android `Settings.System` does not expose an atomic CAS append API, so a simultaneous edit by the system at that exact instant could still be overwritten; avoid installing/uninstalling apps or editing battery settings at confirmation time). The same Settings card also offers a read-only **Add via ADB** single-line command dialog for computer users without Shizuku: when run manually on a trusted computer, it invokes Vigil’s fixed `GmsGuardAdbHelper` entry point via `app_process` (checking for shell/root UID and a valid user ID only, with no arbitrary commands or arguments) and shares the exact same best-effort read-check-append-verify routine as the Shizuku helper — aborting if the key is missing or read fails, no-oping without writes if Play services is already listed, preserving existing entries verbatim, re-reading before writing, and verifying afterward (sharing the same non-atomic `Settings.System` caveat, so avoid installing/uninstalling apps or editing battery settings at execution time).
