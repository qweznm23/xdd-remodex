# Remodex Android 组件迁移清单（现行总表）

> 本文件只维护**当前有效**的组件落点、M3E 约定、基线索引与分卷目录，**不在文末追加批次流水**。
> 新增 Android UI / 组件 / 验收批次请写入当前活跃卷：[history/fix276-fix295.md](history/fix276-fix295.md)（单卷超过约 30 KB 或 150 行，或超出区间时封卷新开，并更新下方索引表）。

## 现行组件状态总表（截至 fix252）

| 界面与状态 | 当前入口 | 原生组件与现行约定（或领域保留理由） | 当前验证状态与遗留项 |
|---|---|---|---|
| 主题、色板与自定义字体 | `RemodexTheme`、`SessionTheme`、`ConversationColors`、`CustomFonts` | `MaterialExpressiveTheme` 提供色彩与字阶；默认暖灰阶（浅 `#F9F9F7`/`#F0EFEC`/`#FFFFFF`，深 `#151515`/`#0D0D0D`/`#20201F`），弹框内控件用 `composerToolColor()` + `0.75dp` `outlineVariant` 细边防与 `dialog` 底色融色；支持界面/正文自定义字体导入，代码沿用内置 JetBrains Mono | 颜色对与字体测试通过；真机大字体与 TalkBack 待专项核验 |
| 主壳与宽屏自适应 | `MainShell`、`ConversationHeader`、`RemodexTopAppBar` | `< 840dp` 使用 `ModalNavigationDrawer`，`>= 840dp` 切换常驻 `320dp` 侧栏 + 聊天双栏；顶栏用 `56dp` `TopAppBar` + 原生 `IconButton` 与进度指示器 | 模拟器与单测验证；宽屏/折叠屏实体机待验 |
| 会话侧栏与项目索引 | `SidebarScreen`、`SidebarThreadRow`、`SidebarNeedsYouFilter`、`ProjectIndex` | M3 `ListItem`、`Badge`、按需横向状态 `FilterChip`（等你处理/运行中/未读）；保留点击进入与长按菜单（含已读/未读、归档、永久删除），横滑交回抽屉原生手势 | 侧栏手势与单测通过；真机抽屉动效与 TalkBack 待验 |
| 输入栏与实时托盘家族 | `TurnComposerBar`、`ActiveTaskProgressBar`、`TurnConversationPaneAccessories`、`TurnSmartScrollNavigation`、`TurnConnectionRecovery` | `Surface` 大圆角 + 焦点描边，`48dp` 槽位与 `FilledIconButton`（停止用 `errorContainer/onErrorContainer`），草稿/光标/提及保留 `BasicTextField`；输入栏上方托盘（运行中状态/Step Plan Tray、排队草稿、后台任务、断线恢复）统一 `16dp` 边距、`14dp` 圆角、`dialog` 底色、`0.75dp` 细边，回底按钮配组合进出场动画 | 360dp 模拟器亮暗色截图与单测通过；真机大字体与 TalkBack 待验 |
| 模型选择器与胶囊滑块 | `ComposerModelSheet`、`TurnComposerUnifiedModelRuntimeChip`、`AntigravityAccountSection` | 统一双引擎（Codex / Antigravity）模型列表与品牌图标；引擎切换、推理强度、AGY 编排器与 Codex 快速模式共用 `SegmentedCapsuleSlider`（连续胶囊轨道 + `primary/onPrimary` 弹性滑块，支持点选与横滑） | 360dp 模拟器浅/深色逐图验收与单测通过；真机 TalkBack 待验 |
| 时间线、富文本、思考与步骤 | `TurnConversationPane`、`MessageList`、`TurnMarkdownBody`、`CodeBlockCard`、`ConversationMarkdownTable`、`LatexMathRenderer`、`TurnThinkingTimelineRow`、`AntigravityStepsCard`、`ToolExecutionCard` | Markdown（`org.commonmark`）、代码块（词法着色 + 恒定宽无回弹横向滚动）、表格（默认标准行 + 富文本）、LaTeX 公式与 diff 保留领域渲染；思考为无框旋转箭头披露行，运行中步骤收拢至输入栏上方托盘，历史步骤无框收拢 | Release 单测与模拟器流式/滚动验证通过；真机帧时间待验 |
| 底部弹框与高度档位体系 | `RemodexPopupChrome`、`ChatDetailSheet`、`WorkspaceTextFilePreviewDialog`、`GitRepoDiffBottomSheet`、`TurnUsageStatusSheet` | 全量底部弹框统一归口 `RemodexModalBottomSheet` + `RemodexSheetScaffold` 与 S/M/L 三档位（`0.40`/`0.64`/`0.88`）及纯下载/报错自然高度紧凑态，消除硬编码限高与半屏跳动 | 单元测试与模拟器验证通过；真机多尺寸手势待验 |
| 审批、问答与确认弹窗 | `PendingApprovalSheet`、`StructuredInputDialog`、`RemodexAlertDialog`、`ExternalLinkConfirmDialog` | 通用确认与问答沿用原生 `AlertDialog` 与单选语义；审批弹框区分 Browser/MCP/命令语义卡片并接入语法着色；外链与外部分享提供二次确认 | 单测与模拟器验证通过；真机与 TalkBack 待验 |
| 文件与媒体预览 | `MarkdownFilePreview`、`WorkspacePdfPreview`、`ArchivePreview`、`ConversationImageGallery`、`InteractivePageDialog`、`LocalhostPreviewSheet` | 文本/代码/Markdown/PDF（`PdfRenderer`）/ZIP/图片/GIF/HTML 与免公网 `localhost` 代理预览，统一走共享弹框或全屏预览壳，公网 Markdown 图片默认按需加载保护隐私 | 单测通过；真机 PDF 翻页缩放与 WebView 交互待验 |
| 设置、双账号与系统入口 | `SettingsScreen`、`AccountDetail`、`AuthManagementPanel`、`BiometricAppLock`、`NewChatTileService`、`VoiceChatTileService`、`NotificationActionReceiver` | M3 `ListItem` 与卡片分组，隔离展示 Codex / Antigravity 账号与额度，接入生物识别锁、通知栏直操与系统快捷磁贴 | 单测与构建校验通过；实体机磁贴/通知直操/生物识别待验 |

## 独立基线验证记录

保留框架工具链、依赖解析与组件审计三类独立验证档案：

- **构建工具与依赖升级基线**：[docs/android-m3e-framework-upgrade.md](../../../../docs/android-m3e-framework-upgrade.md)（AGP 9.3.3、内置 Kotlin 2.2.10、Compose BOM 2026.02.01、Material 3 1.5.0-alpha14 与首批模拟器回归）
- **组件静态审计基线**：[docs/android-component-audit-fix91.md](../../../../docs/android-component-audit-fix91.md)（fix90 → fix91 全量 Kotlin 控件/手势/自绘入口审计口径与逐点记录）
- **最新构建与发布基线**：截至 `0.1.7-ws-fix252`（`versionCode 269`），`make android-release`（Release 单测 1,321 项、`:app:lintVitalRelease`、R8 与签名校验）通过；**完整 `lintRelease`、实体手机大字体及 TalkBack 朗读**仍为长期未验收项。

## 历史批次验收分卷索引

| 分卷文件 | 覆盖区间 | 主要内容 | 状态 |
|---|---|---|---|
| [history/fix092-fix138.md](history/fix092-fix138.md) | `fix92`–`fix138`（2026-11） | 首批 M3E 迁移：输入栏、自定义字体、暖灰主题、活动详情、设置与授权页、更新弹窗 | 已封卷 |
| [history/fix139-fix184.md](history/fix139-fix184.md) | `fix139`–`fix184`（2026-11 ~ 12-04） | 抽屉滚动、统一草稿、附件/HTML/ZIP/GIF 预览、主机信息、授权编辑、历史按需回收 | 已封卷 |
| [history/fix185-fix210.md](history/fix185-fix210.md) | `fix185`–`fix210`（2026-12-07 ~ 12-10） | Antigravity 首版接入、双引擎额度与账号页、动态步骤卡、历史锚点与缓存修复 | 已封卷 |
| [history/fix211-fix219.md](history/fix211-fix219.md) | `fix211`–`fix219`（2026-12-10 ~ 12-12） | AGY 尾部窗口分页、新消息动效与流式跟底、原生 `turn/steer` 插话 | 已封卷 |
| [history/fix220-fix234.md](history/fix220-fix234.md) | `fix220`–`fix234`（2026-12-12 ~ 12-21） | 权限跟随服务端、归档删除、授权详情审计、Markdown 预览、按轮 Token、消息复制与分支 | 已封卷 |
| [history/fix235-fix244.md](history/fix235-fix244.md) | `fix235`–`fix244`（2026-12-22 ~ 12-23） | 底部弹框统一与三档位高度、`commonmark`/LaTeX/全链路着色、Batch E–G、侧栏手势与速度同步 | 已封卷 |
| [history/fix245-fix270.md](history/fix245-fix270.md) | `fix245`–`fix257`（2026-12-23） | 双引擎模型选择器与一体胶囊滑块、无框思考行、融合托盘、编辑撤销防死锁 | 已封卷 |
| [history/fix258-fix275.md](history/fix258-fix275.md) | `fix258`–`fix275`（2026-12-24 ~ 12-29） | 额度消歧与跑道胶囊、模型滑块与半屏快捷卡、新建会话重构、侧栏重设计、跨应用分享附件持久化 | 已封卷 |
| [history/fix276-fix295.md](history/fix276-fix295.md) | `fix276`–`fix295`（2026-12-29 起） | 会话侧栏搜索收回、滑块纯绘制去拖影与项目列表无框通透化 | **当前活跃卷** |
