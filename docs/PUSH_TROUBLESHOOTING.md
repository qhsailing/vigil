# HyperOS 后台冻结与推送延迟排查指南 / Push Freeze & Delay Troubleshooting

当你在 HyperOS 设备上遇到息屏后通知延迟、Vigil「运行环境」提示 **Google Play 服务后台冻结（greezer）** 或 **系统深度休眠缩短至 1 分钟以内（约 50 秒～1 分钟）** 时，可按以下五步逐项排查。

> Looking for English? Jump to [English Guide](#english-guide).

---

## 第一步：先看顶部「近 24 小时统计」，区分正常待机冻结与真实断连

看到 `greezer` 后台冻结记录**并不自动代表推送失效**。先对照连接页顶部的 **「近 24 小时统计」** 面板：

- **断连次数很少、推送最长延迟较短**：说明即使息屏期间偶发短暂 `FZ -> THAW` 冻结，FCM 长连接仍能在心跳周期内正常维持或快速恢复，通常无需过度处理。
- **频繁断连（如反复出现「连接心跳超时无响应」或「网络或服务器关闭了连接」）、推送最长延迟达到数十分钟**，且下方「Play 服务后台保活与冻结」显示近 24 小时多次较长冻结或标注 **「冻结时暂停网络」**（冻结期间同时暂停了 `NET_SOCKET` / `NET_CHAIN` 网络套接字）：请继续按第二至第四步排查。

---

## 第二步：核对 Google Play 服务电池设置（区分 HyperOS 4 与旧版差异）

1. **Android 电池优化豁免（Doze 白名单）**：先确认 Vigil「运行环境」中没有报红「Google Play 服务未豁免系统电池优化」。多数机型默认已豁免；若报红，请按提示开启豁免。
2. **关于 HyperOS 省电策略「无限制」开关**：
   - **国行 HyperOS 4 等机型**：Google Play 服务属于特权系统组件，系统在「电量详情」页**刻意隐藏了「省电策略 / 无限制」开关**（且不会写入普通应用的 `MILLET_NO_RESTRICT_APP` 名单）。点进 Play 服务电量详情看不到「无限制」按钮属于正常系统设计，无需反复寻找。
   - **部分旧版 MIUI / 国际版 ROM**：如果点进 Play 服务电池设置后系统确实提供了「省电策略」选项，可顺手确认设为 **「无限制」**。

---

## 第三步：排查「系统深度休眠缩短至 1 分钟以内」的三大来源与 ADB 恢复方法

原生 Android 通常在息屏静止约 **30～64 分钟** 后才进入深度休眠（Deep Doze）；部分 HyperOS 机型会将进入延迟压缩到 **1 分钟以内**（常见如 `inactive_to=15s` + `sensing_to=15s` + `locating_to=5s` + `idle_after_inactive_to=15s`，合计约 50 秒；不同机型或系统版本下 Vigil 卡片也可能显示为约 1 分钟）。

- **实际影响**：深度休眠期间，**高优先级 FCM**（多数即时通讯消息）仍可穿透唤醒设备；但**普通优先级 FCM**（如部分邮件、资讯类推送）会被系统延后并合并到维护窗口才投递。
- **三大常见来源（按序检查）**：
  1. **系统省电模式 / 夜间睡眠模式**：确认是否开启了省电模式、超级省电或「智能作息 / 睡眠模式」自动省电规则。
  2. **HyperOS「电量与性能」（PowerKeeper）固件与云控策略**：系统级默认调度，系统设置中无独立开关。
  3. **第三方省电工具或历史脚本残留**：曾安装过的省电优化工具或 ADB 脚本可能写入了自定义的全局 `device_idle_constants`。

**可回滚的 ADB 自查与恢复命令**（连接电脑开启 USB 调试后执行，命令已将管道放在手机端以兼容 macOS / Linux / Windows，查完即可关闭调试）：

```sh
# 1. 检查是否存在自定义 Global 覆盖（系统未覆写时通常返回 null）
#    若返回非 null，请先复制保存原值以便需要时回滚
adb shell settings get global device_idle_constants

# 2. 查看当前实际生效的 Deep Doze 计时参数
adb shell "dumpsys deviceidle | grep -E 'inactive_to=|sensing_to=|locating_to=|idle_after_inactive_to='"

# 3. 仅当第 1 步返回非 null（存在自定义覆盖）时，删除覆盖以恢复系统默认值
adb shell settings delete global device_idle_constants

# 如需回滚到第 1 步记录的原值：
# adb shell settings put global device_idle_constants '<原值>'
```

> **如实说明**：如果第 1 步本身就返回 `null`，说明缩短后的阈值来自当前 ROM 的 PowerKeeper 固件策略，而非第三方残留；免 Root 设备下没有持久化系统开关，即使临时覆盖在重启或策略同步后仍会由系统接管。

---

## 第四步：把「自启动 + 省电无限制 + 任务锁定」配给代理与应用

在 HyperOS 4 上，Play 服务自身由系统底层托管，用户侧最立竿见影的配置项集中在**代理 / VPN 应用**与**具体需要收信的目标应用**：

1. **网络与代理 / VPN 保活与分流**：
   - 若使用代理 / VPN 连接 Google 推送服务器，请务必给代理应用开启 **自启动 + 省电策略「无限制」+ 最近任务锁定**，防止息屏后代理自身先被冻结导致 FCM 心跳超时。
   - 确认代理规则对 `mtalk.google.com` 及 `alt1-mtalk.google.com`～`alt8-mtalk.google.com`（常用 TCP 端口 `5228`、`5229`、`5230`、`443`）走稳定线路，避免频繁切换出口节点或过短的 NAT / 空闲连接超时。
   - 若仅在特定 Wi-Fi 或移动网络下断连，可先切换网络并在 Vigil 连接页观察「主要断连原因」是否从超时/重置恢复正常。
2. **目标关注应用的独立设置**：
   - 在 Vigil「应用」页将需要及时收信的应用加入关注，逐项核对 **自启动已开启**、**通知权限已授予**、**省电无限制名单已包含**，且 **未被强行停止**。
   - 对依赖普通优先级通知的应用（如邮件客户端），可点开应用详情进入系统「电池设置」按需开启单应用 Android 电池优化豁免，或在最近任务中锁定该应用。
   - 应用案例示例：个别应用自身的推送通道策略也会影响送达，可参考 [国行小米 / HyperOS 收不到 Muse（`com.facebook.aura`）后台通知的原因与自查方法](https://github.com/qhsailing/vigil/discussions/46)。

---

## 第五步：免 Root 与已 Root 方案的客观能力边界

- **免 Root 设备**：国行 HyperOS 在系统底层内置了针对 GMS 的息屏限制策略（如 `greezer` 的 `mGmsLimitEnabled`），即便 Play 服务已豁免 Android 电池优化，息屏深度待机或夜间睡眠时仍可能被系统周期性冻结。Vigil 坚持**严格只读、零后台常驻**，帮你把所有用户可配置的保活项一次检查到位、排查掉 50 秒休眠或代理断连等诱因，并通过下拉快捷磁贴随时查看状态或手动尝试重连；但免 Root 状态下任何普通应用或 ADB 命令都无法彻底关闭系统底层 `greezer` 冻结调度，也无法永久改写 PowerKeeper 托管的深度休眠阈值。
- **已 Root 设备**：如果完成上述配置后仍受困于底层冻结或激进休眠，可在已 Root 设备上按需配合系统级模块做底层调整，再用 Vigil 的「近 24 小时统计」与近 24 小时冻结次数客观对照调整前后的实际效果。

---

## English Guide

Use this five-step checklist when notifications are delayed after screen-off on HyperOS, or when Vigil’s **Environment** card reports **Google Play services background freezes (`greezer`)** or a **shortened Deep Doze threshold (under 1 minute, around 50s–1m)**.

### Step 1: Check “Last 24 hours” first to separate normal idle freezes from real disconnects

Seeing `greezer` freeze events does **not** automatically mean push delivery is broken. Start with the **Last 24 hours** panel at the top of the **Connection** tab:

- **Few disconnects and short max push delay**: occasional brief `FZ -> THAW` freezes during screen-off idle rarely disrupt FCM delivery; no aggressive changes are needed.
- **Frequent disconnects (e.g., repeated heartbeat timeouts or connection closed) and long max push delays**, paired with multiple long freezes in 24h or a **network suspended** tag (`NET_SOCKET` / `NET_CHAIN` sockets paused while frozen): work through Steps 2–4 below.

### Step 2: Check Google Play services battery status (HyperOS 4 vs older builds)

1. **Android battery optimization exemption (Doze whitelist)**: confirm Vigil’s **Environment** card does not show a red warning for Play services battery exemption. Most ROMs exempt it by default; if flagged, follow the prompt to exempt it.
2. **About the HyperOS “Unrestricted” battery toggle**:
   - **HyperOS 4 CN builds**: Google Play services is managed as a privileged system core package, so HyperOS intentionally omits the **Unrestricted** battery toggle on its battery details screen (and never writes `com.google.android.gms` to `MILLET_NO_RESTRICT_APP`). Not seeing an Unrestricted button there is normal.
   - **Older MIUI / Global builds**: if your ROM does expose a battery policy switch on Play services’ battery screen, confirm it is set to **Unrestricted**.

### Step 3: Diagnose “Deep sleep shortened under 1 minute” and check reversible ADB reset

Stock Android typically enters Deep Doze after **30–64 minutes** of stationary screen-off time. Some HyperOS builds shorten this delay to **under 1 minute** (commonly ~50 seconds such as `inactive_to=15s` + `sensing_to=15s` + `locating_to=5s` + `idle_after_inactive_to=15s`; Vigil may also show ~1m depending on the ROM build).

- **Impact**: **high-priority FCM** (most instant messaging alerts) can still wake the device during Deep Doze, while **normal-priority FCM** (such as some email or non-urgent alerts) may be deferred and batched into maintenance windows.
- **Three common sources (check in order)**:
  1. **Battery Saver / Sleep mode**: confirm Battery Saver, Ultra Battery Saver, or scheduled bedtime power saving is not active.
  2. **HyperOS PowerKeeper firmware / dynamic policy**: OEM-managed scheduling with no Settings toggle.
  3. **Leftover third-party optimizer overrides**: prior battery-tuning apps or scripts may have written custom `device_idle_constants`.

**Reversible ADB inspection & reset** (enable USB debugging only while running, then turn it off; piping runs on-device so commands work across macOS, Linux, and Windows):

```sh
# 1. Check for any custom Global override (normally returns null on stock configs)
#    If non-null, save the output first so you can roll back if needed
adb shell settings get global device_idle_constants

# 2. Inspect active Deep Doze timing constants
adb shell "dumpsys deviceidle | grep -E 'inactive_to=|sensing_to=|locating_to=|idle_after_inactive_to='"

# 3. Only if Step 1 is non-null, delete the override to restore system defaults
adb shell settings delete global device_idle_constants

# To roll back to the value saved in Step 1:
# adb shell settings put global device_idle_constants '<original>'
```

> **Honest boundary**: if Step 1 already returns `null`, the shortened threshold comes directly from the ROM’s PowerKeeper policy rather than a leftover override; without root, it stays managed by the system across reboots.

### Step 4: Configure Autostart, Unrestricted battery, and Recents lock for your proxy and watched apps

On HyperOS 4, Play services itself is system-managed, so the highest-impact user controls are on your **VPN/proxy app** and your **target notification apps**:

1. **Network & VPN / proxy keep-alive and routing**:
   - If you rely on a VPN or proxy app to reach Google push servers, enable **Autostart**, **Unrestricted** battery policy, and **Recents lock** for that proxy app so it is not frozen after screen-off.
   - Keep `mtalk.google.com` and `alt1-mtalk.google.com`–`alt8-mtalk.google.com` (TCP ports `5228`, `5229`, `5230`, `443`) on a stable route without aggressive NAT idle timeouts or frequent exit-node switching.
   - Compare Wi-Fi vs mobile data and watch whether **Main disconnect reason** in Vigil changes.
2. **Per-app checks in Vigil**:
   - Add affected apps to **Watched apps** in the **Apps** tab and verify **Autostart**, **Notification permission**, **Unrestricted battery list**, and **Force-stopped: No**.
   - For time-sensitive apps using normal-priority notifications (such as email), open that app’s **Battery settings** to relax Android battery restrictions and optionally lock it in Recents.
   - Case example: app-specific push channel policies can also affect delivery; see [FAQ: Why Muse (`com.facebook.aura`) background notifications fail on Xiaomi / HyperOS](https://github.com/qhsailing/vigil/discussions/46).

### Step 5: Honest boundary between unrooted and rooted setups

- **Unrooted devices**: HyperOS CN builds enforce internal GMS sleep-freeze policies (such as `mGmsLimitEnabled` in `greezer`) during screen-off deep idle even when Play services is exempt from Android battery optimization. Vigil stays strictly read-only with zero background services — it surfaces every user-configurable setting in one place, helps rule out shortened Deep Doze or proxy drops, and provides on-demand Quick Settings visibility and reconnects, but without root no regular app or ADB command can permanently disable HyperOS’s system `greezer` scheduler or override PowerKeeper-managed Deep Doze constants.
- **Rooted devices**: users who want lower-level overrides can pair system modules on a rooted device and use Vigil’s 24-hour disconnect and freeze metrics to measure the actual before-and-after impact.
