<div align="center">

# 小布捷径 · BreenoShortcut

**ColorOS / 一加 / OPPO 小布语音口令拦截器**

保留原生「小布小布」低功耗唤醒，语音命中口令时快速触发米家场景、微信小程序等任意桌面快捷方式。

[![Platform](https://img.shields.io/badge/Platform-ColorOS%2016%2B-3DDC84?logo=android&logoColor=white)](https://github.com/lylwo317/BreenoShortcut)
[![API](https://img.shields.io/badge/libxposed-API%20101%2B-4F46E5)](https://github.com/libxposed/api)
[![Release](https://img.shields.io/github/v/release/lylwo317/BreenoShortcut?include_prereleases&color=2563EB)](https://github.com/lylwo317/BreenoShortcut/releases)
[![License](https://img.shields.io/badge/License-MIT-F59E0B)](LICENSE)

[核心亮点](#核心亮点) · [运行环境](#运行环境) · [安装使用](#安装使用) · [常见问题](#常见问题) · [本地构建](#本地构建)

</div>

---

## 核心亮点

- **保留原生「小布小布」唤醒，零外挂依赖**：无需 Home Assistant、Tasker 或替换默认语音助手，直接用系统原生的低功耗唤醒触发自定义动作。
- **米家场景、微信小程序都能喊**：不依赖厂商开放 API 或智能家居桥接，只要能「添加到桌面」的快捷方式（米家手动场景、微信门禁 / 点餐小程序、支付宝扫一扫等）都可以语音直达。
- **只截口令，不影响正常用小布**：仅在语音悬浮窗命中已配置口令时介入；查天气、设闹钟、闲聊及全屏对话完全保持原生体验。
- **优雅退出，不杀小布进程**：命中后正常退出悬浮窗聆听，不影响下一次唤醒速度和稳定性。
- **稳定播报反馈，抗墓碑冻结**：支持执行后自定义语音回复（支持 `{label}` 占位符、单条规则独立播报或填 `-` 静音），在 ColorOS 后台管控下也能稳定播报。
- **支持桌面全局匹配**：既可以按需导入并给同一快捷方式绑定多条口令（英文自动忽略大小写），也可以一键开启直接喊出桌面任意快捷方式名称。

---

## 运行环境

| 项目 | 要求 |
| :--- | :--- |
| 系统 | **ColorOS 16+**（已在一加 13 · ColorOS 16 / Android 16 实测；其他 OPPO / 一加 / Realme ColorOS 16 机型理论通用，欢迎反馈） |
| Android 版本 | Android 16 实测（构建配置 `minSdk 31`，更低版本未测试） |
| 框架 | **Vector** 或新版 **LSPosed**（需支持 `libxposed` API 101+，推荐 [Vector](https://github.com/JingMatrix/Vector)） |
| 目标应用 | 系统桌面（`com.android.launcher`）、小布助手（`com.heytap.speechassist`） |

> [!NOTE]
> 本模块仅支持新版 `libxposed` API 101+ 框架，不再兼容旧版 API 93 LSPosed。

---

## 安装使用

1. 前往 [Releases](https://github.com/lylwo317/BreenoShortcut/releases) 下载并安装 **小布捷径** APK；
2. 打开 **Vector / 新版 LSPosed** 管理器，启用「小布捷径」模块（模块已声明 `staticScope=true`，作用域自动锁定为 **系统桌面** 与 **小布助手**，无需手动勾选其他应用）；
3. **重启一次手机**让模块生效；
4. 先在 **米家 App**（智能 → 场景 → 右上角 `···` → 添加到桌面）或微信小程序中，将常用功能添加到桌面；
5. 打开 **小布捷径**：
   - 确认顶部状态卡片显示 **系统桌面 已连接** 与 **小布助手 已连接**；
   - 在首次扫描弹窗（或点击 **从桌面导入**）中勾选需要语音触发的快捷方式，直接喊「小布小布 → 快捷方式名称（如米家场景名）」即可测试。

---

## 安全性说明

- **不 Hook 系统框架**：仅作用于系统桌面和小布助手，不会导致系统崩溃或卡米。
- **不收集数据**：联网权限仅用于检查 GitHub Releases 新版本。

---

## 常见问题

<details>
<summary><b>1. 为什么状态卡片显示「未连接」？</b></summary>

- 启用模块后，请**重启一次手机**让模块生效；
- 如果小布助手当前被系统冻结或未启动，唤醒一次小布后回到「小布捷径」点右上角刷新即可。
</details>

<details>
<summary><b>2. 如何在桌面上隐藏这些快捷方式图标？</b></summary>

- 可以在 ColorOS 桌面新建一个文件夹，把所有需要语音触发的快捷方式收纳进去并放到最后一屏，完全不影响匹配和触发。
</details>

<details>
<summary><b>3. 可以给同一个快捷方式绑定多条口令吗？</b></summary>

- 可以。点击某条规则的 **编辑**，用逗号分隔填写多条口令即可；已添加的快捷方式不会在「从桌面导入」中重复出现。
</details>

<details>
<summary><b>4. 「自动匹配全部桌面快捷方式」是什么？</b></summary>

- 在 **设置 → 拦截与匹配** 中开启后，即使没有把某个快捷方式导入规则列表，喊出它的桌面图标标题也会直接触发。由于可能增加聊天误触发概率，默认关闭。
</details>

---

## 本地构建

```bash
git clone https://github.com/lylwo317/BreenoShortcut.git
cd BreenoShortcut
./gradlew assembleDebug
```

如需构建已签名的 Release 包，可通过环境变量传入签名配置：

```bash
export KEYSTORE_PATH=/path/to/keystore.jks
export KEYSTORE_PASSWORD=your_store_password
export KEY_ALIAS=your_alias
export KEY_PASSWORD=your_key_password
./gradlew assembleRelease
```

> 也可以在项目根目录创建本地 `signing.properties`（已被 `.gitignore` 忽略）存放 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`。

---

## 支持作者

如果「小布捷径」替你省了几回手动点击，顺手点个 Star ⭐ 就挺开心啦；要是觉得特别顺手想请我喝杯咖啡，那我就提前谢谢老板～

<p align="center">
  <img src="docs/wechat_reward.jpg" width="240" alt="微信赞赏码" />
</p>

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
