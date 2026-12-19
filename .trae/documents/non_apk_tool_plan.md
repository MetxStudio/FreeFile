# FreeFile 非 APK 工具 · 一比一实现计划

> 依据：`feature_blueprint_implementation.md`（100 项 F01–F100）
> 目标：**除 APK 逆向工具外，其余功能全部落地，一项不缺**
> 状态标记：⬜ 未开始 / 🟨 进行中 / ✅ 已完成 / 🟦 引擎已具备，仅需入口

---

## 0. 范围界定（重要）

按用户要求「除了 APK 工具外其余工具功能一比一完成」，将原清单 100 项划分为：

### 在范围内：51 项

| 板块 | 项数 | 编号 |
| --- | --- | --- |
| C1 文件系统与存储访问 | 7 | F08 F65 F66 F68 F69 F72 F99 |
| C2 归档、转换与对比（通用部分） | 3 | F31 F67 F82 |
| C3 网络、远程与下载 | 4 | F41 F70 F83 F100 |
| C4 通用查看器与编辑器 | 13 | F06 F20 F25 F39 F40 F58 F61 F74 F77 F78 F84 F90 F91 |
| C6 资源/XML/SO 中的 **SO 部分** | 4 | F09 F75 F79 F81 |
| C7 媒体处理与播放 | 7 | F07 F59 F87 F92 F96 F97 F98 |
| C8 文档与电子书 | 2 | F53 F95 |
| C9 安全与密码工具 | 3 | F12 F93 F94 |
| C10 系统与设备工具 | 8 | F51 F52 F63 F64 F73 F85 F86 F89 |
| **合计** | **51** | — |

### 不在范围内：49 项（APK / DEX / 资源逆向域）

- **C5 全部 37 项**：F01–F04、F10、F11、F13、F14、F16–F19、F21–F28、F32–F38、F42、F44–F46、F49、F50、F54、F57、F76、F80、F88
- **C6 资源/XML/res 类 8 项**：F05、F15、F29、F43、F48、F55、F60、F71
- **C2 中 APK 专属 4 项**：F30（Dex 对比）、F47（Apks/Xapk→Apk）、F56（Apk/Manifest 对比）、F62（APK 数据复用优化）

> 说明：SO（ELF）工具不依赖 APK 容器，属独立格式分析，保留在范围内（F09/F75/F79/F81），放在最后一批交付。

---

## 1. 统一实现规范（所有新工具必须遵守）

1. **单模块 + 统一宿主**：不新增 Gradle module；工具 = `ToolDef` 数据 + `ToolHostActivity` 内的 `Compose Screen`，不逐个新建 Activity。
2. **单一注册源**：每域文件导出 `val xxxTools: List<ToolDef>` → `ToolCatalog.all` 汇总 → `ToolRegistry` 自动生成托盘条目；工具名/描述用中文字面量，避免资源缺失。
3. **文件访问**：一律经 `EngineSelector.select(path)` 取 `FileEngine`，不直接 `java.io.File`（本地兜底除外）；写完成后 `FileChangeBus.notify(dir)`。
4. **入口参数**：`EXTRA_FILE_PATH` / `EXTRA_FILE_PATHS`（与既有工具一致），支持从「打开方式」路由。
5. **长任务**：走协程 + 进度状态；耗时 > 3s 的操作在 IO 线程，UI 显示进度或至少 loading。
6. **大文件**：禁止全量读入（> 8MB 走流式 / 分块 / 虚拟列表）。
7. **失败不破坏原文件**：读→临时文件→原子替换。
8. **不新增运行时权限**，除非功能必需（如相机扫描、无障碍、MediaProjection），且必须做「不可用时降级提示」。

---

## 2. 复用底座（现状盘点）

| 能力 | 现状 | 位置 |
| --- | --- | --- |
| 文件引擎 | ✅ Local / Shell(su+Shizuku) / Archive / Remote | `vfs/` |
| 引擎选择 | ✅ 含模式切换与缓存 | `vfs/EngineSelector.kt` |
| 文件变更通知 | ✅ | `operations/FileChangeBus.kt` |
| 压缩/解压（含 lz4/zstd/7z/rar） | ✅ | `tools/unzip/CompressionEngine.kt`、`operations/ArchiveExtractor.kt` |
| 编码探测 | ✅ juniversalchardet 已引入 | `build.gradle.kts` |
| 代码编辑器内核 | ✅ sora-editor 0.23.4 已引入 | `build.gradle.kts` |
| PDF 工具库 | ✅ PDFBox-Android 已引入 | `build.gradle.kts` |
| 二维码 | ✅ ZXing core 已引入 | `build.gradle.kts` |
| 媒体播放 | ✅ Media3 ExoPlayer + Session | `ui/media/` |
| 终端 | ✅ Termux PTY | `terminal/`、`ui/TerminalActivity.kt` |
| 局域网快传 | 🟡 有 HTTP + mDNS，缺网页端/二维码 | `share/ShareServer.kt` |
| 工具箱 UI 组件 | ❌ 无统一 Scaffold / 文件选择器 | 需新建 |

**需新建底座**：`tools/kit/`（ToolScaffold、VFS 文件选择器、结果面板、选项面板、IO 工具）。

---

## 3. 交付阶段与详细清单

### 阶段 A：公共底座（前置，必须先做）

| 编号 | 内容 | 产出文件 | 状态 |
| --- | --- | --- | --- |
| A1 | 工具页骨架 `ToolScaffold`（标题栏/返回/动作区/内容区/snackbar） | `tools/kit/ToolScaffold.kt` | ✅ |
| A2 | VFS 文件/目录选择器（`FileEngine` 浏览、多选、新建目录） | `tools/kit/ToolFilePicker.kt` | ✅ |
| A3 | 结果面板 / 选项行 / 进度区 / 通用按钮 | `tools/kit/ToolWidgets.kt` | ✅ |
| A4 | 工具 IO：`readPrefix`、编码探测读文本、原子写、临时目录 | `tools/kit/ToolIo.kt` | ✅ |
| A5 | 字符串资源文件 `values/nonapk_tools_strings.xml` | `res/values/` | ✅（工具名改为中文字面量，避免资源缺失） |

**验收**：任一工具页可直接复用骨架；选择器能浏览本地/root 目录并返回路径；构建通过。

---

### 阶段 B：C1 文件系统与存储访问（7 项）· 优先级最高

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F08 | 文件夹 GBK↔UTF-8 转码 | `tools/storage/StorageTools.kt`：扫描→清单确认→逐文件探测/转码→原子替换 | ✅ |
| F65 | Shizuku 访问 Android/data | `tools/storage/StorageTools.kt`：Shizuku 状态检测、`Android/data` 快捷入口、分步引导 | ✅ |
| F66 | 文件夹对比 | `tools/compare/CompareTools.kt`：双引擎遍历、元数据差异、双栏列表 + 统计 | ✅ |
| F68 | 文本批量合并 | `tools/storage/StorageTools.kt`：多选排序、分隔符、编码、流式追加 | ✅ |
| F69 | 终端模拟器 | ✅ 已有，补托盘入口（已存在 terminal 条目，无需改动） | ✅ |
| F72 | ROOT 授权访问 | `tools/storage/StorageTools.kt`：Root/Shizuku/Local 模式切换 + `su -c id` 探测 + 引导 | ✅ |
| F99 | 默认打开方式 | `data/settings/default open map` + `ui/OpenWithActivity` 接入 + 设置页管理 | ⬜ |

---

### 阶段 C：C9 安全与密码 + C2 通用对比/压缩（6 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F12 | 字符串转换工具箱 | `tools/security/SecurityTools.kt`：Base64/URL/Hex/Unicode/HTML 实体/哈希/时间戳/UUID | ✅ |
| F93 | 二维码/条码 | `tools/security/SecurityTools.kt`：生成（文本/URL/WiFi/vCard）+ 图片识别 | ✅ |
| F94 | 密码箱 | `tools/security/SecurityTools.kt`：编码/古典密码/对称/哈希/TOTP/JWT/PEM | ✅ |
| F31 | 文本文件对比 | `tools/compare/CompareTools.kt`：行级 diff、双栏、字符级高亮、忽略空白 | ✅ |
| F82 | 十六进制对比 | `tools/compare/CompareTools.kt`：分块读取、差异区间、偏移导航 | ✅ |
| F67 | 多压缩格式 | 🟦 引擎已支持 lz4/zstd/7z/tar/xz；补「格式选择」独立入口 | 🟨 |

---

### 阶段 D：C4 通用查看器与编辑器（13 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F06 | PDF 合并/分割/加密/解密/删页/提取 | `tools/viewer/PdfTools.kt`（PDFBox） | ✅ |
| F20 | XML 格式化 | `tools/viewer/TextFormatTools.kt`：格式化/压缩/校验 | ✅ |
| F25 | 语法高亮编辑器 | `tools/viewer/ViewerTools.kt`：跳转内置 sora-editor（smali/java/xml/json/md/properties） | ✅ |
| F39 | SVG ↔ VectorDrawable | `tools/viewer/SvgTools.kt`：路径/图形/填充转换 + Compose 预览 | ✅ |
| F40 | JSON 工具 | `tools/viewer/TextFormatTools.kt`：树形/格式化/压缩/校验/转义/JSON↔XML | ✅ |
| F58 | 字体预览 | `tools/viewer/FontPreview.kt`：Typeface 渲染 + sfnt 元数据 | ✅ |
| F61 | Hex 编辑器 | `tools/viewer/HexEditorScreen.kt`：虚拟列表 + 查找/跳转 + 字节编辑 | ✅ |
| F74 | 数据库编辑器 | `tools/viewer/DbEditor.kt`：副本读写 + 表格分页 + SQL | ✅ |
| F77 | Markdown 预览 | `tools/viewer/MarkdownViewer.kt`：自研轻量渲染（不引 Markwon） | ✅ |
| F78 | HTML 预览 | `tools/viewer/ViewerTools.kt`：复用 `WebViewerActivity` 本地渲染入口 | ✅ |
| F84 | 点九编辑器 | ✅ 已有 | ✅ |
| F90 | OFD 预览 | `tools/viewer/OfdViewer.kt`：zip+XML 解析 → Canvas 渲染 | ✅ |
| F91 | Office 预览 | `tools/viewer/OfficeViewer.kt`：docx/xlsx/pptx 轻量解析 → 文本 | ✅ |

---

### 阶段 E：C7 媒体处理与播放（7 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F07 | 视频转码/剪切/提取 | `tools/media/VideoToolActivity`：优先 ffmpeg-kit；不可用降级 MediaCodec 提取音频/裁剪 | ⬜ |
| F59 | 音乐播放器 | `tools/media/MusicPlayerActivity`：Media3 + MediaSessionService + 迷你条 | ⬜ |
| F87 | 流媒体播放 + 投屏 | `tools/media/StreamPlayerActivity`：HLS/DASH/RTSP URL 播放；Cast 不可用时提示 | ⬜ |
| F92 | 图片编辑器 | `tools/image/ImageEditorActivity`：裁剪/旋转/滤镜/文字/马赛克/撤销 | ⬜ |
| F96 | 音乐库与音频工具箱 | `tools/media/AudioLibraryActivity`：MediaStore 列表 + 格式转换/剪切/变速 + 均衡器 | ⬜ |
| F97 | 视频播放增强 | 扩展 `ui/media/VideoPage`：字幕/音轨/PiP/续播 | ⬜ |
| F98 | 图片工具箱增强 | `tools/image/ImageBoxActivity`：批量/转 PDF/长图/抽帧/对比/图标/EXIF | ⬜ |

---

### 阶段 F：C3 网络、远程与下载（4 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F41 | 网络接口测试 NPMan | `tools/net/NpManActivity`：请求构建/执行/响应查看/Ping/历史 | ⬜ |
| F70 | FTP/FTPS/SFTP/SMB/WebDAV | 补 `FtpEngine`(FTPS) + `SftpEngine`(JSch)，接入 `AddNetworkDialog` | ⬜ |
| F83 | 局域网传输增强 | `share/`：网页上传下载页 + 二维码 + 进度 | ⬜ |
| F100 | 下载器与内置浏览器 | `tools/download/DownloadManagerActivity`：队列/断点续传/通知；浏览器接管下载 | ⬜ |

---

### 阶段 G：C10 系统与设备工具（8 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F51 | 屏幕取色器 | `tools/screen/ColorPickerActivity`：MediaProjection 截图 + 取色浮层 | ⬜ |
| F52 | 屏幕标尺 | `tools/screen/ScreenRulerActivity`：悬浮窗标尺 + DPI 校准 | ⬜ |
| F63 | Activity 记录 | `tools/screen/ActivityLogActivity` + `AccessibilityService` | ⬜ |
| F64 | Shizuku 安装 apk/apks | `tools/apps/ApkInstallerActivity`：pm install / Session 降级 | ⬜ |
| F73 | 分贝测试仪 | `tools/sensor/DecibelActivity`：AudioRecord RMS → dB | ⬜ |
| F85 | 应用管理 | `tools/apps/AppManagerActivity`：列表/搜索/禁用/冻结/卸载/提取 | ⬜ |
| F86 | 应用详情 | `tools/apps/AppDetailActivity`：权限/组件/AppOps/数据操作 | ⬜ |
| F89 | 进程管理 | `tools/apps/ProcessManagerActivity`：/proc 或 ps + force-stop | ⬜ |

---

### 阶段 H：C8 文档与电子书（2 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F53 | PDF↔Word/PPT/Excel/长图 | `tools/docs/DocConvertActivity`：PDF→长图/图片；文本型 PDF→docx；图片→PDF | ⬜ |
| F95 | 电子书/漫画阅读器 | `tools/ebook/EbookReaderActivity`：EPUB/FB2/TXT/CBZ/CBR 解析 + 阅读器 UI + TTS | ⬜ |

---

### 阶段 I：C6 SO 工具（4 项）

| 编号 | 功能 | 实现 | 状态 |
| --- | --- | --- | --- |
| F09 | SO 查看字符常量 | `tools/elf/ElfStringsActivity`：ELF section 解析 + 可打印字符串提取 | ⬜ |
| F79 | SO 文件编辑 | `tools/elf/ElfEditorActivity`：结构树 + 等长字节替换 | ⬜ |
| F81 | SO 文件对比 | `tools/elf/ElfCompareActivity`：section/symbol/字符串集合 diff | ⬜ |
| F75 | SO 保护 | `tools/elf/ElfProtectActivity`：符号表 strip + 字符串加密（MVP） | ⬜ |

---

## 4. 交付顺序与依赖

```
A 底座
 ├─→ B（C1，7 项）
 ├─→ C（C9+C2，6 项）
 │    └─→ D（C4，13 项）
 ├─→ E（C7，7 项）
 ├─→ F（C3，4 项）
 ├─→ G（C10，8 项）
 └─→ H（C8） → I（SO）
```

每阶段完成即 `assembleDebug` 构建验证，不积压编译错误。

---

## 5. 依赖与许可决策

| 需求 | 决策 |
| --- | --- |
| Markdown 渲染 | 不引入 Markwon，自研轻量渲染（标题/列表/代码块/链接/表格），避免额外依赖 |
| Office 预览 | 不引入 POI（体积大 + 依赖链长），自研 zip+XML 轻量解析（docx 段落/表格、xlsx 单元格、pptx 文本/图片） |
| SVG 渲染 | 不引入 androidsvg，自研 SVG 子集解析 + Compose Path 绘制 |
| 视频转码 | 优先检测 ffmpeg-kit 是否可解析；不可用则 MediaCodec 实现「提取音轨/裁剪」降级 |
| 投屏 Cast | Media3 Cast 依赖体积大，若解析失败则保持 ExoPlayer + 提示「设备不支持投屏」 |
| 二维码/条码识别 | ZXing core（已引入）本地解码；相机实时扫描需要 CameraX + MLKit，若不可用则仅支持图片识别 |
| 图片/文档工具 | 全部使用平台 API（Bitmap、PdfRenderer、PdfDocument、SQLiteDatabase），零新增依赖 |

> 原则：**能不加依赖就不加**，优先平台 API + 已有库，保证构建稳定、APK 不膨胀。

---

## 6. 验收标准（全局）

1. 51 项功能均有可进入的工具入口，且在工具托盘中可搜索到。
2. 每项功能对「正常输入 / 空输入 / 无权限 / 大文件」四类场景均有明确反馈，不崩溃。
3. 所有写操作完成后目录自动刷新（`FileChangeBus`）。
4. `assembleDebug` 构建通过，无新增编译警告级错误。
5. 与原蓝图实现思路一致：编号、能力点、降级策略逐条对齐。

---

## 7. 进度台账（执行时更新）

| 阶段 | 计划项 | 已完成 | 状态 |
| --- | --- | --- | --- |
| A 底座 | 5 | 5 | ✅ |
| B C1 | 7 | 6（F69 已有） | 🟨（余 F99） |
| C C9+C2 | 6 | 5 | ✅ |
| D C4 | 13 | 13 | ✅ |
| E C7 | 7 | 0 | ⬜ |
| F C3 | 4 | 0 | ⬜ |
| G C10 | 8 | 0 | ⬜ |
| H C8 | 2 | 0 | ⬜ |
| I SO | 4 | 0 | ⬜ |
| **合计** | **56** | **29** | — |
