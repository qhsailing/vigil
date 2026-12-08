<div align="center">
  <img src="docs/assets/vigil-logo.svg" width="96" height="96" alt="Vigil 图标" />
  <h1>Vigil</h1>
  <p><strong>免 Root、零后台的 HyperOS 推送体检工具 — 下拉快捷磁贴随时查看 FCM 状态，快速定位通知延迟并直达对应系统设置。</strong></p>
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
    <a href="docs/PUSH_TROUBLESHOOTING.md">冻结与延迟排查</a> ·
    <a href="README.md">English</a> / <strong>简体中文</strong>
  </p>
</div>

---

## 核心特点

Vigil 面向不打算解锁 Bootloader 或 Root 的 HyperOS 日常主力机，在不影响银行/支付风控和待机续航的前提下，让推送连接与后台限制一目了然：

- **免 Root、锁 BL 友好**：不修改私有系统设置，基础体检与系统设置直达装上即用。
- **授完即关，不留调试风险**：通过 Shizuku 或电脑 ADB 完成一次[诊断授权](docs/DIRECT_DIAGNOSTIC_ACCESS.md)后即可停用 Shizuku，并彻底关闭无线调试与开发者选项。
- **彻底零后台常驻**：无前台服务、无常驻通知、无后台轮询与唤醒锁，仅在打开应用或展开控制中心时按需检查。
- **快捷磁贴随手查连**：下拉控制中心即可查看 FCM 实时连接状态，点按即可尝试重连并打开 Google Play 服务诊断页。
- **逐应用体检与设置直达**：集中检查自启动、电池优化、无限制名单、任务锁定与通知权限，异常项自动置顶并一键直达该应用对应的系统设置页。

---

## 界面一览

- **连接**：顶部展示实时 FCM 连接状态、持续在线时长与近 24 小时统计；中部「运行环境」汇总网络、Play 服务、自动同步与休眠/冻结策略；底部提供关注应用快捷入口。
- **应用**：自由选择关注应用，集中查看推送与后台保活状态，点开卡片即可直达该应用的各项系统设置。
- **设置与关于**：支持通过 Shizuku 或电脑 ADB 一次性授权、一键添加快捷磁贴、切换外观主题，以及应用内签名校验更新。

| 连接 | 应用 | 设置 |
| :---: | :---: | :---: |
| <a href="docs/screenshots/zh-CN/connection.webp"><img src="docs/screenshots/zh-CN/connection.webp" width="248" alt="连接页：FCM 实时状态、近 24 小时统计、运行环境与关注应用入口"></a> | <a href="docs/screenshots/zh-CN/apps.webp"><img src="docs/screenshots/zh-CN/apps.webp" width="248" alt="应用页：关注应用体检结果与底栏待检查角标"></a> | <a href="docs/screenshots/zh-CN/settings.webp"><img src="docs/screenshots/zh-CN/settings.webp" width="248" alt="设置页：Shizuku 与电脑 ADB 诊断授权、快捷磁贴与外观主题"></a> |

| 选择关注应用 | 应用详情 | 关于 Vigil |
| :---: | :---: | :---: |
| <a href="docs/screenshots/zh-CN/app-picker.webp"><img src="docs/screenshots/zh-CN/app-picker.webp" width="248" alt="全屏应用选择器：支持搜索、FCM 筛选与即时勾选"></a> | <a href="docs/screenshots/zh-CN/app-details.webp"><img src="docs/screenshots/zh-CN/app-details.webp" width="248" alt="应用详情：推送检查、后台保活检查及系统设置直达入口"></a> | <a href="docs/screenshots/zh-CN/about.webp"><img src="docs/screenshots/zh-CN/about.webp" width="248" alt="关于页：版本信息、应用内检查更新与项目链接"></a> |

*截图取自 Android 模拟器，部分应用状态为示例数据。*

### 快捷磁贴与桌面快捷方式

- **快捷设置磁贴**：仅在下拉控制中心可见时每 5 秒刷新一次 FCM 状态（亮起 `已连接` / 灰色 `已断开` / 问号 `未知`），收起面板即停止；点按触发限频重连并打开 Google Play 服务诊断页。
- **桌面长按快捷方式**：长按桌面 **Vigil** 图标点选 **「FCM 诊断」**，免授权直达 Google 诊断页。

---

## 检查项目

支持 Android 13（API 33）及以上系统。基础体检与设置直达开箱即用；自动读取 FCM 连接与系统休眠/冻结信息需要完成可选的[一次性诊断授权](docs/DIRECT_DIAGNOSTIC_ACCESS.md)。

| 检查项 | 检测内容 | 操作与说明 |
| --- | --- | --- |
| **FCM 实时连接与稳定性** | 当前用户 GMS 连接状态（`已连接` / `已断开` / `未知`）、持续在线时长，以及近 24 小时断连次数、推送最长延迟与主要断连原因 | 一键直达 Play 服务 FCM 诊断页；支持顶栏一键刷新，非已连接时按需提供「尝试重连」（每分钟限频） |
| **运行环境** | 推送服务器可达性、Google Play 服务状态、系统自动同步、Play 服务电池优化豁免，以及前台可查的近 24 小时 HyperOS 后台冻结（含暂停网络标记）与深度休眠策略 | 区分**可修复配置异常**（自动置顶并配设置按钮）与**免 Root 系统提示**（温和收纳不误报红标）；展开后各项均可点按直达设置或查看建议 |
| **自启动与通知权限** | HyperOS 应用自启动状态、Android 通知权限（`POST_NOTIFICATIONS`）与强行停止标志（`FLAG_STOPPED`） | 异常应用自动前置排序并计入底栏待检查角标；一键直达该应用详情与通知设置页 |
| **省电与电池优化** | HyperOS 省电无限制名单（`MILLET_NO_RESTRICT_APP`）与 Android 电池优化豁免（Doze） | 区分系统参考名单与电池优化豁免，未豁免时提醒普通优先级通知息屏延迟；直达该应用独立的电池设置页 |
| **后台任务锁定** | HyperOS 多用户后台任务锁定状态（`locked_apps`），随变化自动刷新 | 锁定可防止一键清理最近任务时误杀；未锁定不影响标准 FCM 投递，保持中性展示不误报；直达手机管家「任务锁定」页面 |

未声明 FCM/GCM 推送组件的可启动应用也可加入关注列表进行保活体检。

---

## 一次性诊断授权

如需开启自动 FCM 连接与稳定性统计、前台系统休眠/冻结诊断，或在受限机型上回退读取 `locked_apps`，任选其一完成一次授权即可：

1. **手机内通过 Shizuku 授权（免电脑）**：启动 Shizuku 后，进入 **「设置 → 诊断权限 → 通过 Shizuku 授权」**，确认后应用仅授予固定只读权限（`DUMP`、`PACKAGE_USAGE_STATS`、`GET_USAGE_STATS`，并尽力放行自身 `ACCESS_RESTRICTED_SETTINGS`），验证通过后自动退出临时连接。
2. **通过电脑 ADB 授权（无需 Shizuku）**：进入 **「设置 → 诊断权限 → 通过电脑 ADB 授权」**，直接查看、复制或分享适配当前用户的完整命令。

授权生效后，Vigil 直接以自身 UID 执行固定只读查询，**此时即可停止 Shizuku，并彻底关闭 USB 调试、无线调试与开发者选项**。完整命令、撤销方法与验证详情见 [一次性诊断授权说明](docs/DIRECT_DIAGNOSTIC_ACCESS.md)。

---

## 零后台与隐私边界

- **严格只读、零数据收集**：不写入系统白名单或省电策略，不上传任何使用数据；仅在前台网络变化或手动点击时探测推送服务器，仅在主动检查更新时请求 GitHub Releases。
- **零常驻架构**：不申请前台服务权限，无常驻通知与定时唤醒；进程被系统回收期间暂停被动刷新，重新打开应用或展开磁贴即恢复。
- **不伪造状态**：自动连接结论仅在 15 秒内有效，网络或权限变更立即失效，绝不以网络可达冒充 FCM 已连接。
- **工具定位**：Vigil 用于诊断状态与快速跳转设置，不承诺第三方应用通知必达（网络/VPN、GMS 服务、通知渠道与应用自身策略均会影响送达）。

---

## 安装、构建与文档

- **系统要求与更新**：支持 Android 13（API 33）及以上，界面支持简体中文、繁体中文与英文（跟随系统）。在 **「关于 → 检查更新」** 中可直接下载新版 APK，应用会自动校验签名与 SHA-256 后交由系统安装。
- **构建信息**：包名 `com.vigil.app`，基于 Material Components 1.14.0（Material 3 Views），启用 R8 与资源裁剪，输出纯 DEX（ABI 无关，原生兼容 64 位）；工具链采用 AGP 9.5.1、Gradle 9.9.1、JDK 21、`compileSdk 37.2`、`targetSdk 37`。
- **相关文档**：
  - [HyperOS 后台冻结与推送延迟排查指南](docs/PUSH_TROUBLESHOOTING.md)
  - [一次性诊断授权、撤销与验证范围](docs/DIRECT_DIAGNOSTIC_ACCESS.md)
  - [构建、签名与 Android 17 CI 验证指南](docs/BUILDING.md)
  - [HyperOS 4 实机核对清单](docs/HYPEROS_CHECKS.md)
  - [常见问题：国行小米 / HyperOS 收不到 Muse 后台通知的原因与自查方法](https://github.com/qhsailing/vigil/discussions/46)

采用 MIT 许可协议开源，详见 [LICENSE](LICENSE)。HyperOS 系统策略研究参考 [dingwen07/hyperos-fcm-fix](https://github.com/dingwen07/hyperos-fcm-fix)。
