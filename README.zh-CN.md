<div align="center">
  <img src="docs/assets/vigil-logo.svg" width="96" height="96" alt="Vigil 图标" />
  <h1>Vigil</h1>
  <p><strong>免 Root、零后台的 HyperOS 推送体检工具——下拉快捷磁贴随时看 FCM 连接并一键唤醒，快速查清通知延迟原因并直达对应系统设置。</strong></p>
  <p>
    <a href="https://github.com/qhsailing/vigil/releases/latest"><img src="https://img.shields.io/github/v/release/qhsailing/vigil?style=flat-square&label=Release" alt="最新版本" /></a>
    <img src="https://img.shields.io/badge/Root-Not%20Required-2E7D32?style=flat-square" alt="无需 Root" />
    <img src="https://img.shields.io/badge/Background-Zero-00695C?style=flat-square" alt="零后台常驻" />
    <img src="https://img.shields.io/badge/Android-13%2B-3DDC84?style=flat-square" alt="Android 13+" />
    <a href="LICENSE"><img src="https://img.shields.io/github/license/qhsailing/vigil?style=flat-square" alt="MIT 许可协议" /></a>
  </p>
  <p>
    <strong><a href="https://github.com/qhsailing/vigil/releases/latest/download/Vigil.apk">下载最新版 APK</a></strong> ·
    <a href="docs/DIRECT_DIAGNOSTIC_ACCESS.md">一次性诊断授权</a> ·
    <a href="README.md">English</a> / <strong>简体中文</strong>
  </p>
</div>

---

## 核心优势

如果手机已经解锁并 Root，可以通过 Magisk / LSPosed 模块直接 Hook 系统服务。Vigil 面向的是不打算解锁 Bootloader 或 Root 的 HyperOS 日常主力机——在不影响保修、银行/支付风控和 OTA、也不多挂一个常驻后台应用的前提下，把推送与后台状态看得明明白白：

- **免 Root，专为锁 BL 主力机设计**：无需解锁 Bootloader，不修改私有系统设置，基础体检与设置直达装上即用。
- **授完即关，不留调试与风控隐患**：如需自动读取 FCM 实时连接状态，仅需通过 Shizuku 或电脑 ADB 完成一次[一次性诊断授权](docs/DIRECT_DIAGNOSTIC_ACCESS.md)；生效后 Vigil 以自身权限运行，你可以立刻停掉 Shizuku，并彻底关闭无线调试与开发者选项，避免长期开启调试触发银行、支付或企业应用的风控告警。
- **彻底零后台常驻**：无前台服务、无常驻通知栏、无后台轮询与唤醒锁，日常待机零负担，也不用“再挂一个常驻后台应用去盯另一个服务”。
- **控制中心快捷磁贴，随手查连与一键唤醒**：不用打开 App，下拉控制中心一眼看清 FCM 实时连接状态（`已连接` / `已断开` / `未知`）。磁贴仅在展开控制中心时按需刷新，收起立刻停止；点按一下即可尝试限频重连唤醒并直接打开 Google Play 服务 FCM 诊断页，把“随手可查、随手可唤”与“零后台”同时做到位。
- **单个应用一站式体检，一键直达澎湃设置页**：在一处集中检查关注应用的自启动、省电无限制名单与 Doze 豁免、后台任务锁定、通知权限以及是否被强行停止；存在异常的应用自动前置排序并显示底栏角标，点一下直接跳转到该应用对应的通知、电池、详情或任务锁定页面，省去在系统设置里层层翻找的麻烦。

---

## 检查项目一览

支持 Android 13（API 33）及以上系统；基础检查与设置直达装上即可使用，自动读取 FCM 连接状态需要完成可选的[一次性诊断授权](docs/DIRECT_DIAGNOSTIC_ACCESS.md)。

| 维度 | 检测内容与来源 | 快捷操作与边界说明 |
| --- | --- | --- |
| **① GMS / FCM 实时连接与稳定性** | 读取当前用户 GMS 服务实时连接状态并辅以语义状态指示，严格区分 `已连接` / `已断开` / `未知`；复用同一次 `GcmService` 输出提取持续在线时长及内嵌式近 24 小时统计面板（断连次数、推送最长延迟与主要断连原因） | 固定按钮直达 Google Play 服务 FCM 诊断页；支持顶栏一键刷新、长按桌面图标快捷直达，并在顶部连接卡内按需提供每分钟限频一次的「尝试重连」次级按钮及其下方展示的上次尝试重连时间（发送尽力而为的 GMS 心跳请求，不保证系统一定重建连接；仅非已连接时显示；不以网络探测冒充 GMS 已连接，稳定性统计在撤销授权时立即清空，满 15 秒过期后在下一次刷新时清除） |
| **② 应用自启动 (`Autostart`)** | 检测关注应用的 HyperOS 自启动状态（已开启 / 未开启 / 部分开启 / 未知） | 异常项自动前置排序、红色强调并计入底栏待检查角标；一键直达该应用详情设置页 |
| **③ 省电策略与无限制名单 (`MILLET_NO_RESTRICT_APP` & Doze)** | 只读查询 HyperOS 系统无限制名单及 AOSP 电池优化豁免状态 | 明确区分系统参考名单与完整省电策略；应用未开启 Android 电池优化豁免时在详情页给出普通优先级推送（如邮件）息屏休眠延迟提示，并直达该应用独立的电池设置页，不回退到全局应用列表 |
| **④ 后台任务锁定 (`locked_apps`)** | 只读解析 HyperOS `locked_apps` 多用户锁定配置，展示**已锁定 / 未锁定 / 未知**，并随锁定变化自动刷新 | 锁定可防止一键清理最近任务时误杀应用；标准 FCM 未锁定时仍可投递，因此锁定状态保持中性提示、不误报异常。内置一键直达手机管家「任务锁定」管理页（不可用时回退操作指引） |
| **⑤ 运行环境（网络与系统推送策略）** | 统一只读检查推送服务器网络可达性、Google Play 服务状态、系统自动同步开关（通过 `READ_SYNC_SETTINGS` 实时刷新）、Play 服务电池优化豁免，以及已获诊断授权且前台可见时的 HyperOS 后台冻结记录（`greezer`）与深度休眠进入延迟（`deviceidle`） | 区分**可修复配置异常**（断网/不可达、Play 服务停用、自动同步关闭、Play 服务未豁免电池优化 → 无需展开即自动置顶并露出对应系统设置按钮）与**免 Root 系统行为提示**（Play 服务已豁免后的 HyperOS 后台冻结记录、系统深度休眠阈值缩短 → 常态温和提示胶囊与摘要，不误报红标告警）；展开后所有适用检查项均支持点按直达对应系统设置（网络、VPN、Play 服务、自动同步、Play 服务电池、诊断权限）或查看应对建议 |

此外，Vigil 还对每个关注应用同步检查 **Android 通知权限 (`POST_NOTIFICATIONS`)** 与 **系统强行停止标志 (`FLAG_STOPPED`)**，并提供单个应用的通知设置直达入口。未声明 FCM/GCM 组件的可启动应用也可加入关注列表进行保活体检。

---

## 界面与截图

- **连接**按状态主卡、运行环境与关注应用三部分呈现：顶部 FCM 连接主卡（实时状态、内嵌近 24 小时统计面板、FCM 诊断与按需重连）、中部可折叠「运行环境」卡（统一展示网络、Play 服务、自动同步与休眠／冻结策略，可修复异常无需展开即自动置顶并附直达设置按钮，系统级休眠／冻结提示温和收敛，展开后所有适用检查项均可点按跳转或查看建议），以及底部紧凑「关注应用」快捷摘要卡。
- **应用**可以搜索和选择关注应用。点开应用可查看推送与后台检查结果，并跳转到该应用的系统设置。
- **设置**可以授予诊断权限、添加快捷设置磁贴和切换主题。在「关于」里可以检查更新、查看项目链接或复制诊断信息。

| 连接 | 应用 | 设置 |
| :---: | :---: | :---: |
| <a href="docs/screenshots/zh-CN/connection.webp"><img src="docs/screenshots/zh-CN/connection.webp" width="248" alt="FCM 连接状态、关注应用摘要与网络检查"></a> | <a href="docs/screenshots/zh-CN/apps.webp"><img src="docs/screenshots/zh-CN/apps.webp" width="248" alt="关注应用的检查结果，以及待检查应用的底栏角标"></a> | <a href="docs/screenshots/zh-CN/settings.webp"><img src="docs/screenshots/zh-CN/settings.webp" width="248" alt="Shizuku 诊断授权、快捷设置磁贴与外观设置"></a> |

| 选择关注应用 | 应用详情 | 关于 Vigil |
| :---: | :---: | :---: |
| <a href="docs/screenshots/zh-CN/app-picker.webp"><img src="docs/screenshots/zh-CN/app-picker.webp" width="248" alt="全屏应用选择器，支持搜索、筛选与勾选关注"></a> | <a href="docs/screenshots/zh-CN/app-details.webp"><img src="docs/screenshots/zh-CN/app-details.webp" width="248" alt="单个应用的推送检查、后台检查及系统设置直达入口"></a> | <a href="docs/screenshots/zh-CN/about.webp"><img src="docs/screenshots/zh-CN/about.webp" width="248" alt="Vigil 版本、检查更新按钮与项目支持入口"></a> |

*截图取自 Android 模拟器，应用状态为示例。*

### 快捷设置磁贴与桌面快捷方式

- 添加快捷磁贴后，仅在下拉控制中心可见时每 5 秒刷新一次当前 GMS 状态（亮起/`已连接`、灰色断开/`已断开`、问号/`未知`），收起面板即停止轮询并清除缓存态；点按磁贴会发送限频的尽力而为 GMS 心跳重连请求并打开 Google 诊断。
- 长按桌面 **Vigil** 图标即可直接点击 **「FCM 诊断」** 进入 Google 诊断页，无需任何额外授权。

---

## 零常驻架构与一次性独立授权

### 零常驻与透明边界

- Vigil 不申请任何前台服务权限，不常驻通知栏，不安排定时唤醒任务。
- 系统无限制名单（`MILLET_NO_RESTRICT_APP`）、后台任务锁定（`locked_apps`）、全局自动同步和默认网络变化监听默认在进程自然存活期间自动运行；其中网络连通性探测与特权只读 `dumpsys` 检查（`greezer`、`deviceidle` 及受限机型上的 `locked_apps` 回退读取）仅在前台可见或手动刷新／尝试重连时执行，普通直接读取的 `locked_apps` 仍随监听变化自动刷新。进程被系统回收期间存在检查空档，重新打开应用或下拉磁贴即可恢复。
- 自动连接结论使用 15 秒单调时钟有效期，网络或权限变化立即失效，绝不伪造已连接或断线。
- Vigil 是诊断与直达工具，不承诺全天离线监测或某款第三方应用的通知必达（网络/VPN、GMS 服务、通知渠道及应用自身通道均会影响最终送达）。

### 一次性独立诊断授权（授权后可彻底关闭 Shizuku 与调试）

如需自动读取 GMS 当前连接状态与稳定性摘要、在前台检查系统冻结／深度休眠异常，或在系统限制普通应用直接读取 `locked_apps` 时通过受控只读通道读取，可任选以下一种一次性授权方式：

1. **手机内通过 Shizuku 一次性授权（免电脑）**：通过无线调试启动 Shizuku，回到 Vigil，进入 **「设置 → 诊断权限 → 通过 Shizuku 授权」**。应用按需请求 Shizuku 授权并临时连接辅助进程，就绪后自动弹出权限确认框；辅助进程严格校验实际 Binder 调用 UID 与本应用包名，仅授予固定诊断权限（`DUMP`、`PACKAGE_USAGE_STATS`、`GET_USAGE_STATS` AppOp，并尽力尝试为 Vigil 放行 `ACCESS_RESTRICTED_SETTINGS` 以防系统巡检回收使用情况权限），验证生效后自动释放辅助进程并退出临时连接。
2. **通过电脑 ADB 手动授权（无需安装 Shizuku）**：进入 **「设置 → 诊断权限 → 通过电脑 ADB 授权」** 可直接查看、复制或分享适配当前用户编号的授权命令，也可参见 [一次性诊断授权说明](docs/DIRECT_DIAGNOSTIC_ACCESS.md) 中的完整授权与撤销命令（主用户编号为 `0`，多用户／工作资料可通过 `adb shell pm list users` 查询）。

授权生效后，Vigil 直接以**应用自身 UID** 执行固定只读查询，**你可以立即停止 Shizuku，并彻底关闭 USB 调试、无线调试及开发者选项**。详细命令、撤销方法与验证范围见 [一次性诊断授权说明](docs/DIRECT_DIAGNOSTIC_ACCESS.md)。

---

## 构建、验证与许可

- **构建环境**：AGP 9.5.1、官方 SHA-256 校验的 Gradle 9.9.1、JDK 21（Java 17 源码级别）、`compileSdk 37.2`、`targetSdk 37`、`minSdk 33`。
- **界面与产物**：应用包名为 `com.vigil.app`。采用官方 Material Components 1.14.0（Material 3 Views），语言跟随系统；启用 R8 与资源裁剪，输出纯 DEX（ABI 无关，原生兼容 64 位设备）。Release 仅附带单个正式签名的 `Vigil.apk` 并在发布说明中提供 SHA-256 校验值。
- **相关文档**：
  - [构建、签名与 Android 17 CI 验证指南](docs/BUILDING.md)
  - [一次性诊断授权、撤销与验证范围](docs/DIRECT_DIAGNOSTIC_ACCESS.md)
  - [HyperOS 4 实机核对清单](docs/HYPEROS_CHECKS.md)
  - [常见问题：国行小米 / HyperOS 收不到 Muse 后台通知的原因与自查方法](https://github.com/qhsailing/vigil/discussions/46)

采用 MIT 许可协议开源，详见 [LICENSE](LICENSE)。HyperOS 系统策略研究参考 [dingwen07/hyperos-fcm-fix](https://github.com/dingwen07/hyperos-fcm-fix)。
