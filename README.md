# Eta FJ

**简体中文** | [English](README_EN.md)

Eta FJ 是 [Mangi-11/Eta](https://github.com/Mangi-11/Eta) 的非官方 Android 二改版。本分支同步至上游提交 [`3dc41f20`](https://github.com/Mangi-11/Eta/commit/3dc41f20b51510322d10971285267c23f22bfae6)，支持 Android 14+ 的 ARM64 设备。

[Eta FJ Releases](https://github.com/FvcJier/Eta_FJ/releases) · [本地构建](#本地构建) · [设备与权限](docs/ROOTLESS_SUPPORT.md)

## 二改内容

- **聊天附件**　最近图片多选、长按排序，支持拍照和添加文件、文件夹或路径。
- **多图浏览**　聊天多图叠卡、横滑切换与原地展开。
- **搜图**　维基共享资源和 Pixiv 图源，支持叠卡预览与查看出处。
- **生图**　按选中结果继续改图、修改提示词后重跑、全屏对比原图。
- **会话**　历史搜索定位到消息，改进会话统计弹层布局。
- **模型与服务商**　一键批量测速、连接故障提示，以及 USA-零和元衡余额查询。
- **独立安装**　Eta FJ 可与原版 Eta 并存。

### v4.1 新增

- **聊天体验**　换模型重答仅作用于所选回复，可用纯色、预设或个人照片作为聊天壁纸，并调整模糊度和卡片透明度。主设置列表精简为文字入口。

- **模型可靠性**　备用模型故障转移链、OpenAI 侧稳定提示缓存键、工具结果优先的分层压缩。
- **用量与预算**　按服务商与模型的花费台账、单价覆盖、日/月预算上限（提醒或拦截）。
- **长期记忆**　结构化记忆事实库、对话后自动提取与确认、本地 BM25 检索。
- **会话组织**　文件夹、标签、归档与批量操作，引用回复、消息内关键词高亮及消息多选删除。
- **备份与导出**　口令加密备份、按域选择性导出、单会话 HTML 导出。
- **多模态附件**　视频附件（原生上传或本地抽帧）、PDF 与 Office 文档预解析。
- **安全与入口**　应用锁、外发域名确认、桌面快捷方式、快捷设置磁贴与小组件。
- **语音**　可选唤醒词监听，默认关闭。

本次同步还带来可折叠项目及工作目录、模型级协议与端点配置、本地 MCP 服务、界面缩放，以及 Android 平板和横屏适配。

## 上游功能

**大模型时代的 Android 系统级 AI 助手与移动设备 Agent。**

**Eta** 是面向手机与移动设备设计的 AI Agent，结合了 [Codex](https://openai.com/codex/) 这类 Coding Agent 的自主规划与执行能力，以及[豆包手机助手](https://o.doubao.com/)的跨应用 GUI 操作体验。

Eta 对标手机厂商预装的一方系统助手，围绕 Android 系统服务、厂商 ROM 与个人数据做了深度适配，**目标是做出大模型时代真正的 AI 手机体验**：

- **全方位的手机个人上下文**：直连系统与厂商底层数据及**小布记忆**（含一键闪记或收藏的小红书、抖音、B站图文与视频摘要），按需检索通知、短信验证码、通话、相册（文字与画面搜图）、录音摘要、便签、健康、剪贴板、聊天图片，以及账单收支、行程与外卖快递订单等等。
- **系统与一方应用原生操作**：直接调用 Android API 与一方应用原生接口读写日历日程、管理闹钟与计时器、操作便签并控制各类系统开关；跨应用任务可在后台受信任**虚拟屏**静默执行。
- **原生数字助理与系统入口**：将系统默认数字助理切换为 Eta 后，长按电源键即可带屏直唤（早期曾通过 Xposed 接管小布助手与超级小爱，现已演进为原生数字助理），支持 Android 16+ 实时活动（Live Updates / 流体云），并在适配 ROM 上支持电源键路由（唤起 Eta 或 Gemini）与解锁 Google 一圈即搜。
- **完整的 Agent Runtime 与扩展**：独立实现 Agent Runtime 与 Agent Loop，内置并发 Subagent、定时任务、移动端 PTY 终端与 Linux、AI 生图、长期记忆、Skills、MCP 与酒馆角色陪伴。

支持自备 **API Key（BYOK）** 及 **Codex（ChatGPT）/ Grok 订阅登录**，模型由你自由选择。支持 **Android 14+** 设备，不限品牌，基础功能免 Root；Root 与 LSPosed 可进一步解锁后台虚拟屏、深层个人上下文与系统入口增强。

## 你可以直接对 Eta 说

- **电源键看屏问答与当前页代办** — *长按电源键直接针对当前屏幕提问，或让 Eta 原地帮你填表单信息、写外卖好评并提交等。*
- **真机玩机与模块制作** — *“检查我这台手机当前的系统环境和配置，帮我写一个 Magisk 模块，打包好直接刷入。”*
- **手机疑难杂症与排错分析** — *遇到异常耗电、通知不响、权限冲突或 App 闪退等手机疑难杂症，直接让 Eta 查系统状态、抓最近的 logcat 日志或分析安装包，快速定位并处理。*
- **手机上自由 Vibe Coding** — *随时随地在完整 Linux 环境与 Android 自身 Root Shell 里写代码、建项目、拉仓库、跑测试，或在触控 PTY 终端里直接运行 Claude Code、Codex；开发 Android 应用或系统模块时，还能直接查看真机状态、系统底层并反编译系统组件，贴着真实环境开发调试。*
- **打通小布记忆与个人数据** — *“翻一下我小布记忆里一键闪记或收藏的小红书攻略、抖音视频摘要、账单和机票订单，整理成下周出行计划写进日历，再定好出发当天的闹钟。”*
- **后台静默跨应用办事** — *在新装或不常用的 App 里省去翻菜单的麻烦——例如“去机票软件里帮我找到换座位并选个靠窗位置，我在看视频别打扰我，到确认页再交给我”。*
- **定时值守与多路调研** — *“每天早上 8 点整理昨天的通知和今日日程，有重要变化再提醒我；或者同时开几个 Subagent 并行调研资料。”*
- **情感陪伴与角色互动** — *创建专属角色或导入酒馆（SillyTavern）角色卡，在世界书与独立剧情记忆中日常陪伴；结合手机里全方位的个人上下文，角色更懂你的日常，也能直接帮你查日程、定闹钟、操作手机。*

## 界面预览

| 原生电源键全局唤醒 | 后台虚拟屏运行 | 虚拟屏实时预览与接管 |
| :---: | :---: | :---: |
| ![原生电源键全局唤醒](docs/Screenshots/assistant_wake.jpg) | ![后台虚拟屏运行](docs/Screenshots/virtual_display_capsule.jpg) | ![虚拟屏实时预览与接管](docs/Screenshots/virtual_display_preview.jpg) |

| 全方位个人上下文 | 手机端 Vibe Coding | 触控 PTY 终端 |
| :---: | :---: | :---: |
| ![全方位个人上下文](docs/Screenshots/personal_context.jpg) | ![手机端 Vibe Coding](docs/Screenshots/vibe_coding.jpg) | ![触控 PTY 终端](docs/Screenshots/terminal_tui.jpg) |

| 设置 | 接管小布（历史演示） | 角色与情感陪伴 |
| :---: | :---: | :---: |
| ![设置](docs/Screenshots/settings.jpg) | ![接管小布（历史演示）](docs/Screenshots/chat_breeno_analysis.jpg) | ![角色与情感陪伴](docs/Screenshots/characters.jpg) |

## 核心能力

### 系统级助手与个人生态

- **全方位个人上下文**：按需检索通知历史、日历、位置、短信验证码、通话与通讯录、相册（文字 OCR 与画面搜图）、录音、剪贴板、健康汇总与聊天图片；ColorOS 上更直接打通**小布记忆**与 **ColorOS 聚合搜索服务（DMP）**，将平时一键闪记或收藏的小红书 / 抖音 / B站图文与视频摘要、随口记灵感、记忆合集、账单、行程、外卖快递、便签、录音摘要及收藏地点，全部开放给你自选的大模型调用。
- **系统与一方原生操作**：直接调用 Android 与一方应用原生接口读写日历、管理闹钟与计时器、操作便签，并控制亮度、音量、勿扰、手电筒、Wi-Fi、蓝牙、热点、NFC、应用冻结等系统能力。
- **原生数字助理与系统入口**：设为系统默认数字助理即可长按电源键带屏直唤（早期曾通过 Xposed 接管小布与超级小爱，现已演进为原生方案）；支持 Android 16+ 实时活动（Live Updates / 流体云 / 超级岛）、聊天长按语音输入（千问 / 豆包 / MiMo / DeepSeek）与多引擎播报；适配 ROM 支持长按电源键路由（唤起 Eta、Gemini 或系统默认助手，并自动校正默认助理）与解锁 Google 一圈即搜（手势条长按 / 双指识屏）。
- **GUI 与后台虚拟屏**：结合无障碍与原图视觉跨应用操作；支持主屏原地接管，具备 Root 或 LSPosed 时跨应用任务默认在后台受信任虚拟屏静默运行，顶部胶囊内置实时微缩预览与随时接管，到达收银台或二维码页时一键移交主屏。

### 自主编排与移动工具箱

- **并发 Subagent**：在隔离上下文中并行派发多个子任务，支持只读沙箱、继承父对话缓存前缀的 `fork` 派生与跨轮次续接，可指定轻量快速模型并行检索与编码执行，并在聊天中实时检视或单独停止。
- **定时任务**：支持单次、周期与 Cron 后台自动运行，支持仅在有变化时提醒或静默归档，对话中即可让 Eta 创建与管理。
- **移动端终端、Linux 与 Vibe Coding**：具备与桌面端 Coding Agent 同样完整的读写文件、代码编辑、搜索与命令执行能力，搭配 Alpine / Debian 完整 Linux 环境（免 Root PRoot / Root chroot），可在手机上自由写代码、做项目；同时提供为移动触控设备独立重新设计实现的 PTY 控制台，可直接运行 Claude Code、Codex 等 TUI，并支持后台常驻任务与文件管理。
- **网页浏览与 AI 生图**：提供网页搜索与可随时接管的内置浏览器；原生接入 Gemini、OpenAI、xAI、豆包、通义千问、硅基流动六大渠道文生图与图生图，聊天内直接出图并归档画廊。

### 模型、扩展与交互体验

- **模型生态**：支持 OpenAI（Chat Completions / Responses）、Anthropic、Gemini（含 Google Cloud Vertex AI）协议；内置 12 家主流服务商，支持自定义服务、`models.dev` 目录导入及 **Codex（ChatGPT）/ Grok 订阅登录**。
- **情感陪伴与酒馆生态**：支持创建角色并兼容酒馆（SillyTavern）生态，支持 PNG / JSON 角色卡导入导出、用户人设、内嵌世界书、独立剧情记忆与回复原位编辑重生成；角色会话同样可结合手机个人上下文并调用工具，兼顾情感陪伴与实际办事。
- **记忆与扩展**：支持 `MEMORY.md` 长期记忆、GitHub / ZIP 安装 Skills 与 Streamable HTTP MCP 远程工具。
- **日常体验**：支持运行中排队与实时插话（Steer）、对话分支、原生 LaTeX 数学公式渲染、基于 **Miuix** 的原生质感界面与简/繁/英三语界面。

## Eta 的定位

目前的手机端 AI 工具大致走向两个方向：

- **手机厂商预装的系统助手**拥有电源键入口、一方接口与私有数据生态，但模型和扩展能力相对封闭，通常绑定自家模型与预设场景。
- **常见第三方移动 Agent**在模型自由度、Linux 沙盒、Skills 与标准系统权限上已经很成熟，但大多停留在通用接口与独立 App 形态，较少深入 Android 系统底层、厂商 ROM 生态与系统级入口。

**Eta 试图把这两边打通**：一方面保留自由模型与完整 Agent 能力（并发 Subagent、定时任务、触控 PTY 终端与 Linux、AI 生图、Skills、MCP 与酒馆陪伴）；另一方面围绕 Android 系统服务、一方应用与厂商 ROM 做深度适配，将原生数字助理入口、后台受信任虚拟屏、全方位个人上下文与 Root 级真机控制真正接进同一个 Runtime。

> 想了解项目背后的思考、手机 AI 生态边界与长期愿景，欢迎阅读：[《为什么做 Eta》](docs/WHY_ETA.md)。

## 权限与设备支持

- **普通设备（免 Root）**：完整对话与模型、情感陪伴与酒馆角色卡、AI 生图、Subagent、定时任务、记忆 / Skills / MCP、网页与浏览器、普通终端与 PRoot Linux、日历 / 通知 / 位置 / 应用使用统计、主屏 GUI Agent、Eta 原生数字助理。
- **Root 设备**：后台虚拟屏、系统开关与一方应用原生操作（闹钟管理 / 便签等）、应用管理、深层个人上下文（短信 / 通话 / 相册搜图 / 健康 / 聊天图片等）、Root Shell & chroot。
- **LSPosed + 适配 ROM**：后台虚拟屏、ColorOS / HyperOS 电源键路由（唤起 Eta 或 Gemini）、小布记忆直连查询、解锁 Google 一圈即搜（手势条长按 / 双指识屏）。

完整权限与机型说明见 [设备支持与权限边界](docs/ROOTLESS_SUPPORT.md)。

## 快速开始

公开签名 APK 可在 [Eta FJ Releases](https://github.com/FvcJier/Eta_FJ/releases) 下载。公开版包名为 `io.github.fvcjier.etafj`，可与原版并存，原版数据不会自动迁移。

1. 安装 Eta FJ 后，在「模型提供商」配置 API Key（或登录 Codex / Grok 订阅）并添加模型。
2. 打开「权限管理」页面按需授予系统与工具权限，并在系统中为 Eta 开启自启动与后台锁定。
3. （可选）进入「Linux 工具环境」安装发行版与常用工具。
4. （可选，Root / LSPosed 设备）授予 Eta Root 权限，并在 LSPosed 管理器中激活 Eta 模块、勾选对应作用域后重启手机。

> **隐私提示**：任务所需的上下文、图片与工具结果会发送至你配置的模型服务；敏感工具与 MCP 的原始结果不会写入本地聊天记录，并支持对话导出与整库备份迁移。

模型服务、图片搜索和第三方工具各有独立的数据处理方式。请为远程 API 使用 HTTPS。应用保留手动配置 HTTP 本地网关的能力，HTTP 连接上的凭据与内容会明文传输。导出的备份为 JSON，可能包含 API Key，请妥善保管。

## 更多文档

- [为什么做 Eta](docs/WHY_ETA.md)：项目初衷、手机 AI 生态观察与 Agentic OS 展望
- [设备支持与权限边界](docs/ROOTLESS_SUPPORT.md)：免 Root / Root / LSPosed 能力范围与后台说明
- [技术实现](docs/TECHNICAL.md)：设备工具、个人数据检索、浏览器、终端与系统集成
- [Agent Runtime](docs/AGENT_RUNTIME.md)：Agent Loop、Provider、Steer、文件工具与断线恢复
- [语音配置](docs/VOICE.md)：在线语音识别与语音播报配置
- [角色功能](docs/CHARACTERS.md)：酒馆角色卡兼容、世界书与独立记忆
- [HyperOS 系统入口](docs/HYPEROS_SYSTEM_ENTRY.md)：HyperOS 电源键与一圈即搜适配说明
- [终端原生组件](docs/TERMINAL_NATIVE.md)：PTY 与 PRoot 原生组件构建方式

## 本地构建

使用 JDK 25、Android SDK Platform 37.2 和项目自带的 Gradle Wrapper。通过 `ANDROID_HOME` 或本地 `local.properties` 指定 SDK 路径。

```sh
./gradlew :app:assembleDebug
```

Windows 可运行 `gradlew.bat :app:assembleDebug`。调试 APK 输出到 `app/build/outputs/apk/debug/`。CI 在 Linux 上运行 `:app:testDebugUnitTest` 和 `:app:lintDebug`，其中部分测试依赖 POSIX 工具和文件权限。

## 参考与致谢

- [Pi Coding Agent](https://github.com/earendil-works/pi)：Eta Agent Runtime 的核心参考，包括 Agent Loop、Tool Calling、steering 与 transcript 状态管理。
- [OmniBot](https://github.com/omnimind-ai/OmniBot)：Android AI Agent 方向的参考项目。
- [libxposed API](https://github.com/libxposed/api)：现代 Xposed API。
- [Miuix](https://github.com/compose-miuix-ui/miuix)：UI 组件库。

## 许可证

Copyright © 2026 [蛮吉 (Mangi-11)](https://github.com/Mangi-11)

本项目按 GPL-3.0 分发。详见 [LICENSE](LICENSE) 和[第三方许可声明](docs/THIRD_PARTY_NOTICES.md)。

<sub>社区：<a href="https://linux.do">LINUX DO</a></sub>
