# 匿名使用统计说明 / Anonymous Usage Analytics

Vigil 的官方签名发布版内置了零第三方 SDK、严格仅限前台运行的匿名使用统计（经 HTTPS 发送至项目配置的 PostHog 端点或发布版边缘转发服务），用于了解不同 HyperOS 版本的兼容表现、一次性诊断授权转化瓶颈以及用户最常关注的推送应用分布，从而更有针对性地改进功能与适配规则。

> Looking for English? Jump to [English](#english). · [返回中文主文档](../README.zh-CN.md#零后台与隐私边界) / [README Privacy & Boundaries](../README.md#privacy--boundaries)

## 原则与运行边界

- **零第三方 SDK、严格仅限前台**：完全基于原生 Java `HttpURLConnection` 实现，不引入任何商业或闭源分析 SDK，不新增权限、后台服务、定时任务（WorkManager / JobScheduler）或唤醒锁。离开前台立即暂停提示计时、取消待发定时器并中止进行中的请求，绝不在后台启动新的统计请求；所有事件仅在内存队列短时聚合（单事件最多尝试 2 次、存活上限 10 分钟、附带幂等去重 `uuid`），连接超时与读取超时各 4.5 秒，失败静默跳过。
- **首次提示宽限与随时一键关闭（Opt-out）**：官方签名包默认开启，首次正常打开应用会在底部导航栏上方展示轻量提示，并强制等待提示在前台实际可见累计满 15 秒（退到后台不计入时间，或用户主动关闭提示）后才允许发出首次请求；经桌面快捷方式、磁贴等压制提示的入口打开时，不会在用户尚未见过提示前静默发网。你可随时在 **「设置 → 匿名使用统计」** 中查看示例 JSON 或关闭开关：关闭会**立即清空双队列、中止尚未写出或进行中的连接并销毁本地随机安装 UUID**（若关闭瞬间恰有单条请求已完整送出设备，后续不会再发出新请求）；重新开启将生成全新随机 UUID。
- **传输层脱敏与诚实边界**：请求显式覆写极简 `User-Agent: Vigil/<version>`（压制 Android 默认 `Dalvik/... <机型> Build/<编译号>`），禁止 HTTP 重定向，并在每条事件载荷中强制写入 `"$process_person_profile": false` 与 `"$ip": "0.0.0.0"`。由于标准 HTTPS 请求在传输层天然可见来源连接 IP 与服务端接收时间，且 PostHog 的 **Discard client IP data** 设置作用于事件存储阶段（处理阶段服务端仍可能可见请求 IP），官方维护的 PostHog 项目应启用该选项并强烈推荐配合下方 Cloudflare Worker 边缘反代在请求到达上游前剥离来源 IP。
- **源码自编译与 Debug 默认静默**：Debug 构建及未配置环境变量的 Release 构建自动降级为 No-op，不会发起任何统计网络请求，也不会生成本地随机安装 UUID 或写入首次提示/授权观察状态（设置页开关仅保存用户本机偏好）；构建期与运行期均强制校验仅接受 PostHog 公开项目写入令牌（`phc_...`），拒绝私有密钥。

## 载荷中绝不包含的内容

- 任何硬件或系统设备标识（Android ID / SSAID、IMEI、序列号、MAC 地址、广告 ID）
- 设备具体型号（`Build.MODEL`）、完整 ROM 编译号与机型代号（如 `2.0.105.0.VNACNXM` 会先剥离为 `hyperos_2`）
- 事件载荷中的客户端 IP（客户端强制覆写 `$ip: "0.0.0.0"`；传输层 IP 剥离依赖边缘反代，PostHog 侧的 Discard client IP data 仅作用于事件存储阶段）
- 与本地随机安装 UUID 绑定的**完整关注应用列表**
- `dumpsys` 原始日志文本或任何用户可读剪贴板/文本内容

## 双队列隔离与错峰发送机制

客户端在内存与网络发送层严格维护两条互不交叉的队列，且**单次刷新只发常规批次或单条应用信号中的一种，绝不连续紧贴混发**：

1. **常规匿名事件队列（12 类事件）**：绑定仅存在于本应用沙盒内的随机 UUIDv4（随卸载、清除数据或关闭统计立即销毁），在序列化边界硬性禁止携带任何应用包名字段，单次合并 POST 发送。用于观察版本升级率、留存、授权漏斗与系统环境分布。
2. **单应用兼容信号队列（`watched_app_signal`）**：当用户新勾选关注某个应用，或每 24 小时低频抽样（基于单调+墙钟防回拨判断，在首次实际发送成功后才记账，随机打乱顺序、单次最多抽样 8 个已关注应用）时，每个关注应用拆分为独立事件：
   - **不附带安装 UUID**：每条使用全新的一次性随机 UUIDv4；
   - **日期级粗化时间**：`timestamp` 截断为 UTC 当日零点（`YYYY-MM-DDT00:00:00Z`），不携带秒级时间；
   - **去除交叉指纹维度**：不附带 `android_api`、`locale`、`theme_mode`、`app_version_code`、`channel` 或 `$lib_version`，仅保留最小化的 `$lib` 与 `rom_family`；
   - **双向错峰单条发送**：单次前台发送最多仅发 1 条单元素请求，且在常规批次与单条请求之间（双向：常规后延后单条、单条后同样延后常规）以及相邻单条请求之间，均于实际发送入口强制插入 12~35 秒随机前台间隔（离开前台立即取消）。
   - 该机制可避免在分析平台中直接按用户聚合出完整应用列表；同时如实说明，若未部署剥离 IP 的边缘反代，传输层仍存在网络源 IP 与服务端到达时刻等固有网络元数据。

## 事件与字段清单

### 1. 常规匿名事件（公共字段）

所有常规事件自动附带：`$process_person_profile: false`、`$ip: "0.0.0.0"`、`$lib: "vigil-android"`、`$lib_version`、`app_version_code`、`channel`（`stable` / `prerelease` / `preview` / `debug`）、`android_api`、`rom_family`（`hyperos_1`..`9` / `hyperos_other` / `miui` / `other`），外层带稳定幂等 `uuid`。

| 事件名 | 触发时机与去重策略 | 专属脱敏字段 |
| --- | --- | --- |
| `app_open` | 前台会话启动或后台超 30 分钟切回（每会话最多 1 次；快捷方式/磁贴显式唤起补记 1 次） | `entry`, `locale`, `theme_mode`, `dark_active`, `grant_ready`, `gms_available`, `tile_added` |
| `grant_flow_start` | 点击「通过 Shizuku 授权」或「通过电脑 ADB 授权」 | `method`, `trigger`, `shizuku_state`, `restricted_fix_only` |
| `grant_flow_result` | 授权闭环结果（Shizuku 成功/失败/取消/拒绝、ADB 复制/分享、外部 ADB 首次就绪跃迁） | `method`, `outcome` |
| `grant_degraded` | 状态跃迁检测：已就绪权限被系统回退，或首次出现侧载「受限设置」拦截告警 | `degrade_kind`, `has_dump`, `has_usage_perm`, `usage_appop_allowed`, `restricted_settings_denied` |
| `diagnostic_snapshot` | 每前台会话最多 1 次（诊断结果收敛后或 8 秒兜底） | `grant_ready`, `fcm_status`, `network_state`, `gms_available`, `auto_sync`, `gms_doze_exempt`, `gms_unrestricted_state`, `env_badge`, `drops_24h_bucket`, `max_delay_24h_bucket`, `dominant_disconnect_reason`, `freezes_24h_bucket`, `freeze_net_suspended`, `deep_doze_state`, `watched_apps_bucket`, `watched_attention_bucket` |
| `gms_unrestricted_action` | HyperOS Play 服务一次性加入防冻结名单流程结果 | `stage` (`precheck`/`consent`/`execute`), `outcome` |
| `tab_view` | 切换底部导航或页面跳转（同会话停留在同一 Tab 不重复记录） | `tab`, `source` |
| `tile_action` | 添加、移除或点击快捷设置磁贴（兼容 API 33 `onClick` 与 API 34+ `setActivityLaunchForClick`） | `action`, `tile_fcm_state`, `keyguard_locked` |
| `reconnect_click` | 点击「尝试重连」或通过磁贴触发重连（只读检测是否命中 60s 限频） | `source`, `fcm_status_before`, `network_online`, `rate_limited` |
| `settings_shortcut_click` | 点击连接页、运行环境、应用详情或关于页的系统设置直达按钮（**绝不含包名**） | `target`, `surface`, `is_watched`, `declares_fcm` |
| `update_check_result` | 前台自动或手动检查 GitHub Releases 更新完成 | `trigger`, `status`, `used_fallback`, `in_app_downloadable`, `target_version` |
| `update_install_start` | 点击应用内「下载并安装」或失败后重试 | `target_version`, `from_fallback`, `surface`, `auto_prompt`, `is_retry`, `can_install_packages` |

### 2. 单应用兼容信号

仅附带：`$process_person_profile: false`、`$ip: "0.0.0.0"`、`$lib: "vigil-android"`、`rom_family`（无安装 UUID、无 `$lib_version`/`channel`/`app_version_code`/`android_api`/`locale`/`theme_mode`，`timestamp` 粗化至 UTC 日期零点）。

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

- **Zero third-party SDKs, strictly foreground-only**: Implemented purely with standard Java `HttpURLConnection`. Adds no commercial analytics libraries, no new permissions, and no foreground services, WorkManager/JobScheduler jobs, or wake locks. Leaving the foreground pauses the notice timer, cancels pending timers, and aborts active requests without initiating background network traffic. Events stay in bounded in-memory queues (at most 2 send attempts, 10-minute max age, stable deduplication `uuid`), use 4.5s connect and 4.5s read timeouts, and drop silently on failure.
- **First-launch grace window & opt-out anytime**: Enabled by default in official signed builds with a lightweight first-launch notice above the bottom navigation bar. First dispatch waits until the notice has actually accumulated 15 monotonic seconds of foreground visibility (background time never counts) or is dismissed by the user; launches from shortcuts/tiles that suppress the notice never transmit before the user sees it. Inspect sample payloads or turn stats off anytime in **Settings → Anonymous usage stats**, which clears pending queues, aborts active or not-yet-written requests, and deletes the sandbox random installation UUID immediately (a request already flushed out right as you toggle may still complete; no subsequent requests are sent). Re-enabling rotates to a fresh random UUID.
- **Wire-level scrubbing & transport honesty**: Requests override Android's default `Dalvik/... <Model> Build/...` `User-Agent` with `Vigil/<version>`, disable redirects, and enforce `"$process_person_profile": false` and `"$ip": "0.0.0.0"` in every event payload. Because HTTPS transport still exposes source IP and arrival time at the network layer—and PostHog's **Discard client IP data** controls event storage while processing may still see request IP—the PostHog project should enable that setting and pair with the optional Cloudflare Worker edge proxy shown in the section above to strip client IP headers before upstream ingestion.
- **No-op in Debug and source builds**: Debug builds and release builds compiled without analytics environment variables emit zero network requests and never create a sandbox UUID or write notice/grant-observer state (toggling the Settings switch only stores the local preference). Both Gradle and runtime validation accept only public `phc_` PostHog project write tokens.

### Never Included in Payloads

- Hardware or system identifiers (Android ID / SSAID, IMEI, serial number, MAC address, advertising ID)
- Device model (`Build.MODEL`), full ROM build numbers, or device codenames (e.g., `2.0.105.0.VNACNXM` is reduced to `hyperos_2`)
- Client IP inside payloads (`$ip` is forced to `0.0.0.0`; network-level IP stripping relies on an edge proxy, as PostHog's Discard client IP data applies to event storage)
- Full watched-app lists bound to your installation UUID
- Raw `dumpsys` output or clipboard/user text

### Dual-Queue Isolation and Staggered Dispatch

Each foreground flush sends either one regular batch **or** one single-app signal — never both back-to-back:

1. **Regular anonymous events (12 types)**: Tied only to a random sandbox UUIDv4 (reset on uninstall, clear data, or opt-out) and blocked at the serializer boundary from carrying any package-name keys. Batched in one foreground POST.
2. **Single-app compatibility signals (`watched_app_signal`)**: Queued when watching an app (`watch_added`) or at most once per 24 hours (recorded only after a sample actually delivers, with monotonic anti-rollback protection) for a shuffled sample of up to 8 watched apps (`daily_sample`). Each app is sent in its **own single-event foreground POST** with a **fresh one-time random UUIDv4**, a **UTC day-level timestamp** (`YYYY-MM-DDT00:00:00Z`), stripped cross-fingerprinting fields (no `install_id`, `$lib_version`, `channel`, `app_version_code`, `android_api`, `locale`, or `theme_mode`), and a **bidirectional 12–35 second randomized foreground stagger** enforced in both directions relative to regular batches and adjacent single-app dispatches.

### Event Catalog

- **Regular events** (`$lib`, `$lib_version`, `app_version_code`, `channel`, `android_api`, `rom_family`): `app_open`, `grant_flow_start`, `grant_flow_result`, `grant_degraded`, `diagnostic_snapshot`, `gms_unrestricted_action`, `tab_view`, `tile_action`, `reconnect_click`, `settings_shortcut_click`, `update_check_result`, `update_install_start`.
- **Single-app event** (`$lib`, `rom_family`, UTC day timestamp): `watched_app_signal` (`trigger`, `package_name`, `declares_fcm`, `autostart`, `notifications`, `hyperos_unrestricted`, `doze_exempt`, `recents_locked`, `force_stopped`, `recent_unacked_fcm`, `currently_frozen`).

### Build Configuration

Release builds optionally read `VIGIL_POSTHOG_ENDPOINT` (HTTPS PostHog `/batch/` URL or custom edge proxy) and `VIGIL_POSTHOG_API_KEY` (must start with `phc_`) from environment variables (or matching GitHub Actions secrets in `release.yml`). Leaving both unset produces a zero-telemetry build; setting only one or passing an invalid key fails the build safely without printing secret values.
