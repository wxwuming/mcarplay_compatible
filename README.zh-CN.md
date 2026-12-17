# mcarplay_compatible

<img src="docs/branding/mcarplay-icon.png" align="right" width="88" height="88" alt="mcarplay 应用图标">

**简体中文** · [English](README.en.md) · [下载 APK](https://github.com/wxwuming/mcarplay_compatible/releases) · [问题反馈](https://github.com/wxwuming/mcarplay_compatible/issues) · [更新日志](CHANGELOG.md)

[![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white)](#安装和连接)
[![MIT 许可证](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**让支持无线 CarPlay 的车机显示小米 CarWith。** 把 **mcarplay** 安装在手机上，即可尝试将导航和音乐传到车机，
用车机触屏操作 CarWith。车机显示的是小米车联界面，不是 iOS 桌面。

[wxwuming/mcarplay_compatible](https://github.com/wxwuming/mcarplay_compatible) 是基于
[wangxso/mcarplay](https://github.com/wangxso/mcarplay) 的兼容性分支。[@wxwuming](https://github.com/wxwuming) 独立开发、测试并维护本分支的修改，重点关注蓝牙回连、车机画面恢复和不同接收端的适配。
应用名称仍为 `mcarplay`，标准版包名仍为 `com.mcarplay.app`。**本分支独立发布，应用内更新只从本仓库获取。**

> 项目处于实验阶段。请在停车状态下配置和测试。Android 版本达标、车型出现在设置中，都不代表已经通过实车验证。

## 安装和连接

### 获取安装包

- **日常试用**：打开[本仓库 Releases](https://github.com/wxwuming/mcarplay_compatible/releases)，在目标版本的 **Assets** 中下载 `mcarplay-<版本>.apk`。同页提供 `SHA256SUMS.txt`。
- **还没有发行包，或想测试新提交**：请[在本地构建](#本地构建)。本仓库不通过 GitHub Actions 自动构建或发布 APK。

**已安装其他来源的 mcarplay？** Android 不允许同包名、不同签名的 APK 直接覆盖安装。上游版、本分支发行版和不同批次的调试包可能使用不同签名。
如需切换，请先记录设置并保存需要的诊断报告，卸载会清除应用本地数据。

### 第一次连接

1. 准备 Android 12（API 31）或更高版本的手机，以及支持**无线 CarPlay** 的车机。使用 CarWith 时，手机上需已有小米 CarWith 和小米 CarLife 组件。仓库不附带这些 APK。
2. 打开蓝牙和 Wi-Fi，与车机配对。进入 **连接 → 连接准备 → 选择设备**，选中目标车机。首次使用建议把 **车型适配** 保持为 **自动**。
3. 在 **画面来源** 中选择下表中的一种，按需开启声音。点 **启动连接**，按手机和车机提示确认连接及加入热点。
4. 画面出现后，分别检查地图是否刷新、音乐能否从车机播放、点击和滑动是否准确。切换画面来源前请先断开连接。

首次启动应用时会显示可直接关闭的安全与许可声明，不设倒计时或强制接受；也可在 **设置 → 免责声明** 重看。

| 画面来源 | 能看到什么 | 使用条件 |
| --- | --- | --- |
| **CarWith** | 小米车联的导航、媒体和应用界面 | 先断开其他 CarLife 接收端。原生音频无需额外录屏授权。缺少公开入口的旧版 CarWith 可能需要手动启动原厂会话。 |
| **自绘车机 UI**（实验） | 地图、音乐卡片和应用栏，可打开手机已安装的高德地图、百度地图、Google Maps、Waze 等 | 需启动 [Shizuku](https://shizuku.rikka.app/) 并授权。传送声音还需录音和投屏权限，且播放应用必须允许音频捕获。 |

自绘界面的通知使用权用于显示曲目和封面，电话权限用于显示各 SIM 卡的信号和网络制式，两者都不是使用 CarWith 的前提。
默认情况下，车机 Wi-Fi 只供投屏，其他应用使用 Android 选择的网络。**优先使用车机网络** 需要 Shizuku，下次连接生效。

### 维护者记录的用户报告组合

| 手机与组件 | 车机 | 已观察结果与边界 |
| --- | --- | --- |
| Redmi K80 Pro（24122RKC7C，Android 17；HyperOS 完整版本未知）；CarWith 4.0.23-20261016、CarLife 8.8.5 (274) | 奔驰 MBUX（`MB_D-M2-6 / 5.0.0 / 320.17.8`，1748×720） | 用户反馈在自绘车机 UI 画面源下，多次主屏交接释放与归还恢复后未再卡死。该轮日志确认 `dashboard` 源而非 CarWith 原生视频源，且应用侧视频发送不等于车机显示、可听声音或触控已验证；原生 CarWith 画面源在这组硬件上的交接仍待单独实测。 |

这是本分支 MBUX 交接记录中唯一有明确设备与版本信息的组合，不是通用兼容清单；CarWith 原生视频源仍需在该车实测。详情见[本分支设备记录](docs/CARWITH-ENTRY-FINDINGS.md)。

### 检测并记住当前车机

选好设备后，打开 **检测当前车机 → 开始检测（含声音）**。确认画面正常后才可保存；声音和触控没有测试时，请保留“未验证”。
配置按设备保存在手机上，取消或失败不会覆盖原配置。可选的蓝牙阶段重试会暂时断开车机的蓝牙通话和音乐。
详见[检测流程与限制](docs/RECEIVER-AUTODETECT.md)。

### 检查更新

停车并断开 CarPlay、停止 CarWith 自检后，打开 **设置 → 检查更新**。默认包含预发布版本，关闭该选项后只检查正式版。
更新器只查询 [wxwuming/mcarplay_compatible 的公开发行页](https://github.com/wxwuming/mcarplay_compatible/releases)，不回退到上游，也不下载 Actions 产物。
没有符合条件的发行包时会提示暂无可安装版本。[更新日志](CHANGELOG.md) 包含上游历史，不能用它判断本仓库是否已发布某个版本。

应用会校验 SHA-256、包名、版本、Android 兼容性和签名证书，再由你在系统安装器中确认。`remote` 调试版不能用标准包更新。
缺少发行标签的构建无法比较同一基础版本的预发布顺序，请从发行页手动更新。完整安装流程仍需用两个同签名版本进行真机验证。
详见[更新机制与限制](docs/UPDATES.md)。

## 连接问题排查

| 现象 | 建议先做什么 |
| --- | --- |
| 蓝牙已配对，点 CarPlay 只转圈 | 先保留配对。启动 mcarplay 连接后，在车机的 CarPlay 设备列表里点选手机。若提示等待车机回连，保持运行约 60 秒，不要反复停止或重新配对。 |
| 车机热点提示无互联网 | 投屏无需车机联网。打开手机 WLAN 和移动数据，保持 **优先使用车机网络** 关闭。如果系统总是自动加入该热点，可只关闭该热点的自动连接。 |
| 已加入热点，但查找车机时断开 | 停车后将应用保持在前台。若提示投屏 Wi-Fi 已断开，可点 **重试**，仅重新申请一次投屏专用网络。再次断开请导出诊断报告。 |
| 接收端要求手机真实蓝牙地址 | 在 **连接准备 → 本机蓝牙地址** 填入手机系统设置里的地址，也可授权 Shizuku 自动读取。不要把地址发到公开 Issue。 |
| 切到原车主页或影像后，原车界面与投屏都无响应 | 先在手机上停止连接。MBUX 的默认暂停和持续发送试验曾卡死；后续自绘源的交接释放试验由车主报告多次成功，但不代表 CarWith 原生画面源已实车验证。实验仍默认关闭。若要验证原生源，只在停车、P 挡并拉驻车制动后按[步骤](docs/SCREEN-RETURN-DIAGNOSTICS.md)测一次普通主页往返；异常立即从手机停止，不测试影像。 |

<details>
<summary>兼容兜底与实验开关：仅针对对应症状试用</summary>

进入 **设置 → 车机设置 → 显示**。以下选项默认关闭，一次只改一项，重连后对比。无效、黑屏或断开时，请在手机上停止连接，关闭该选项再重连。

| 选项 | 使用条件与风险 |
| --- | --- |
| 车机借屏时的视频 → 持续发送 | 默认选“暂停”。车型选自动时，原生 CarWith 和自绘可在高约束临时借屏时保持已有视频传输，不主动请求接管；普通接管仍暂停，归还后刷新配置和 IDR。12 月 17 日 MBUX 自绘试验持续发送仍定格，不是已确认的修复。不能保证车机会隐藏收到的视频。不要在这台车重复失败试验，请停止投屏并改回暂停；本车不要测试影像交接。 |
| 车机接管主屏时的视频 → 交接时释放屏幕流 | 与持续发送互斥，车型选自动。新版本选择“释放”后可用于自绘源；CarWith 原生源还需在本版本明确确认。旧版本已保存的“释放”不会静默扩大范围：在设置里再点一次已选中的“交接时释放”即可确认原生源。收到主屏 TAKE 或有效高约束 BORROW 并成功应答时，只释放 CarPlay 屏幕流；CarWith 源会话、音频和控制保持，暂停期间不向已关闭的屏幕发送端转发视频。明确归还或允许的 `requestUI` 后重新建流，并从新的 IDR 恢复；不会超时抢屏。用户报告 MBUX 自绘源下交接往返成功，原生 CarWith 尚无实车结果。默认暂停，测试仅限安全停车时一次普通主页往返，异常立即从手机停止、不测影像。 |
| 源画面尺寸不符时直接转码 | CarWith 画面黑屏或拉伸，且源尺寸与车机协商尺寸不符时试用。手机端转码会增加发热和耗电。 |
| 音频格式未声明时仍尝试 | 车机能播放声音但未声明可用媒体格式时尝试 PCM 48 kHz，可能无声或断开。 |
| 配对失败后尝试明文 | 仅在确认旧接收端只接受明文时使用。普通配对失败后尝试一次未加密会话；收到 403 不降级。 |
| 奇瑞：连接后请车机关蓝牙 | 仅排查奇瑞车机蓝牙冲突。若未先断开就熄火，下次上车蓝牙可能仍关闭。 |
| 帕萨特回主界面再进 CarPlay | 仅在车型选大众且返回 CarPlay 困难时对比。失败断开策略可能误判未触屏的情况，尚无实车验证。 |

</details>

### 向本仓库反馈

- [提交连接问题](https://github.com/wxwuming/mcarplay_compatible/issues/new?template=connection_bug.yml)：说明故障时间、复现步骤、屏幕提示、画面来源和改过的开关。
- [提交车机适配报告](https://github.com/wxwuming/mcarplay_compatible/issues/new?template=vehicle_report.yml)：提供应用版本、手机型号、HyperOS / Android、CarWith 和小米 CarLife 版本、车型年款及车机固件，分别说明画面、声音、触控和重连结果。

复现后在 **诊断** 页导出脱敏报告，检查内容后再上传。应用意外退出时请重新打开并立即导出，不要先清数据或重装。标准版不会自动上传报告。
**不要公开 `remote/debug` 的未脱敏报告、原始抓包、配对密钥、车架号或精确位置。** 详见[诊断与错误码](docs/DIAGNOSTICS.md)。

如果此前已遇到原车影像退出后定格，请参考[停车取证步骤](docs/SCREEN-RETURN-DIAGNOSTICS.md)：固定画面来源和暂停策略，只回报之前那次操作中影像退出、自动/手动返回及首次定格的大致时间，再长按日志导出图标发送完整脱敏报告；不要为了补日志重测影像，也不要在驾驶中试验。

## 界面与测试记录

手机端包含连接、设置和诊断三个标签，可在设置中切换简体中文和英文。下图来自 Android 模拟器。

| 连接 | 设置 | 诊断 |
| --- | --- | --- |
| <img src="docs/screenshots/ui-connect-light.png" width="230" alt="连接和准备清单"> | <img src="docs/screenshots/ui-settings-light.png" width="230" alt="应用设置"> | <img src="docs/screenshots/ui-diagnostics-light.png" width="230" alt="诊断与日志"> |

深色界面：[连接](docs/screenshots/ui-connect-dark.png) · [设置](docs/screenshots/ui-settings-dark.png) · [诊断](docs/screenshots/ui-diagnostics-dark.png) · [车机显示设置](docs/screenshots/ui-display-dark.png)

以下是从上游保留的历史测试资料，不代表本分支的发行包已复测，也不是车型支持清单；本分支维护者的设备记录见上方实测组合和[日期记录](docs/CARWITH-ENTRY-FINDINGS.md)。

- **手机端**：[HyperOS OS1–OS4 出流矩阵](docs/screenshots/carwith-hyperos-carlife-matrix-2026-11-04.png) 记录模拟器上 CarWith 能否持续输出视频，不验证车机解码、声音或触控。
- **台架**：可在另一台 Android 设备上运行 [DiPlay](https://github.com/shihabal3amri/DiPlay)，或在 Windows 上运行 [WinPlay](https://github.com/Roylyl/WinPlay)。参考 [DiPlay 照片](docs/screenshots/diplay-carwith-photo.jpg) 和 [WinPlay 截图](docs/screenshots/winplay-1.2.4-video-output.png)。
- **实车**：2022 款奇瑞艾瑞泽 8 有手动无线连接记录。[仪表盘](docs/screenshots/chery-arrizo8-2026-10-31-1237-redacted.png)和[导航画面](docs/screenshots/chery-arrizo8-2026-10-31-1305-redacted.png)是经 AI 辅助脱敏的实拍裁图，不能单独证明音频、触控或运行时长。

更多资料：[按日期查看设备记录](docs/CARWITH-ENTRY-FINDINGS.md) · [车机适配覆盖表](docs/VEHICLE-COVERAGE.md) · [自动连接验证](docs/AUTO-CONNECT.md)

## 愿景与架构

适配先看接收端声明的能力和连接时的实际行为，再决定是否需要车型专用规则。例如，手机发出了视频帧，不等于车机已经显示画面；
因此检测向导需要用户确认结果，才会保存可复用的配置。详见[接收端兼容策略](docs/RECEIVER-COMPATIBILITY.md)。

![CarWith 经本机 CarLife 传入音视频，mcarplay 经蓝牙 iAP2 建连、Wi-Fi 和 AirPlay 发送媒体，并将触控回传给 CarWith。](docs/diagrams/architecture.zh-CN.svg)

项目只有一个 Gradle 模块 `app`。主要代码位于 [com/mcarplay/app](app/src/main/java/com/mcarplay/app/)：

| 职责 | 代码与依赖 |
| --- | --- |
| 画面来源 | `carlife/` 读取 CarWith 的 H.264 和 PCM，并通过 JmDNS 发布 EasyConn 服务；`ui/car/` 借助 Shizuku 运行自绘界面。 |
| 连接与适配 | `SessionController.kt`、`session/` 协调连接尝试；`compat/` 根据接收端信息选择策略。 |
| 无线传输 | `bt/`、`iap2/` 负责蓝牙协商；`net/` 使用 Android 网络服务发现；`airplay/` 借助 Bouncy Castle 完成配对和加密。 |
| 媒体与输入 | `video/`、`audio/` 处理视频和声音；`input/` 映射车机触控与按键。 |
| 诊断与升级 | `diagnostics/` 记录连接阶段并生成报告；`update/` 查询本仓库的版本并校验 APK。 |

开发参考：[架构设计](docs/ARCHITECTURE-REFACTOR.md) · [实现记录](IMPLEMENTATION_PLAN.md) · [贡献规范](AGENTS.md)

## 本地构建

准备 JDK 21、Android SDK Platform 35 和 Build Tools 35.0.0。设置 `ANDROID_HOME`，或在不提交的 `local.properties` 中配置 `sdk.dir`。

```bash
git clone https://github.com/wxwuming/mcarplay_compatible.git
cd mcarplay_compatible
./gradlew :app:assembleStandardDebug
```

Windows PowerShell 使用 `./gradlew.bat :app:assembleStandardDebug`。输出文件为 `app/build/outputs/apk/standard/debug/app-standard-debug.apk`。
`standard` 是常规版本，`remote` 仅用于开发调试。提交 PR 前在本地运行 Gradle 检查：

```bash
./gradlew spotlessCheck :app:testStandardDebugUnitTest \
  :app:lintStandardDebug :app:assembleStandardDebug \
  :app:testRemoteDebugUnitTest --tests 'com.mcarplay.app.bridge.*' --tests 'com.mcarplay.app.usb.*'
```

`main` 只接受 PR 合并，不允许直接推送。正式签名、标签和手动发布流程见 [GitHub 构建与发布指南](docs/GITHUB_SETUP.md)。发布后续版本时需沿用同一签名密钥。

## 来源与许可

本分支从 [wangxso/mcarplay 的提交 `a9faadf`](https://github.com/wangxso/mcarplay/commit/a9faadf9c3f0745e0c98c271006878ad3456df0d) 开始独立维护，
原项目源自 [CarDeck](https://github.com/shaonialife/cardeck)。[查看本分支相对该提交的改动](https://github.com/wxwuming/mcarplay_compatible/compare/a9faadf9c3f0745e0c98c271006878ad3456df0d...main)。

感谢上游作者、贡献者和提供测试记录的用户。源码遵循 [MIT 许可证](LICENSE)，保留[上游声明](NOTICE)及[第三方依赖和许可说明](THIRD_PARTY_NOTICES.md)。

本项目未经 MFi 认证，与 Apple、小米及汽车厂商无隶属关系。使用前请阅读[免责声明](DISCLAIMER.md)。
