# HyperOS 后台冻结与推送延迟排查指南 / Push Freeze & Delay Troubleshooting

当你在 HyperOS 设备上遇到息屏后通知延迟、Vigil「运行环境」提示 **Google Play 服务后台冻结（greezer）** 或 **系统深度休眠缩短至 1 分钟以内（约 50 秒～1 分钟）** 时，可按以下五步逐项排查。

> Looking for English? Jump to [English Guide](#english-guide). · [返回快速上手](../README.zh-CN.md#首次安装与快速上手) · [常见问题](../README.zh-CN.md#常见问题与排查) · [README Quick Start](../README.md#quick-start) · [FAQ](../README.md#faq-and-troubleshooting)

---

## 第一步：先看顶部「近 24 小时统计」，区分正常待机冻结与真实断连

看到 `greezer` 后台冻结记录**并不自动代表推送失效**。先对照连接页顶部的 **「近 24 小时统计」** 面板：

- **断连次数很少、推送最长延迟较短**：说明即使息屏期间偶发短暂 `FZ -> THAW` 冻结，FCM 长连接仍能在心跳周期内正常维持或快速恢复，通常无需过度处理。
- **频繁断连（如反复出现「连接心跳超时无响应」或「网络或服务器关闭了连接」）、推送最长延迟达到数十分钟**，且下方「Play 服务后台保活与冻结」显示近 24 小时多次较长冻结或标注 **「冻结时暂停网络」**（表示 `greezer` 冻结日志中观测到了 `NET_SOCKET` / `NET_CHAIN` 网络冻结标记，最长时长来自可配对的 `FZ -> THAW` 记录；若部分 ROM 日志未带时间戳，则会回退统计未注明时间的冻结条目）：请继续按第二至第四步排查。

---

## 第二步：核对 Google Play 服务电池设置（区分 HyperOS 4 与旧版差异）

1. **Android 电池优化豁免（Doze 白名单）**：先确认 Vigil「运行环境」中没有报红「Google Play 服务未豁免系统电池优化」。多数机型默认已豁免；若报红，请按提示开启豁免。
2. **关于 HyperOS 省电策略「无限制」开关**：
   - **部分国行 HyperOS 4 等固件**：Google Play 服务属于特权系统组件，系统在「电量详情」页**通常不显示「省电策略 / 无限制」开关**，且默认不会将 `com.google.android.gms` 写入底层的防冻结名单（`MILLET_NO_RESTRICT_APP`）。因此看不到该按钮属正常系统表现，无需在系统电量页反复寻找；如需防冻结，请直接在 Vigil 首页「Play 服务后台保活与冻结」或「设置 → Play 服务防冻结（省电无限制名单）」通过 Shizuku 一次性写入底层名单。
   - **部分旧版 MIUI / 国际版 ROM**：如果点进 Play 服务电池设置后系统确实提供了「省电策略」选项，可顺手确认设为 **「无限制」**。

---

## 第三步：排查「系统深度休眠缩短至 1 分钟以内」的三大来源与 ADB 恢复方法

原生 Android 通常在息屏静止约 **30～64 分钟** 后才进入深度休眠（Deep Doze）；部分 HyperOS 机型会将进入延迟压缩到 **1 分钟以内**（常见如 `inactive_to=15s` + `sensing_to=15s` + `locating_to=5s` + `idle_after_inactive_to=15s`，合计约 50 秒；不同机型或系统版本下 Vigil 卡片也可能显示为约 1 分钟）。

- **实际影响（区分 Doze 与 HyperOS 冻结）**：在 Android 深度休眠层，只要目标应用本身未被 HyperOS `greezer` 冻结，**高优先级 FCM**（多数即时通讯消息）仍可穿透唤醒设备；但**普通优先级 FCM**（如部分邮件、资讯类推送）可能被系统与 Play 服务调度层延后并合并到维护窗口投递（开启单应用电池豁免不会改变 FCM 消息优先级）。独立于 Doze 之外，HyperOS 自身的 `greezer` 后台冻结与夜间 **睡眠模式**（`PhoneSleepModeController`，夜间息屏静止约 30 分钟后触发 `sleep entry`，视机型而定，绕过无限制名单强制冻结包括 Play 服务在内的后台进程，退出睡眠时自动解冻恢复）也会影响息屏收信。
- **三大常见来源（按序检查）**：
  1. **系统省电模式 / 夜间睡眠模式**：确认是否开启了省电模式、超级省电或「睡眠模式 / 智能作息」自动省电规则（若仅在深夜睡觉时段连续断连数小时、早上恢复正常，通常由睡眠模式引起，可按需在系统电池设置中开关）。
  2. **HyperOS「电量与性能」（PowerKeeper）固件与云控策略**：系统级默认调度，系统设置中无独立开关。
  3. **第三方省电工具或历史脚本残留**：曾安装过的省电优化工具或 ADB 脚本可能写入了自定义的全局 `device_idle_constants`。

**可回滚的 ADB 自查与恢复命令**（连接电脑开启 USB 调试后执行，命令已将管道放在手机端以兼容 macOS / Linux / Windows，查完即可关闭调试）：

```sh
# 1. 检查是否存在自定义 Global 覆盖（系统未覆写时通常返回 null）
#    若返回非 null，请先复制保存原值以便需要时回滚
adb shell settings get global device_idle_constants

# 2. 查看当前实际生效的 Deep Doze 计时参数（锚定精确键名，排除 motion_inactive_to 等其他项）
adb shell "dumpsys deviceidle | grep -E '^[[:space:]]*(inactive_to|sensing_to|locating_to|idle_after_inactive_to)='"

# 3. 仅当第 1 步返回非 null 且确认是你自己或旧版省电脚本写入的覆盖时，删除该覆盖并重跑第 2 步复核
adb shell settings delete global device_idle_constants

# 如需回滚到第 1 步记录的原值：
# adb shell settings put global device_idle_constants '<原值>'
```

> **能力说明**：第 1 步返回 `null` 仅表示不存在全局 `settings` 覆盖，当前生效参数可能来自 ROM 固件、PowerKeeper 或系统默认配置；免 Root 设备下没有通用、持久的系统开关，即便临时覆写，在重启或策略同步后仍可能由系统接管。

---

## 第四步：为代理应用开启「无限制」，为目标应用核对「自启动与通知」

在 HyperOS 4 上，Play 服务自身由系统底层托管，用户侧最立竿见影的配置项集中在**代理 / VPN 应用**与**具体需要收信的目标应用**：

1. **网络与代理 / VPN 后台设置与分流**：
   - 若使用代理 / VPN 连接 Google 推送服务器，建议在 Vigil **「应用 → 选择关注应用」**（保持默认的 **「全部」** 筛选）将代理应用加入关注以便核查状态，再进入系统设置开启 **自启动** 与 **省电无限制** 以减少息屏后台限制，并按需开启 **后台任务锁定** 防止一键清理最近任务时误关代理。
   - 确认代理规则对 `mtalk.google.com` 及 `alt1-mtalk.google.com`～`alt8-mtalk.google.com`（常用 TCP 端口 `5228`、`5229`、`5230`、`443`）**未被误分流至 `DIRECT`（直连）**，且走稳定线路，避免频繁切换出口节点或过短的 NAT / 空闲连接超时。
   - 若仅在特定 Wi-Fi 或移动网络下断连，可先切换网络并在 Vigil 连接页观察「主要断连原因」是否从超时/重置恢复正常。
2. **目标关注应用的独立设置**：
   - 在 Vigil「应用」页将需要及时收信的应用加入关注，逐项核对 **自启动已开启**、**通知权限已授予**，且 **运行状态：正常（未被强行停止）**。
   - **关于「省电无限制」与 HyperOS `greezer` 冻结拦截（重要）**：在 HyperOS 上，将省电策略设为「无限制」会同时写入 `MILLET_NO_RESTRICT_APP`（小米后台冻结白名单）与 Android Doze 白名单。
     - **HyperOS 4 冻结行为（`Greezer Denial`）**：在部分 HyperOS 4 固件上，当目标应用处于默认「智能省电（`miuiAuto`）」且**进程仍存活在后台并被 `greezer` 冻结**时，即便 GMS 发出的是带 `high-prio FCM` 临时豁免的高优先级广播，系统 `BroadcastQueue` 也可能**不会解冻进程**，而是直接以 `reason: Greezer Denial` 跳过投递并导致消息丢失（Play 服务日志显示 `No response to broadcast`；带通知监听服务等常驻进程的应用几乎持续处于「存活且被冻结」状态，普通通讯/社交应用在切后台被缓存并冻结期间同样可能触发）。将应用设为 **「无限制」** 可让其留在 `MILLET_NO_RESTRICT_APP` 免遭 `greezer` 冻结。
     - **取舍与建议**：把所有日常应用都设为「无限制」会增加待机耗电并在应用出现后台异常循环时绕过系统冻结保护，因此 Vigil 将省电项保持中性、不自动标红。推荐按需为三类应用开启 **「省电无限制」**：① **代理 / VPN 应用**；② **不含 FCM、需自行保持后台连接或定时轮询的应用**；③ **纯依赖 FCM 且需要息屏即时送达的关键通讯、社交或通知监听类应用**。走 **Android 系统同步**且带系统白名单的应用（如 **Gmail**、**Google 日历**）、接入**小米推送（MiPush）**的国内应用及非紧急应用通常无需开启。**后台任务锁定** 则按需用于防止「一键清理」误杀的代理或非 FCM 常驻应用。
     - **两个必须注意的操作细节与只读实证提示**：① 将**当前已被冻结**的应用改为「无限制」时，系统不会主动解冻旧进程，**修改后必须打开一次该应用再退后台**触发解冻才能生效；② 修改任意应用的省电策略后，PowerKeeper 可能会重置 `MILLET_NO_RESTRICT_APP` 并把 `com.google.android.gms` 移出名单，改完后回 Vigil 看一眼提醒（Shizuku 运行时可在返回提示条或首页 **「运行环境」** 直接确认补回，未运行时则前往 **「设置 → Play 服务防冻结」** 临时启动一次 Shizuku 一键补回）。已授予诊断权限且 Play 服务可用时，打开 Vigil 应用详情页会在未设无限制且近期出现 FCM 广播未响应（同时标注是否处于冻结态），或「已在无限制名单但旧进程仍冻结」时展示只读实证提示，默认省电且无未响应记录的应用不会误弹卡片。
   - 补充说明：个别应用自身的后台推送通道或服务端策略也会影响送达，可参考社区案例讨论 [Discussion #46](https://github.com/qhsailing/vigil/discussions/46)。

---

## 第五步：免 Root 与已 Root 方案的客观能力边界

- **免 Root 设备**：部分国行 HyperOS 固件在底层内置了针对 GMS 的息屏限制策略（不同固件版本的具体限制路径可能存在差异），即便 Play 服务已豁免 Android 电池优化，息屏后仍可能被 `greezer` 周期性冻结。Vigil 坚持**默认严格只读、零后台常驻**；在 HyperOS 设备上可无需额外诊断授权查看 `MILLET_NO_RESTRICT_APP` 状态，未在名单时连接页「运行环境」、底栏「设置」小红点以及实时快捷设置磁贴副标题（`Play 服务未防冻结`）均会提示——Shizuku 正在运行时可在连接页「运行环境」（或电池设置返回提示条）直接确认补回，已装 Shizuku 未启动时可在首页直接点「启动 Shizuku 补回」一步拉起 Shizuku，未装 Shizuku 时则直达 **「设置 → Play 服务防冻结（省电无限制名单）」**（同时提供 **「通过电脑 ADB 补回」** 安全追加单行命令，无需安装 Shizuku），完成后即可立即关闭 Shizuku 与开发者选项。在部分 HyperOS 版本上，由于 PowerKeeper 内部配置表在共享 UID 下不包含 `com.google.android.gms`，**安装或卸载任意应用（包括默认智能省电应用）、修改任意应用省电策略，以及部分重启或系统更新**都会触发 PowerKeeper 重建 `MILLET_NO_RESTRICT_APP` 并将 Play 服务移出（常规覆盖更新已装应用且 UID 不变时一般不受影响）；届时临时重新启动一次 Shizuku 或执行一次电脑 ADB 补回命令后再关闭调试即可。对于固件托管的深度休眠阈值，免 Root 下仍无通用持久化系统开关。
- **已 Root 设备**：如果完成上述配置后仍受困于底层冻结或激进休眠，可在已 Root 设备上按需配合系统级模块做底层调整，再用 Vigil 的「近 24 小时统计」与近 24 小时冻结次数客观对照调整前后的实际效果。
- **导出脱敏日志辅助排查**：若完成以上步骤仍收不到通知，请先在 **「应用」** 页将异常应用与 VPN/代理工具都加入关注列表，然后进入 **「设置 → 问题排查 → 导出日志」**（或 **「设置 → 关于 → 导出日志」**）生成脱敏文本并分享 `.txt` 文件、一键保存到系统 **下载（Download）** 目录或复制全文，其中会汇总 FCM 24 小时断连错误码与心跳、VPN 路由覆盖、账号单项同步、匿名通知渠道状态及 HyperOS 冻结状态，并自动剔除设备 ID、邮箱、通知正文、渠道名称、Wi-Fi 名称、MAC 与公网 IP。

---

## English Guide

Use this five-step checklist when notifications are delayed after screen-off on HyperOS, or when Vigil’s **Environment** card reports **Google Play services background freezes (`greezer`)** or a **shortened Deep Doze threshold (under 1 minute, around 50s–1m)**.

### Step 1: Check “Last 24 hours” first to separate normal idle freezes from real disconnects

Seeing `greezer` freeze events does **not** automatically mean push delivery is broken. Start with the **Last 24 hours** panel at the top of the **Connection** tab:

- **Few disconnects and short max push delay**: occasional brief `FZ -> THAW` freezes during screen-off idle rarely disrupt FCM delivery; no aggressive changes are needed.
- **Frequent disconnects (e.g., repeated heartbeat timeouts or connection closed) and long max push delays**, paired with multiple long freezes in 24h or a **network suspended** tag (`NET_SOCKET` / `NET_CHAIN` markers observed in `greezer` freeze logs; longest duration comes from paired `FZ -> THAW` events, and if a ROM omits timestamps the parser falls back to counting untimestamped dump entries): work through Steps 2–4 below.

### Step 2: Check Google Play services battery status (HyperOS 4 vs older builds)

1. **Android battery optimization exemption (Doze whitelist)**: confirm Vigil’s **Environment** card does not show a red warning for Play services battery exemption. Most ROMs exempt it by default; if flagged, follow the prompt to exempt it.
2. **About the HyperOS “Unrestricted” battery toggle**:
   - **Some HyperOS 4 CN builds**: Google Play services is managed as a privileged system core package, so system settings **typically omit its Unrestricted battery toggle** while leaving `com.google.android.gms` out of the underlying `MILLET_NO_RESTRICT_APP` freezer whitelist by default. Not seeing an Unrestricted button on its battery screen is expected; instead, use Vigil’s unified **Play services background keep-alive** row or **Settings → Play services unrestricted list** to append it once via Shizuku.
   - **Older MIUI / Global builds**: if your ROM does expose a battery policy switch on Play services’ battery screen, confirm it is set to **Unrestricted**.

### Step 3: Diagnose “Deep sleep shortened under 1 minute” and check reversible ADB reset

Stock Android typically enters Deep Doze after **30–64 minutes** of stationary screen-off time. Some HyperOS builds shorten this delay to **under 1 minute** (commonly ~50 seconds such as `inactive_to=15s` + `sensing_to=15s` + `locating_to=5s` + `idle_after_inactive_to=15s`; Vigil may also show ~1m depending on the ROM build).

- **Impact (Doze vs HyperOS freezing)**: At the Android Deep Doze layer, **high-priority FCM** (most instant messaging alerts) can still wake the device provided the target app process is not blocked by HyperOS `greezer` freezing, while **normal-priority FCM** (such as some email or non-urgent alerts) may be deferred and batched into maintenance windows (per-app battery exemption does not change FCM priority). Separately from Doze, HyperOS’s `greezer` freezer and bedtime **Sleep mode** (`PhoneSleepModeController`, which enters `sleep entry` after ~30 minutes of overnight stationary screen-off idle, varies by build, temporarily freezing background processes including Play services and unrestricted apps until automatic thaw on exit) also affect screen-off delivery.
- **Three common sources (check in order)**:
  1. **Battery Saver / Sleep mode**: confirm Battery Saver, Ultra Battery Saver, or bedtime Sleep mode is not active (multi-hour overnight disconnects that recover cleanly in the morning are typically caused by bedtime Sleep mode and can be toggled in system battery settings as needed).
  2. **HyperOS PowerKeeper firmware / dynamic policy**: OEM-managed scheduling with no Settings toggle.
  3. **Leftover third-party optimizer overrides**: prior battery-tuning apps or scripts may have written custom `device_idle_constants`.

**Reversible ADB inspection & reset** (enable USB debugging only while running, then turn it off; piping runs on-device so commands work across macOS, Linux, and Windows):

```sh
# 1. Check for any custom Global override (normally returns null on stock configs)
#    If non-null, save the output first so you can roll back if needed
adb shell settings get global device_idle_constants

# 2. Inspect active Deep Doze timing constants (anchored to exact keys so motion_inactive_to etc. are excluded)
adb shell "dumpsys deviceidle | grep -E '^[[:space:]]*(inactive_to|sensing_to|locating_to|idle_after_inactive_to)='"

# 3. Only if Step 1 is non-null AND you confirm it is a custom override you or a prior script wrote,
#    delete the override and re-run Step 2 to verify the effective timings
adb shell settings delete global device_idle_constants

# To roll back to the value saved in Step 1:
# adb shell settings put global device_idle_constants '<original>'
```

> **Limits**: Returning `null` in Step 1 only rules out a Global Settings override — effective timings can still come from ROM firmware, PowerKeeper, or device defaults. Unrooted devices have no general, persistent system toggle to override firmware-managed Deep Doze constants across reboots.

### Step 4: Keep your VPN / proxy unrestricted and verify Autostart & notifications on target apps

On HyperOS 4, Play services itself is system-managed, so the highest-impact user controls are on your **VPN / proxy app** and your **target notification apps**:

1. **Network & VPN / proxy background settings and routing**:
   - If you rely on a VPN or proxy app to reach Google push servers, add it in Vigil **Apps → Choose apps** (keeping the default **All** filter) to inspect its status, enable **Autostart** and **Unrestricted** battery policy in system settings to reduce screen-off restrictions, and optionally enable **Recents lock** so “Clear all” does not close it.
   - Confirm `mtalk.google.com` and `alt1-mtalk.google.com`–`alt8-mtalk.google.com` (TCP ports `5228`, `5229`, `5230`, `443`) are **not accidentally matched to `DIRECT`** on networks that cannot reach Google directly, and keep them on a stable route without aggressive NAT idle timeouts or frequent exit-node switching.
   - Compare Wi-Fi vs mobile data and watch whether **Main disconnect reason** in Vigil changes.
2. **Per-app checks in Vigil**:
   - Add affected apps to **Watched apps** in the **Apps** tab and verify **Autostart**, **Notification permission**, and **Force-stopped: No**.
   - **About Unrestricted battery & HyperOS `greezer` drops (important)**: On HyperOS, setting an app’s battery policy to **Unrestricted** adds it to both `MILLET_NO_RESTRICT_APP` (HyperOS’s freezer whitelist) and the Android Doze whitelist.
     - **Observed HyperOS 4 behavior (`Greezer Denial`)**: On some HyperOS 4 builds, when an app uses default Smart battery optimization (`miuiAuto`) and its **still-living background process is frozen by `greezer`**, the system `BroadcastQueue` may **skip even `high-prio FCM` broadcasts** with `reason: Greezer Denial` instead of thawing the process, silently dropping the message (logged by Play services as `No response to broadcast`). Apps that stay resident in memory (for example via a Notification Listener or bound service) remain trapped in this alive-and-frozen state almost continuously, and regular messaging or social apps hit the same drop whenever cached and frozen. Setting the app to **Unrestricted** keeps it in `MILLET_NO_RESTRICT_APP` so `greezer` does not freeze it.
     - **Trade-off & recommendation**: Setting *all* everyday apps Unrestricted increases idle drain and bypasses system freeze protection against runaway CPU loops, so Vigil keeps these rows neutral rather than red. Enable **Unrestricted** selectively for: (1) **VPN / proxy apps**, (2) **non-FCM apps that keep their own background connection or polling**, and (3) **pure-FCM critical messaging, social, or notification-listener apps** that must receive real-time alerts without `greezer` drops. Apps using **Android system sync** with OEM allowlisting (such as **Gmail** and **Google Calendar**), domestic **MiPush** apps, and non-urgent apps usually don’t need it. Reserve **Recents lock** for VPN / proxy or non-FCM apps that must survive “Clear all”.
     - **Two practical caveats & read-only detail-sheet hints**: (1) Changing an **already-frozen** app to **Unrestricted** does not thaw its existing process automatically — **open the app once** and return it to the background so the change takes effect; (2) changing any app’s battery policy in system settings may cause PowerKeeper to reset `MILLET_NO_RESTRICT_APP` and drop `com.google.android.gms`, so re-check Vigil afterward (when Shizuku is running, you can confirm adding Play services back directly from the reset alert or **Environment**; otherwise open **Settings → Play services unrestricted list** and briefly start Shizuku). With diagnostic access granted and Play services enabled, opening an app’s detail sheet in Vigil shows read-only runtime hints when an unlisted app recently logged an unacknowledged FCM broadcast (noting whether it is also currently frozen) or when an unrestricted app’s existing process is still frozen, while keeping default apps without unacknowledged broadcasts clean.
   - Note: app-specific push channel or server policies can also affect delivery; see community discussion [Discussion #46](https://github.com/qhsailing/vigil/discussions/46).

### Step 5: Limits between unrooted and rooted setups

- **Unrooted devices**: Some HyperOS CN firmware builds enforce internal GMS sleep-freeze policies during screen-off idle even when Play services is exempt from Android battery optimization. Vigil stays strictly read-only by default with zero background services: on HyperOS devices it checks `MILLET_NO_RESTRICT_APP` with no extra diagnostic grant, surfaces an alert in **Environment**, a red dot on the **Settings** tab, and a `Play services unlisted` subtitle on live Quick Settings tile verdicts whenever Play services is not listed, and lets you confirm adding only `com.google.android.gms` once via Shizuku directly from **Environment** (or the post-battery reset alert) when Shizuku is running, tap **Start Shizuku to add** right from **Environment** when Shizuku is installed but stopped, or open **Settings → Play services unrestricted list** (which also provides a safe single-line **Add via ADB** command requiring no Shizuku) — then stop Shizuku and turn off Developer options immediately. On some HyperOS builds, because PowerKeeper’s internal table does not persist `com.google.android.gms` under its shared UID, **installing or uninstalling any app (even default-optimized ones), changing any app’s battery policy, or some reboots/OS updates** triggers PowerKeeper to rebuild `MILLET_NO_RESTRICT_APP` and drop Play services (routine updates of already-installed apps whose UID stays unchanged normally keep it listed) — if that happens, briefly start Shizuku again (or run the ADB command from **Settings**), add Play services back, and turn debugging off afterward. Firmware-managed Deep Doze constants still have no general persistent non-root switch.
- **Rooted devices**: users who want lower-level overrides can pair system modules on a rooted device and use Vigil’s 24-hour disconnect and freeze metrics to measure the actual before-and-after impact.
- **Export redacted logs for troubleshooting**: If notifications still fail after the steps above, watch both the affected apps and your VPN/proxy client in the **Apps** tab, then tap **Settings → Troubleshooting → Export logs** (or **Settings → About → Export logs**) to share, save to **Downloads**, or copy a `.txt` log summarizing FCM 24h disconnect error codes and heartbeat, VPN UID routing, account sync, anonymized notification channel states, and HyperOS freeze state with device IDs, emails, notification text, channel names, Wi-Fi names, MACs, and public IPs stripped locally.
