# 小布捷径 (BreenoShortcut)

> **ColorOS / 一加 / OPPO 小布语音口令拦截器**：保留原生低功耗“小布小布”唤醒与小布完整能力，语音识别命中口令时快速触发米家场景、微信小程序、支付宝扫一扫等任意桌面固定快捷方式，无需 Home Assistant / Tasker。

---

## 核心特性

- **毫秒级触发任意桌面快捷方式**：支持米家智能场景、微信小程序快捷方式（门禁/点餐）、支付宝/微信收付款/扫一扫、系统应用捷径等所有支持固定到桌面的 `Pinned Shortcut`。
- **完整保留原生小布**：只在命中你配置的语音口令时介入；其余查天气、闲聊、设闹钟等对话完全不受影响。
- **优雅退出小布悬浮窗**：触发后调用悬浮窗根容器 `performClick()`，由小布客户端下发官方 `Nlp.CancelRecord`（服务端返回 `CancelResponse`），正常退出悬浮窗而不杀小布进程。
- **系统桌面托管播报，抗墓碑冻结**：触发后可选播放“好的，完成”等自定义反馈语音（支持 `{label}` 占位符与单条规则独立播报/静音 `-`），TTS 放在系统桌面进程内执行，免疫 ColorOS Hans 墓碑冻结。
- **零混淆硬编码，极强抗升级能力**：所有 Hook 仅依赖 Android Framework API（`View.setOnClickListener`、`TextView.setText`、`LauncherApps`）、带 `@PayloadName` 的服务端协议模型与未混淆 SDK 类，不硬编码混淆短名。
- **开箱即用的可视化配置页**：
  - 顶部作用域自检卡片（自动检测系统桌面 & 小布助手连接状态，未就绪给出引导）；
  - 首次使用自动扫描桌面快捷方式并弹窗勾选导入（默认不预选，由用户自由挑选）；
  - 支持「从桌面导入」（未添加项置顶，已添加项排后并支持再次勾选新增规则）、配置 JSON 导入/导出。

---

## 运行环境

- 已 Root 且安装 **Vector / 新版 LSPosed**（`libxposed` API 101+，推荐 [Vector](https://github.com/JingMatrix/Vector)）的 ColorOS / OPPO / 一加设备（已在一加 13 · ColorOS 16 / Android 16 实测）。
- 系统内置 **小布助手**（`com.heytap.speechassist`）与 **系统桌面**（`com.android.launcher`）。

---

## 安装与使用

1. 安装 **小布捷径 (`BreenoShortcut`)** APK；
2. 打开 LSPosed / Vector 管理器，启用本模块，并在作用域（Scope）中同时勾选：
   - **系统桌面**（`com.android.launcher`，若列表里找不到，请在管理器中开启显示系统应用）
   - **小布助手**（`com.heytap.speechassist`）
3. 强行停止并重启「系统桌面」与「小布助手」（或直接重启一次手机）；
4. 先在 **米家 App**（智能 → 场景 → 右上角 `···` → 添加到桌面）或微信小程序中，把想语音触发的功能添加到手机桌面；
5. 打开 **小布捷径**：
   - 确认顶部卡片显示 **系统桌面：已连接** 与 **小布助手：已连接**；
   - 根据弹窗勾选需要语音触发的桌面快捷方式即可直接喊“小布小布 → 开灯 / 关灯”测试！

---

## 常见问题

<details>
<summary><b>1. 为什么打开后一直显示“系统桌面：未连接”？</b></summary>

- 请确认在 LSPosed / Vector 中**同时**勾选了 `com.android.launcher` 和 `com.heytap.speechassist`，勾选后必须**强行停止或重启这两个应用**作用域才会生效。
</details>

<details>
<summary><b>2. 桌面快捷方式太多，不想一个个加规则怎么办？</b></summary>

- 可以在「高级设置与备份」里开启 **自动匹配全部桌面快捷方式**，之后无需手工维护列表，直接喊出桌面任意快捷方式的标题名称即可触发。
</details>

<details>
<summary><b>3. 偶尔出现说出长句子前缀被误截怎么办？</b></summary>

- 默认 **防误截延迟** 为 `0 ms`（见字立刻取消小布，彻底防止云端抢跑）。如果你经常说以触发词开头的长句子（例如“开灯之后提醒我……”），可在「高级设置与备份」中将延迟适当调整为 `150 ~ 300 ms`。
</details>

---

## 本地构建

```bash
git clone https://github.com/lylwo317/BreenoShortcut.git
cd BreenoShortcut
./gradlew assembleDebug
```

如需构建已签名的 Release 包，可通过环境变量传入签名信息后执行 `./gradlew assembleRelease`：

```bash
export KEYSTORE_PATH=/path/to/keystore.jks
export KEYSTORE_PASSWORD=your_store_pass
export KEY_ALIAS=your_alias
export KEY_PASSWORD=your_key_pass
./gradlew assembleRelease
```

---

## 开源协议

[MIT License](LICENSE)
