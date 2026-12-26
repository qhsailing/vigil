# 匿名使用统计说明 / Anonymous Usage Analytics

Vigil 的官方签名发布版内置了零第三方 SDK、严格仅限前台运行的匿名使用统计（经 HTTPS 发送至项目配置的 PostHog 端点或发布版边缘转发服务），用于了解不同 HyperOS 版本的兼容表现、一次性诊断授权转化瓶颈以及用户最常关注的推送应用分布，从而更有针对性地改进功能与适配规则。

> Looking for English? Jump to [English](#english). · [返回中文主文档](../README.zh-CN.md#隐私与运行边界) / [README Privacy & Boundaries](../README.md#privacy-and-boundaries)

## 原则与运行边界

- **零第三方 SDK、严格仅限前台**：完全基于原生 Java `HttpURLConnection` 实现，不引入任何商业或闭源分析 SDK，不新增权限、后台服务、定时任务（WorkManager / JobScheduler）或唤醒锁。离开前台立即取消待发定时器并中止尚未写出或进行中的请求，绝不在后台启动新的统计请求；所有事件仅在内存队列短时聚合（单事件最多尝试 2 次、存活上限 10 分钟、附带幂等去重 `uuid`），连接超时与读取超时各 4.5 秒，失败静默跳过。
- **官方发布版默认启用、源码自编译零上报**：官方签名发布版默认启用匿名使用统计且不额外增加设置开关；Debug 构建及未配置环境变量的源码自编译 Release 构建自动降级为 No-op，不会发起任何统计网络请求，也不会生成本地随机安装 UUID 或写入授权观察状态。构建期与运行期均强制校验仅接受 PostHog 公开项目写入令牌（`phc_...`），拒绝私有密钥。
- **传输层脱敏与诚实边界**：请求显式覆写极简 `User-Agent: Vigil/<version>`（避免在 HTTP 头中泄露机型或编译号，守护单应用信号的跨队列隔离），禁止 HTTP 重定向，并在每条事件载荷中强制写入 `"$process_person_profile": false` 与 `"$ip": "0.0.0.0"`。由于标准 HTTPS 请求在传输层天然可见来源连接 IP 与服务端接收时间，且 PostHog 的 **Discard client IP data** 设置作用于事件存储阶段（处理阶段服务端仍可能可见请求 IP），官方维护的 PostHog 项目应启用该选项并强烈推荐配合下方 Cloudflare Worker 边缘反代在请求到达上游前剥离来源 IP。

## 载荷中绝不包含的内容

- 任何硬件或系统持久化设备标识（Android ID / SSAID、IMEI、序列号、MAC 地址、广告 ID）
- 应用搜索原始输入、剪贴板内容或 `dumpsys` 原始日志文本
- 事件载荷中的客户端 IP（客户端强制覆写 `$ip: "0.0.0.0"`；传输层 IP 剥离依赖边缘反代，PostHog 侧的 Discard client IP data 仅作用于事件存储阶段）
- HTTP `User-Agent` 请求头或 `watched_app_signal` 单应用兼容信号中的设备型号、完整 ROM 编译号与地区代号
- 与本地随机安装 UUID 绑定的**完整关注应用列表**（常规队列所有事件均在序列化边界禁止携带应用包名及等价别名字段）

## 双队列隔离与错峰发送机制

客户端在内存与网络发送层严格维护两条互不交叉的队列，且**单次刷新只发常规批次或单条应用信号中的一种，绝不连续紧贴混发**：

1. **常规匿名事件队列（17 类事件，内存队列上限 32 条）**：仅关联本应用沙盒内的随机 UUIDv4（随卸载或清除应用数据销毁），附带设备型号、完整 ROM 编译号与固件地区代号（工程 `eng.*` 编译号折叠为 `eng`；上述字段组合会与随机安装 UUID 一起构成假名化设备画像，但不含任何硬件标识），并在序列化边界硬性禁止携带任何应用包名字段，单次合并 POST 发送。用于观察版本升级率、留存、机型与 ROM 兼容性、授权漏斗、更新安装各阶段结果与核心交互使用情况。
2. **单应用兼容信号队列（`watched_app_signal`）**：当用户新勾选关注某个应用，或每 24 小时低频抽样（基于单调+墙钟防回拨判断，在首次实际发送成功后才记账，随机打乱顺序、单次最多抽样 8 个已关注应用）时，每个关注应用拆分为独立事件：
   - **不附带安装 UUID**：每条使用全新的一次性随机 UUIDv4；
   - **日期级粗化时间**：`timestamp` 截断为 UTC 当日零点（`YYYY-MM-DDT00:00:00Z`），不携带秒级时间；
   - **严格字段白名单隔离**：在清洗与 JSON 序列化边界均强制执行单应用允许字段白名单，仅允许最小化的 `$lib`、`rom_family` 与单应用诊断字段，绝不附带 `device_model`、`rom_version`、`rom_region`、`android_api`、`locale`、`theme_mode`、`app_version_code`、`channel`、`$lib_version`、`install_id` 或其他任何字段别名；
   - **双向错峰单条发送**：单次前台发送最多仅发 1 条单元素请求，且在常规批次与单条请求之间（双向：常规后延后单条、单条后同样延后常规，并在双方就绪时公平轮转避免饥饿）以及相邻单条请求之间，均于实际发送入口强制插入 5~12 秒随机前台间隔（离开前台立即取消）。
   - 该机制可避免在分析平台中直接按用户聚合出完整应用列表；同时如实说明，若未部署剥离 IP 的边缘反代，传输层仍存在网络源 IP 与服务端到达时刻等固有网络元数据。

## 事件与字段清单

### 1. 常规匿名事件（公共字段）

所有常规事件自动附带：`$process_person_profile: false`、`$ip: "0.0.0.0"`、`$lib: "vigil-android"`、`$lib_version`、`app_version_code`、`channel`（`stable` / `prerelease` / `preview` / `debug`）、`android_api`、`rom_family`（`hyperos_1`..`9` / `hyperos_other` / `miui` / `other`）、`device_model`（清洗并截断至 64 字符的 `Build.MODEL`）、`rom_version`（完整 ROM 编译号，包含 `eng.*` 的工程构建折叠为 `eng`）、`rom_region`（HyperOS / MIUI 固件地区代号，仅解析 7 字母固件码与 `ro.miui.build.region` 白名单，不读取用户自选国家 `ro.miui.region`，取值为 `cn` / `mi` / `eu` / `in` / `tw` / `ru` / `id` / `tr` / `jp` / `kr` / `lm` / `mx` / `cl` / `za` / `th` / `ph` / `hk` / `sg` / `my` / `vn` / `dev` / `unknown`，非小米机型固定为 `na`），外层带稳定幂等 `uuid`。

| 事件名 | 触发时机与去重策略 | 专属脱敏字段 |
| --- | --- | --- |
| `app_open` | 前台会话启动或后台超 30 分钟切回（每会话最多 1 次；快捷方式/磁贴显式唤起补记 1 次） | `entry`, `locale`, `theme_mode`, `dark_active`, `grant_ready`, `gms_available`, `tile_added` |
| `grant_flow_start` | 点击「通过 Shizuku 授权」或「通过电脑 ADB 授权」 | `method`, `trigger`, `shizuku_state`, `restricted_fix_only` |
| `grant_flow_result` | 授权闭环结果（Shizuku 成功/失败/取消/拒绝、ADB 复制/分享、外部 ADB 首次就绪跃迁） | `method`, `outcome` |
| `grant_degraded` | 状态跃迁检测：已就绪权限被系统回退，或首次出现侧载「受限设置」拦截告警 | `degrade_kind`, `has_dump`, `has_usage_perm`, `usage_appop_allowed`, `restricted_settings_denied` |
| `diagnostic_snapshot` | 每前台会话最多 1 次（诊断结果收敛后或 8 秒兜底；若兜底触发时已关注应用尚未扫全，则 `watched_attention_bucket` 记为 `unknown`） | `grant_ready`, `fcm_status`, `network_state`, `gms_available`, `auto_sync`, `gms_doze_exempt`, `gms_unrestricted_state`, `env_badge`, `drops_24h_bucket`, `max_delay_24h_bucket`, `dominant_disconnect_reason`, `disconnect_guidance`, `freezes_24h_bucket`, `freeze_net_suspended`, `deep_doze_state`, `watched_apps_bucket`, `watched_attention_bucket` |
| `disconnect_guidance_view` | 连接页真实处于可见视口且展示 24 小时断连排查提示时（同会话同一种提示仅记录 1 次） | `guidance_kind`, `drops_24h_bucket`, `max_delay_24h_bucket`, `fcm_status` |
| `gms_unrestricted_action` | HyperOS Play 服务一次性加入防冻结名单流程结果 | `stage` (`precheck`/`consent`/`execute`/`adb`), `outcome` |
| `tab_view` | 切换底部导航或页面跳转（同会话停留在同一 Tab 不重复记录） | `tab`, `source`（含 `initial` / `bottom_nav` / `watched_summary` / `env_shortcut` / `connection_hero_grant_hint` / `post_battery_gms_alert` 等） |
| `app_filter_action` | 应用页「仅看待检查」/范围切换，以及选择关注应用页的筛选 Chip、800ms 防抖搜索（**绝不含搜索原始输入**）与清除搜索 | `surface`, `action`, `scope`, `attention_only`, `picker_mode`, `has_query`, `query_len_bucket`, `query_has_dot`, `result_bucket` |
| `app_unwatch` | 在应用详情或选择关注应用页实际取消关注应用（**绝不含包名**） | `surface`, `declares_fcm`, `needs_attention`, `was_preexisting_watch`, `remaining_watched_bucket` |
| `tile_action` | 添加、移除或点击快捷设置磁贴（兼容 API 33 `onClick` 与 API 34+ `setActivityLaunchForClick`） | `action`, `tile_fcm_state`, `keyguard_locked` |
| `reconnect_click` | 点击「尝试重连」或通过磁贴触发重连（只读检测是否命中 60s 限频） | `source`, `fcm_status_before`, `network_online`, `rate_limited` |
| `settings_shortcut_click` | 点击连接页、运行环境、应用详情、电池设置返回提示或关于页的直达按钮（**绝不含包名**） | `target`（含系统设置入口、`thaw_open_app`、`force_stopped_open_app`、`diagnostic_access_card`、`gms_unrestricted_card`、`gms_unrestricted_start_shizuku`、`gms_unrestricted_quick_add` 等）, `surface`（含 `connection_hero` / `environment` / `app_detail` / `post_battery_snackbar` / `about` 等）, `is_watched`, `declares_fcm` |
| `about_action` | 关于页工具、导出日志、外链与弹窗交互（**绝不含剪贴板文本、日志正文、本地文件名或包名**；`succeeded` 对 `export_log` 表示日志已生成、对 `export_log_save` 表示已写入系统下载目录、对 `export_log_copy` 表示已写入剪贴板、对分享与外链表示系统面板或浏览器成功拉起；`grant_ready` 表示导出时是否已授诊断权限） | `action` (`copy_env` / `copy_version` / `export_log` / `export_log_share` / `export_log_save` / `export_log_copy` / `share_app` / `open_repo` / `open_releases` / `open_issues` / `open_docs` / `open_upstream` / `open_privacy` / `open_licenses`), `succeeded`, 可选 `surface` (`about` / `settings`), `grant_ready` |
| `update_check_result` | 前台自动或手动检查 GitHub Releases 更新完成 | `trigger`, `status`, `used_fallback`, `in_app_downloadable`, `target_version` |
| `update_install_start` | 点击应用内「下载并安装」或失败后重试 | `target_version`, `from_fallback`, `surface`, `auto_prompt`, `is_retry`, `can_install_packages` |
| `update_install_result` | 应用内更新下载、校验、未知来源安装权限往返与系统安装器交接各阶段结果（含中间节点 `permission_not_granted` / `installer_handoff`；`installer_handoff` 尝试零延迟前台发送但受退后台中止约束；`installer_returned` 表示从安装器返回且仍为原版本，含取消、安装失败或切回应用） | `stage` (`download`: `offline` / `download_failed` / `verify_failed` / `download_cancelled` / `download_aborted_stop`; `permission`: `permission_not_granted` / `permission_cancelled` / `permission_open_release` / `permission_settings_failed`; `reverify`: `verify_failed`; `installer`: `installer_launch_failed` / `installer_handoff` / `installer_returned`), `outcome`, `target_version`, `from_fallback`, `surface`, `auto_prompt`, `is_retry`, `permission_prompted` |

### 2. 单应用兼容信号

仅附带：`$process_person_profile: false`、`$ip: "0.0.0.0"`、`$lib: "vigil-android"`、`rom_family`（无安装 UUID、无 `device_model`/`rom_version`/`rom_region`/`$lib_version`/`channel`/`app_version_code`/`android_api`/`locale`/`theme_mode`，`timestamp` 粗化至 UTC 日期零点）。

| 事件名 | 触发时机与隔离方式 | 专属脱敏字段 |
| --- | --- | --- |
| `watched_app_signal` | 新增关注某应用（`watch_added`）或每 24 小时随机抽样最多 8 个已关注应用（`daily_sample`）；独立一次性随机 UUIDv4、单独单条请求错峰前台发送 | `trigger`, `package_name`, `declares_fcm`, `autostart`, `notifications`, `hyperos_unrestricted`, `doze_exempt`, `recents_locked`, `force_stopped`, `recent_unacked_fcm`, `currently_frozen` |

## 构建参数配置与可选边缘反代

仅 Release 构建会读取以下可选环境变量（在 GitHub Actions `release.yml` 中对应同名的 Repository Secrets）；未同时设置或为空时保持零上报（若仅设置其一或令牌非 `phc_` 前缀，构建直接失败防误配）：

| 环境变量 / Secret | 说明 |
| --- | --- |
| `VIGIL_POSTHOG_ENDPOINT` | 兼容 PostHog `/batch/` 协议的 HTTPS 端点（如 `https://eu.i.posthog.com/batch/` 或自有反代域名 `https://analytics.example.com/batch/`） |
| `VIGIL_POSTHOG_API_KEY` | PostHog 项目的公开写入 Project API Key（必须以 `phc_` 开头） |

### 推荐：Cloudflare Worker 边缘脱敏反向代理

建议在 PostHog 项目设置中开启 **Discard client IP data**，并通过自有域名部署如下 Cloudflare Worker，在改善直连可达性的同时于边缘层丢弃来源 IP 与地理头信息：

```javascript
export default {
  async fetch(request) {
    const url = new URL(request.url);
    if (request.method !== 'POST' || (url.pathname !== '/batch/' && url.pathname !== '/batch')) {
      return new Response('Not Found', { status: 404 });
    }
    const contentLength = Number(request.headers.get('content-length') || '0');
    if (contentLength > 65536) {
      return new Response('Payload Too Large', { status: 413 });
    }
    const body = await request.arrayBuffer();
    if (body.byteLength === 0 || body.byteLength > 65536) {
      return new Response('Invalid Payload', { status: 400 });
    }
    // Forward only Content-Type and minimal User-Agent; strip CF-Connecting-IP / X-Forwarded-For / geo headers.
    const upstreamHeaders = new Headers();
    upstreamHeaders.set('Content-Type', 'application/json; charset=utf-8');
    const ua = request.headers.get('User-Agent');
    if (ua && ua.startsWith('Vigil/')) {
      upstreamHeaders.set('User-Agent', ua.slice(0, 48));
    }
    const resp = await fetch('https://eu.i.posthog.com/batch/', {
      method: 'POST',
      headers: upstreamHeaders,
      body,
    });
    return new Response(null, { status: resp.ok ? 200 : resp.status });
  },
};
```

---

<a id="english"></a>

## English

Official signed releases of Vigil include zero-SDK, strictly foreground-only anonymous usage analytics (sent via HTTPS to the release's configured PostHog endpoint or edge proxy) to understand HyperOS compatibility across firmware generations, diagnose drop-offs in the one-time diagnostic grant flow, and prioritize compatibility work for popular watched apps.

### Principles and Boundaries

- **Zero third-party SDKs, strictly foreground-only**: Implemented purely with standard Java `HttpURLConnection`. Adds no commercial analytics libraries, no new permissions, and no foreground services, WorkManager/JobScheduler jobs, or wake locks. Leaving the foreground cancels pending timers and aborts active or not-yet-written requests without initiating background network traffic. Events stay in bounded in-memory queues (at most 2 send attempts, 10-minute max age, stable deduplication `uuid`), use 4.5s connect and 4.5s read timeouts, and drop silently on failure.
- **Enabled in official signed releases; no-op in Debug and source builds**: Official signed builds enable anonymous usage stats by default without an extra toggle in Settings. Debug builds and release builds compiled from source without analytics environment variables emit zero network requests and perform zero analytics preference writes (no sandbox UUID or grant-observer state). Both Gradle and runtime validation accept only public `phc_` PostHog project write tokens.
- **Wire-level scrubbing & transport honesty**: Requests override Android's default `Dalvik/... <Model> Build/...` `User-Agent` with `Vigil/<version>` (so HTTP headers never expose device model or build IDs across queues), disable redirects, and enforce `"$process_person_profile": false` and `"$ip": "0.0.0.0"` in every event payload. Because HTTPS transport still exposes source IP and arrival time at the network layer—and PostHog's **Discard client IP data** controls event storage while processing may still see request IP—the PostHog project should enable that setting and pair with the optional Cloudflare Worker edge proxy shown in the section above to strip client IP headers before upstream ingestion.

### Never Included in Payloads

- Hardware or persistent system identifiers (Android ID / SSAID, IMEI, serial number, MAC address, advertising ID)
- Raw app search input text, clipboard contents, or raw `dumpsys` output
- Client IP inside payloads (`$ip` is forced to `0.0.0.0`; network-level IP stripping relies on an edge proxy, as PostHog's Discard client IP data applies to event storage)
- Device model, full ROM build, or ROM region inside HTTP `User-Agent` headers or unlinked `watched_app_signal` events
- Full watched-app lists bound to your installation UUID (regular events are blocked at the serializer boundary from carrying any package-name keys)

### Dual-Queue Isolation and Staggered Dispatch

Each foreground flush sends either one regular batch **or** one single-app signal — never both back-to-back:

1. **Regular anonymous events (17 types, bounded to 32 in-memory events)**: Tied only to a random sandbox UUIDv4 (destroyed on uninstall or app data clear), carrying sanitized device model, full ROM build (`eng.*` folded to `eng`), and firmware ROM region code (parsed only from 7-letter Xiaomi firmware codes and `ro.miui.build.region`, never user-selected `ro.miui.region`; together with the sandbox UUID these fields form a pseudonymous device profile without hardware identifiers) while blocked at the serializer boundary from carrying any package-name keys or aliases. Batched in one foreground POST.
2. **Single-app compatibility signals (`watched_app_signal`)**: Queued when watching an app (`watch_added`) or at most once per 24 hours (recorded only after a sample actually delivers, with monotonic anti-rollback protection) for a shuffled sample of up to 8 watched apps (`daily_sample`). Each app is sent in its **own single-event foreground POST** with a **fresh one-time random UUIDv4**, a **UTC day-level timestamp** (`YYYY-MM-DDT00:00:00Z`), a **strict property allowlist** enforced at both sanitization and serialization (permitting only `$lib`, `rom_family`, and per-app diagnostic fields while blocking `install_id`, `device_model`, `rom_version`, `rom_region`, `$lib_version`, `channel`, `app_version_code`, `android_api`, `locale`, `theme_mode`, and any aliases), and a **bidirectional 5–12 second randomized foreground stagger** (with fair alternation when both queues are ready) enforced in both directions relative to regular batches and adjacent single-app dispatches.

### Event Catalog

- **Regular events** (`$lib`, `$lib_version`, `app_version_code`, `channel`, `android_api`, `rom_family`, `device_model`, `rom_version`, `rom_region`):
  - `app_open`, `grant_flow_start`, `grant_flow_result`, `grant_degraded`, `diagnostic_snapshot` (includes `disconnect_guidance`; records `watched_attention_bucket: "unknown"` if the 8s fallback fires before watched rows finish scanning), `gms_unrestricted_action` (`stage`: `precheck` / `consent` / `execute` / `adb`), `tab_view` (`source` includes `initial` / `bottom_nav` / `watched_summary` / `env_shortcut` / `connection_hero_grant_hint` / `post_battery_gms_alert`), `tile_action`, `reconnect_click`, `settings_shortcut_click` (targets include system settings, `thaw_open_app`, `force_stopped_open_app`, `diagnostic_access_card` on `connection_hero`, `gms_unrestricted_card` / `gms_unrestricted_quick_add` on `environment` / `post_battery_snackbar`, and `gms_unrestricted_start_shizuku` on `environment`), `update_check_result`, `update_install_start`.
  - `disconnect_guidance_view` (`guidance_kind`, `drops_24h_bucket`, `max_delay_24h_bucket`, `fcm_status`; fired once per session/kind when actually visible in the viewport).
  - `app_filter_action` (`surface`, `action`, `scope`, `attention_only`, `picker_mode`, `has_query`, `query_len_bucket`, `query_has_dot`, `result_bucket`; raw search text is never collected).
  - `app_unwatch` (`surface`, `declares_fcm`, `needs_attention`, `was_preexisting_watch`, `remaining_watched_bucket`; no package name).
  - `about_action` (`action`: `copy_env` / `copy_version` / `export_log` / `export_log_share` / `export_log_save` / `export_log_copy` / `share_app` / `open_repo` / `open_releases` / `open_issues` / `open_docs` / `open_upstream` / `open_privacy` / `open_licenses`, `succeeded`, optional `surface` (`about` / `settings`) and `grant_ready` indicating diagnostic grant readiness at export time; `succeeded` means log generated for `export_log`, saved to Downloads for `export_log_save`, copied to clipboard for `export_log_copy`, and chooser/browser launched for share and external links, with no clipboard text, log body, saved filename, or package names collected).
  - `update_install_result` (`stage`, `outcome`, `target_version`, `from_fallback`, `surface`, `auto_prompt`, `is_retry`, `permission_prompted`; outcomes cover `download`: `offline` / `download_failed` / `verify_failed` / `download_cancelled` / `download_aborted_stop`, `permission`: `permission_not_granted` / `permission_cancelled` / `permission_open_release` / `permission_settings_failed`, `reverify`: `verify_failed`, `installer`: `installer_launch_failed` / `installer_handoff` / `installer_returned`, where `installer_handoff` attempts a 0ms foreground flush subject to background cancellation and `installer_returned` indicates returning to the original version within the grace window after cancel, installer error, or task switching).
- **Single-app event** (`$lib`, `rom_family`, UTC day timestamp): `watched_app_signal` (`trigger`, `package_name`, `declares_fcm`, `autostart`, `notifications`, `hyperos_unrestricted`, `doze_exempt`, `recents_locked`, `force_stopped`, `recent_unacked_fcm`, `currently_frozen`).

### Build Configuration

Release builds optionally read `VIGIL_POSTHOG_ENDPOINT` (HTTPS PostHog `/batch/` URL or custom edge proxy) and `VIGIL_POSTHOG_API_KEY` (must start with `phc_`) from environment variables (or matching GitHub Actions secrets in `release.yml`). Leaving both unset produces a zero-telemetry build; setting only one or passing an invalid key fails the build safely without printing secret values.
