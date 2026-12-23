# Goodmorning · 每日早安

一个 Android 闹钟 App：**每天早上到点自动播放抖音博主「每日早安」的最新一期视频音频**，
把刷短视频的习惯变成一个稳定的晨间仪式 —— 不用打开抖音、不用自建服务器、不怕断网。

> 当前版本 **2.3.2**（`versionCode 20302`）｜适用 Android 10+（HyperOS 3.0 深度实测）
> 包名：`com.goodmorning.alarm`｜变更历史见 [`goodmorning-alarm/CHANGELOG.md`](goodmorning-alarm/CHANGELOG.md)
> **接手开发先读 [`goodmorning-alarm/docs/HANDOFF.md`](goodmorning-alarm/docs/HANDOFF.md)**（现状 / 代码地图 / 排查 / 待办）

## 它解决什么问题

| 痛点 | 方案（2.3.2 现状） |
|---|---|
| 早上手动找「每日早安」更新没有？ | 两档精确闹钟同步：**00:10 清旧缓存直接抓** + **03:00 先比对再补抓**，每档带 **±5 分钟**随机抖动；每次只下载并保留最新 **1 条**（`M月d日.mp4`） |
| 抖音风控（机房 IP 403 / 签名校验） | **不依赖任何服务器**：App 内 WebView 用真实浏览器指纹请求抖音（专用小号登录态），JS 注入读取响应；白天响铃**完全不联网** |
| 缓存里没有当天内容怎么办？ | 响铃不停不等：主音频用 30 秒静音占位，**只让副音频循环出声**；未配置副音频则走系统铃声兜底（绝不哑火） |
| 息屏 / Doze 下闹钟不响、同步被拖 | `setAlarmClock` 每日闹钟；两档同步同样走 `setAlarmClock`（整夜 Doze 实测 `setExactAndAllowWhileIdle` 02:55 被拖到 08:30 后切换）+ 起播看门狗 + 四级音频兜底 |
| 登录态过期了不知道？ | 定时同步失败 / 03:00 仍无当天内容 → 静默通知提醒，**点通知直达「WebView 抓取测试」页重新登录**；主页/设置页显示「今日内容 已就绪 / 未就绪」 |
| 响铃时没有顺手控制入口 | 锁屏 / 通知栏 MediaStyle 媒体大卡：暂停 / 继续、拖动进度、停止、稍后提醒；HyperOS 超级岛同款渲染（岛上「暂停」= 停止整场） |

## 登录态（重要）

- 登录态保存在 App 的 WebView Cookie 存储里（约 **2~3 周**过期），**不需要手工粘贴 Cookie**，仓库里不含任何 Cookie/密钥。
- 过期后：收到「今日视频同步失败」通知点进去；或手动 **设置 → 关于 → WebView 抓取测试（PoC）** → 页面内点抖音右上角「登录」（**专用小号**）→ 点「重载主页」看到 `HTTP=200 bytes≈1.3MB` → 回设置页「立即同步」验证出现当天文件名。步骤详见 HANDOFF。

## 仓库结构

```
.
├── goodmorning-alarm/                 # Android App（Kotlin + Compose + Media3/ExoPlayer）
│   ├── app/src/main/java/.../alarm    #   闹钟调度/到点接收/看门狗/选片规则
│   ├── app/src/main/java/.../data     #   Room 缓存、DataStore 设置、缓存清理、今日内容状态
│   ├── app/src/main/java/.../network  #   WebView 直抓（WebViewFeedFetcher）、抖音 JSON 映射、下载器
│   ├── app/src/main/java/.../playback #   AlarmService（响铃前台服务）、AlarmPlayer（主/副音频）
│   ├── app/src/main/java/.../sync     #   SyncEngine / SyncScheduler（两档±抖动）/ SyncNotifier
│   ├── app/src/main/java/.../ui       #   主页 / 设置 / 权限引导 / 使用说明 / WebView 抓取测试页
│   ├── app/src/main/assets/empty_30s.wav  # 无当天内容时的 30 秒静音占位主音频
│   ├── app/src/test/                  #   106 条 JVM 单测
│   ├── docs/                          #   HANDOFF（先读）、PRD、ARCHITECTURE、DESIGN-V2、使用说明书、QA 报告、dev-log
│   ├── dyproxy/                       #   【历史方案，可选】Node.js + Playwright 代理（Docker/frp），当前 App 不依赖
│   └── CHANGELOG.md                   #   版本变更记录（逐条带 commit hash）
├── island-test/                       # 早期实验工程：HyperOS 超级岛渲染验证
├── MAINTENANCE.md                     # 维护手册（技术栈 / 历史 bug / 迁移）
└── LICENSE                            # AGPL-3.0
```

## 构建与测试

```bash
cd goodmorning-alarm
./gradlew testDebugUnitTest     # 106 条 JVM 单测
./gradlew assembleDebug         # 产物：app/build/outputs/apk/debug/app-debug.apk
```

要求：**JDK 17**、**Android SDK 35**。Windows 下请用 `gradlew.bat`（Git Bash 直跑 wrapper 会报
`GradleWrapperMain` 缺失，实为 cygpath 兼容问题）；真机调试用 adb（本机曾见 USB 偶发掉线，重连 `adb kill-server && adb start-server`）。
`local.properties`（SDK 路径）、`dyproxy/.env`、任何 Cookie 文件均被 `.gitignore` 排除，不要提交。

## 文档索引

| 文档 | 看这里 |
|---|---|
| **接手必读：现状 / 代码地图 / 排查 / 待办** | [`goodmorning-alarm/docs/HANDOFF.md`](goodmorning-alarm/docs/HANDOFF.md) |
| 开发日志（2026-12 详细决策与验证记录） | [`goodmorning-alarm/docs/dev-log/`](goodmorning-alarm/docs/dev-log/) |
| 交接附件（v2.3.1 APK + 日志 + 截图 zip，不含 Cookie/env） | [`goodmorning-alarm/docs/handoff/`](goodmorning-alarm/docs/handoff/) |
| 2.3.1 修复计划与执行结果 | [`goodmorning-alarm/docs/MODIFICATION-PLAN-V2.3.md`](goodmorning-alarm/docs/MODIFICATION-PLAN-V2.3.md) |
| 版本都改了什么 | [`goodmorning-alarm/CHANGELOG.md`](goodmorning-alarm/CHANGELOG.md) |
| 功能与使用方法 | [`goodmorning-alarm/docs/使用说明书.md`](goodmorning-alarm/docs/使用说明书.md) |
| 维护手册（技术栈/历史 bug/迁移） | [`MAINTENANCE.md`](MAINTENANCE.md) |
| 架构与模块划分 | [`goodmorning-alarm/docs/ARCHITECTURE.md`](goodmorning-alarm/docs/ARCHITECTURE.md) |
| 需求 / 设计 / QA 取证 | `goodmorning-alarm/docs/PRD.md`、`DESIGN-V2.md`、`QA-REPORT*.md` |
| 旧 dyproxy 代理（可选） | [`goodmorning-alarm/dyproxy/README.md`](goodmorning-alarm/dyproxy/README.md) |

> 注：`ARCHITECTURE.md` / `PRD.md` / `MAINTENANCE.md` 写于 2.2.x（RSSHub/dyproxy 三档同步时期），
> **数据源、同步时刻、无当天内容行为以 `HANDOFF.md` 与 CHANGELOG 2.3.x 为准**。

## 许可证

本项目以 [**GNU AGPL-3.0**](LICENSE) 发布。

AGPL-3.0 是强 copyleft 许可证：分发或修改本项目的衍生作品须以同一许可证开源；
**若将修改后的版本作为网络服务对外提供，同样必须公开其完整源码**（AGPL 特有的第 13 条）。
