# FreeFile 全功能蓝图与实现方案（Stage 2）

> 来源清单：`.trae/documents/plan-stage2.md`（NP 管理器功能简介，共 100 项，已去重）
> 代码基线：FreeFile X1（单模块 `app`，`minSdk 24` / `targetSdk 33` / Kotlin `1.9.24` / Compose compiler `1.5.14`）
> 文档性质：**仅方案设计，不含代码改动**。用于后续分阶段排期与执行。
> 覆盖承诺：原清单 100 项逐条编号（F01–F100），一条不漏，见第 9 节自查表。

***

## 0. 阅读约定

| 标记 | 含义                |
| -- | ----------------- |
| ✅  | 现有工程已具备，接入入口即可    |
| 🟡 | 部分具备，需要补齐或改造成通用能力 |
| ❌  | 当前缺失，需新建          |

| 工作量 | 含义（相对等级，非工期）        |
| --- | ------------------- |
| S   | 单点实现，复用现有抽象         |
| M   | 新增 1 个模块包 + 1 个入口页  |
| L   | 需要新增依赖/原生组件/后台任务    |
| XL  | 涉及字节码级改写、运行时注入或自研引擎 |

| 优先级 | 含义               |
| --- | ---------------- |
| P0  | 基础能力缺口、高频刚需，先做   |
| P1  | 增强体验、差异化功能       |
| P2  | 长尾/高难度/高合规风险，最后做 |

**工程约定（沿用现状）**：单模块；不新增 Gradle module；功能页以「独立 Activity + Compose」模式挂载（同 `ToolTrayActivity` / `SettingsActivity` / `PdfViewerActivity`）；统一入口在 `com.freefile.ui.tools.ToolTrayScreen`；文件读写一律走 `com.freefile.vfs.FileEngine`，长任务走 `com.freefile.operations.TransferManager`，完成后 `FileChangeBus.notify(dir)` 触发刷新。

***

## 1. 现状基线

| 维度    | 现状                                                                                                      | 关键位置                                                                                                        |
| ----- | ------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------- |
| 文件引擎  | `LocalEngine` / `ShellEngine`(su、Shizuku) / `ArchiveEngine`(压缩包内浏览) / `RemoteEngine`(FTP/SMB/WebDAV/S3) | `app/src/main/java/com/freefile/vfs/`                                                                       |
| 引擎选择  | `EngineSelector`（含已知缓存键缺陷，见优化文档 P0-2）                                                                   | `vfs/EngineSelector.kt`                                                                                     |
| 文件操作  | 复制/移动/删除/重命名/冲突策略/进度                                                                                    | `operations/FileOperations.kt`、`TransferManager.kt`、`ConflictPolicy.kt`                                     |
| 持久化   | Room 主库 `freefile.db` + Agent 独立库；DataStore 设置                                                          | `data/db/FreeFileDatabase.kt`、`data/settings/AppSettings.kt`                                                |
| 查看器   | 文本编辑、PDF 预览、网页、图片/音频/视频、点九编辑器、富文本                                                                       | `ui/TextEditorActivity.kt`、`tools/pdfviewer/`、`tools/web/`、`ui/media/`、`tools/dotnine/`、`tools/richeditor/` |
| 压缩    | ZIP(zip4j，含加密)、TAR/GZ/XZ/BZ2/7Z(commons-compress)、RAR(junrar)                                           | `tools/unzip/`、`operations/ArchiveExtractor.kt`                                                             |
| 网络    | OkHttp/SSE、commons-net(FTP)、smbj(SMB)、NanoHTTPD + jmdns(快传)、WebDAV/S3 客户端                               | `vfs/remote/`、`tools/web/`、`share/`                                                                         |
| 终端    | Termux terminal-emulator/view + 真 PTY                                                                   | `terminal/`、`ui/TerminalActivity.kt`                                                                        |
| Agent | OpenAI 兼容客户端、工具注册、写操作确认、撤销、MCP **客户端**                                                                  | `tools/ai/`                                                                                                 |
| 加密    | 文件级加密 `FileCrypto`                                                                                      | `security/FileCrypto.kt`                                                                                    |
| 缺口    | 无逆向工具链（dex/smali/arsc/so）、无 FFmpeg、无 Office/OFD/EPUB、无图像编辑、无二维码、无密码工具箱、无应用/进程管理、无屏幕工具、无逆向相关原生二进制        | —                                                                                                           |

***

## 2. 功能分类总览

| 分类                  | 数量      | 编号                                                                                                      |
| ------------------- | ------- | ------------------------------------------------------------------------------------------------------- |
| C1 文件系统与存储访问        | 7       | F08 F65 F66 F68 F69 F72 F99                                                                             |
| C2 归档、格式转换与对比       | 7       | F30 F31 F47 F56 F62 F67 F82                                                                             |
| C3 网络、远程与下载         | 4       | F41 F70 F83 F100                                                                                        |
| C4 通用查看器与编辑器        | 13      | F06 F20 F25 F39 F40 F58 F61 F74 F77 F78 F84 F90 F91                                                     |
| C5 APK/DEX 逆向工程（核心） | 37      | F01–F04 F10 F11 F13 F14 F16 F17 F18 F19 F21–F24 F26–F28 F32–F38 F42 F44–F46 F49 F50 F54 F57 F76 F80 F88 |
| C6 资源、XML 与 SO      | 12      | F05 F09 F15 F29 F43 F48 F55 F60 F71 F75 F79 F81                                                         |
| C7 媒体处理与播放          | 7       | F07 F59 F87 F92 F96 F97 F98                                                                             |
| C8 文档与电子书           | 2       | F53 F95                                                                                                 |
| C9 安全与密码工具          | 3       | F12 F93 F94                                                                                             |
| C10 系统与设备工具         | 8       | F51 F52 F63 F64 F73 F85 F86 F89                                                                         |
| **合计**              | **100** | —                                                                                                       |

***

## 3. 横向基础设施（必须先落地）

逆向类、媒体类、系统类功能都依赖以下 6 个公共能力，建议作为 Stage 2.0 先做，避免每个功能重复造轮子。

### 3.1 原生工具链（NativeToolchain）

**问题**：dex/smali/arsc/axml/so/ffmpeg 等大量能力靠 JVM 库无法完整覆盖，需要可执行二进制。

**方案**：

* 目录：`app/src/main/assets/bin/<abi>/{arm64-v8a,armeabi-v7a,x86_64}/`，首次使用解压到 `context.filesDir/bin/`，`chmod 700`。

* 统一执行器 `com.freefile.core.native.NativeToolRunner`：

  * 输入：可执行名、参数数组、工作目录、超时、进度回调。

  * 输出：`stdout/stderr` 行流（`Flow<String>`）、退出码。

  * 安全：参数数组形式调用（不拼 shell 字符串），工作目录限定临时沙箱。

  * 权限：优先普通进程；需要 root 时走 `ShellEngine` 的 `su -c`；Shizuku 场景走 Shizuku `newProcess`。

* 需要的二进制（按功能分批内置）：

| 二进制                 | 用途                 | 许可证        | 备注                          |
| ------------------- | ------------------ | ---------- | --------------------------- |
| `aapt2`             | axml/arsc 编解码、资源打包 | Apache-2.0 | 也可用 apktool 的 JVM 实现替代      |
| `zipalign`          | APK 对齐             | Apache-2.0 | 或 zipflinger 自实现            |
| `apksigner`         | v1–v4 签名           | Apache-2.0 | 或 `apksig` 库直接调用            |
| `baksmali`/`smali`  | dex↔smali          | BSD-3      | 建议直接用 Maven 库，免二进制          |
| `jadx`              | 反编译                | Apache-2.0 | 建议用 `jadx-core` 库           |
| `ffmpeg`            | 音视频转码/剪切/提取        | LGPL/GPL   | 用 ffmpeg-kit 或自编译，注意 GPL 传染 |
| `readelf`/`objdump` | SO 分析兜底            | GPL        | 优先自研 ELF 解析，避免 GPL          |

**降级策略**：`NativeToolRunner.isAvailable(name)` 探测；不可用时对应功能入口置灰并提示「当前设备不支持」，而不是崩溃。

### 3.2 临时工作区与流式 IO

* `com.freefile.core.workspace.TempWorkspace`：`use { }` 作用域自动清理，配额限制（默认 2GB），启动时清理残留。

* `readPrefix(input, maxBytes)`：一次读满即停（修复优化文档 P0-7 的「先读全量再截断」）。

* VFS 增加随机访问能力（Hex 编辑器/数据库/ELF 必需）：

  ```kotlin
  interface RandomAccessSource : Closeable {
      fun length(): Long
      fun read(offset: Long, buffer: ByteArray, len: Int): Int
      fun write(offset: Long, buffer: ByteArray, len: Int): Int  // 只读实现抛异常
  }
  // FileEngine 增加 openRandomAccess(path): RandomAccessSource
  ```

  本地用 `RandomAccessFile`；Shell/远程用「分块下载到临时文件 + 回写」的适配器。

### 3.3 后台任务统一化

* 把 `TransferManager` 的内存任务升级为：`Room 任务表 + 前台服务(已有 FOREGROUND_SERVICE_DATA_SYNC 权限) + 可恢复`。

* 新增 `LongTaskManager`（复用同一前台服务），承载转码、dex 处理、压缩等长任务；UI 统一进度卡片。

* 断点/取消：每个任务 `Job` + `CompletableDeferred`，取消时回滚半成品文件。

### 3.4 安全与权限

* `PathGuard`（Agent 已有一份，抽到 `com.freefile.security.PathGuard` 全局复用）：规范化、越权拦截、敏感目录（`/data/data/*`、`.safe`）保护。

* 工具一律「读→临时文件→原子替换」，失败不破坏原文件。

* 危险操作（覆盖、删除、签名覆盖）默认二次确认，并提供「先入回收站」。

* 外部输入（Intent/URI）统一校验，禁止路径穿越。

### 3.5 UI 复用组件

| 组件                | 用途                                         |
| ----------------- | ------------------------------------------ |
| `ToolScaffold`    | 统一标题栏/返回/进度/结果区，替代各页重复模板                   |
| `FilePickerSheet` | 选择文件/目录（走 VFS，支持多选）                        |
| `OptionSheet`     | 参数面板（编码、格式、压缩级别等）                          |
| `ResultPanel`     | 成功/失败/日志输出 + 「打开所在目录」「分享」                  |
| `CodeEditorHost`  | 封装 sora-editor，供 smali/java/xml/json/md 复用 |

### 3.6 依赖清单（建议新增）

| 依赖                      | 坐标                                                                           | 用于                                  | 许可证                 |
| ----------------------- | ---------------------------------------------------------------------------- | ----------------------------------- | ------------------- |
| smali/baksmali/dexlib2  | `org.smali:smali:2.5.2`、`org.smali:baksmali:2.5.2`、`org.smali:dexlib2:2.5.2` | F01 F02 F10 F21 F24 F28 F30 F34 F45 | BSD-3               |
| apksig                  | `com.android.tools.build:apksig:8.1.2`                                       | F04 F57                             | Apache-2.0          |
| zipflinger              | `com.android.tools.build:zipflinger:8.1.2`                                   | F27 F62                             | Apache-2.0          |
| apk-parser              | `net.dongliu:apk-parser:2.6.10`                                              | F04 F10 F34                         | Apache-2.0          |
| jadx                    | `io.github.skylot:jadx-core:1.4.7`（或 1.5.x）                                  | F13 F32 F36 F38                     | Apache-2.0          |
| ASM                     | `org.ow2.asm:asm:9.6`、`asm-tree`                                             | F32                                 | BSD                 |
| POI                     | `org.apache.poi:poi-ooxml:5.2.5`                                             | F53 F91                             | Apache-2.0          |
| PDFBox-Android          | `com.tom-roush:pdfbox-android:2.0.27.0`                                      | F06 F53                             | Apache-2.0          |
| Markwon                 | `io.noties.markwon:core:4.6.2`                                               | F77                                 | Apache-2.0          |
| sora-editor             | `io.github.Rosemoe.sora-editor:editor:0.23.4`                                | F25 F61                             | LGPL-2.1（需动态链接合规说明） |
| ZXing                   | `com.google.zxing:core:3.5.3`                                                | F93                                 | Apache-2.0          |
| CameraX + MLKit barcode | `androidx.camera:camera-*`、`com.google.mlkit:barcode-scanning:17.2.0`        | F93                                 | Apache-2.0          |
| BouncyCastle            | `org.bouncycastle:bcprov-jdk18on:1.78`、`bcpkix-jdk18on`                      | F94                                 | MIT-like            |
| JSch                    | `com.github.mwiede:jsch:0.2.17`                                              | F70(SFTP)                           | BSD                 |
| zstd / lz4              | `com.github.luben:zstd-jni:1.5.5-11`、`org.lz4:lz4-java:1.8.0`                | F67                                 | BSD/Apache          |
| juniversalchardet       | `com.googlecode.juniversalchardet:juniversalchardet:1.0.3`                   | F08                                 | MPL                 |
| diff                    | `io.github.java-diff-utils:java-diff-utils:4.12`                             | F31 F82                             | Apache-2.0          |
| ffmpeg-kit              | `com.arthenica:ffmpeg-kit-audio/video:6.0-2` 或自编译                            | F07 F53 F96 F97 F98                 | LGPL/GPL            |
| Media3 Cast             | `androidx.media3:media3-cast:1.2.1` + play-services-cast                     | F87                                 | Apache-2.0          |
| OFD                     | 自研（zip+XML），或 `org.ofdrw:ofdrw-full`                                         | F90                                 | Apache-2.0          |
| 电子书                     | 自研解析（zip/XML/图片）                                                             | F95                                 | —                   |
| 数据库                     | Android 内置 `SQLiteDatabase`                                                  | F74                                 | —                   |
| libsu（可选）               | `com.github.topjohnwu.libsu:core:5.2.2`                                      | F72                                 | Apache-2.0          |

> 注：sora-editor 为 LGPL，若发布闭源需以动态链接方式使用并保留许可证声明；ffmpeg 若选用 GPL 组件需整体开源或改用 LGPL 构建（禁用 `--enable-gpl`）。这两项需在排期前确认发布策略。

***

## 4. 分类详细方案

### C1 文件系统与存储访问（7 项）

| 编号  | 功能                      | 现状 | 核心思路                          | 工作量 | 优先级 |
| --- | ----------------------- | -- | ----------------------------- | --- | --- |
| F08 | 文件夹 GBK↔UTF-8 转码        | ❌  | 批量扫描 + 编码探测 + 流式重写            | M   | P1  |
| F65 | Shizuku 访问 Android/data | 🟡 | 复用 ShellEngine，补入口与权限引导       | S   | P0  |
| F66 | 文件夹对比                   | ❌  | 双路径遍历 + 差异模型 + 双栏 UI          | M   | P0  |
| F68 | 文本文件批量合并                | ❌  | 有序选择 + 分隔符 + 流式拼接             | S   | P1  |
| F69 | 终端模拟器                   | ✅  | 已有 Termux PTY，仅补入口/主题         | S   | —   |
| F72 | ROOT 授权访问文件系统           | 🟡 | ShellEngine 已有 su；补授权探测与切换 UI | S   | P0  |
| F99 | 默认打开方式                  | 🟡 | 扩展名→内置功能/外部 App 映射表           | M   | P0  |

**F08 文件夹转码**

* 新增 `com.freefile.tools.encoding.EncodingToolActivity`。

* 编码探测：`juniversalchardet` 逐文件采样前 64KB；UI 允许手动指定源/目标（UTF-8、GBK、GB18030、UTF-16）。

* 仅处理文本类 MIME/后缀白名单（txt/xml/json/java/smali/md…），二进制跳过并汇总。

* 流程：先扫描生成「将转换/将跳过」清单 → 用户确认 → 逐文件 `readPrefix` + `decode` + `encode` + 写临时文件 → 原子替换；失败文件单独记录，不中断整体。

* 文件名转码与内容转码分开勾选（Linux 文件名本身是字节序列，SAF 下改名需谨慎）。

* 完成后 `FileChangeBus.notify` 刷新。

**F65 Shizuku 访问 Android/data**

* `ShellEngine` 已能执行 shell；入口在侧栏「存储」区增加 `Android/data` 快捷入口。

* 检测链：Shizuku 是否运行 → 是否已授权 → `ls /storage/emulated/0/Android/data` 试探；失败时给出分步引导（安装/启动 Shizuku → 授权 → 重试）。

* 注意 Android 11+ 对 `Android/data` 的访问限制：Shizuku（shell uid）可访问；普通 SAF 不可。UI 明确标注当前访问模式。

**F66 文件夹对比**

* 新增 `com.freefile.tools.compare.FolderCompareActivity`。

* 遍历：两个 `FileEngine` 并行走查（协程，按目录分片），构建 `Map<相对路径, 条目>`。

* 差异类型：仅左/仅右/大小不同/修改时间不同/内容不同（可选哈希）。

* UI：双栏同步滚动列表 + 顶部统计（新增/删除/修改/相同）+ 过滤开关；行内动作「复制到对侧」「删除」「查看差异」。

* 大目录限流：先比元数据，用户点开某项再算哈希；哈希流式计算（`MessageDigest` 分块）。

**F68 文本批量合并**

* 选择多个文件 → 可拖拽排序 → 选分隔符（空行/自定义/带文件名注释）→ 选输出编码。

* 流式追加：`openOutputStream` 依次写入，避免全量入内存；单个文件用 `readPrefix` 不需要，直接 `copyTo`。

* 保留每段来源注释（`// ==== file.txt ====`）可选。

**F72 ROOT 授权**

* 复用 `ShellEngine`（已有 su 分支）；新增 `RootState` 全局状态：`Unknown/Denied/Granted`。

* 首次请求：执行 `su -c id` 探测；被拒后不再反复弹窗（记录 DataStore）。

* 侧栏「权限模式」在 Local / Root / Shizuku 间切换，切换时清空 `EngineSelector` 缓存（修 P0-2）。

**F99 默认打开方式**

* `data/settings/AppSettings` 增加 `openWithMap: Map<String, HandlerId>`（后缀→处理器）。

* 处理器类型：内置查看器（text/pdf/image/video/audio/md/html/office…）、内置工具（hex/db/font…）、外部 App（包名+Activity）。

* 打开流程：`FileOpener` 先查映射 → 未命中走现有 `OpenWithActivity` 选择器 → 选择器提供「始终使用」写入映射。

* 设置页增加「默认打开方式」管理列表（可清除/改绑）。

**F69 终端**：已具备，仅需在工具托盘补入口并复用 `TerminalActivity`。

***

### C2 归档、格式转换与对比（7 项）

| 编号  | 功能                       | 现状 | 核心思路                           | 工作量 | 优先级 |
| --- | ------------------------ | -- | ------------------------------ | --- | --- |
| F30 | Dex 文件对比                 | ❌  | dexlib2 结构化为类/方法树再 diff        | M   | P1  |
| F31 | 文本文件对比                   | ❌  | java-diff-utils + Compose 双栏高亮 | S   | P0  |
| F47 | Apks/Xapk 转 Apk          | ❌  | 解包分析 split → 提取/合并两级方案         | L   | P1  |
| F56 | Apk 对比 / Manifest 对比     | ❌  | 文件清单 + arsc + axml 结构化 diff    | L   | P1  |
| F62 | 数据复用优化                   | ❌  | zip 条目去重 + 重写本地头               | L   | P2  |
| F67 | 多压缩格式 7z/tar/xz/lz4/zstd | 🟡 | 补 lz4/zstd 编解码，接入现有压缩引擎        | M   | P0  |
| F82 | 十六进制对比                   | ❌  | 分块读取 + Myers diff + 偏移对齐视图     | M   | P1  |

**F30 Dex 对比**

* `com.freefile.tools.compare.DexCompareActivity`。

* 用 `dexlib2` 解析两个 dex：`classes → methods → 指令摘要（opcode 序列哈希）`。

* 差异模型：新增类/删除类/方法签名变化/方法体变化/字段变化；按包分组树形展示。

* 性能：多 dex 并行解析；大 dex 用 `DexFileFactory.loadDexFile(..., Opcodes.getDefault())`，只算哈希不反编译。

* 结果可导出 JSON/文本。

**F31 文本对比**

* `java-diff-utils` 生成行级 diff；Compose `LazyColumn` 双栏 + 同步滚动 + 行内字符级高亮。

* 大文件（>5MB）先截断提示或按分块懒加载；编码用 F08 的探测器。

* 支持忽略空白/大小写选项。

**F47 Apks/Xapk → Apk**

* XAPK 本质是 ZIP（含 `manifest.json` + 多个 apk）；APKS 是 ZIP（含 `toc.pb` + splits）。

* 解析 stage：识别格式 → 列出 base/split（abi/density/language）→ 校验签名一致性。

* 两级方案：

  1. **提取级（先做）**：导出 `base.apk` 或整套 splits，用 `PackageInstaller`/Shizuku 以 split 方式安装（保留功能完整）。
  2. **合并级（后做，XL）**：dex 合并（dexlib2 重写 + 冲突重命名）、resources.arsc 合并（arsc 重写）、manifest 合并（axml 重写）、assets/native 合并；风险高，需大量真机验证。建议二期。

* 输出统一走 `TempWorkspace` + `FileChangeBus`。

**F56 Apk 对比**

* 三个维度：文件清单（路径/大小/CRC）、`AndroidManifest.xml`（axml 解码后结构化字段 diff）、`resources.arsc`（资源项 diff）。

* 复用 F30/F31 的 diff 引擎；UI 用分组树。

* 忽略签名文件（`META-INF/*`）开关。

**F62 数据复用优化**

* 目标：减少 APK/ZIP 中重复数据体积。

* 实现：扫描条目 → 按 `(crc32, uncompressedSize)` 分组 → 相同内容只保留一份数据区 → 多个本地文件头指向同一 data offset，重写中央目录。

* 风险：非标准 ZIP，部分解压器不兼容；标记为「实验性」，输出到新文件且原文件备份。

* 依赖 zipflinger 或自写 ZIP writer（需要精确控制 offset，`java.util.zip` 做不到）。

**F67 多压缩格式**

* 现有 `CompressionEngine` 已覆盖 zip/tar/gz/xz/bz2/7z/rar。

* 补：`lz4`（lz4-java，帧格式 `LZ4FrameInputStream/OutputStream`）、`zstd`（zstd-jni，`ZstdInputStream/OutputStream`）。

* 在格式注册表新增扩展名与 MIME；压缩/解压 UI 的格式下拉自动出现。

* 注意 lz4/zstd 为单流格式（非归档），解压得到单个文件，UI 需区分「归档格式」与「压缩流格式」。

**F82 十六进制对比**

* 分块读取（每块 64KB）+ 字节级 Myers diff（java-diff-utils 不支持字节，可自写滚动哈希，或用 `diff-match-patch` 的二进制模式思路）。

* UI：左右两栏 hex，差异字节高亮，底部偏移导航；支持「跳到下一处差异」。

* 大文件只加载差异区间上下文（±256 字节），避免全量。

***

### C3 网络、远程与下载（4 项）

| 编号   | 功能                            | 现状 | 核心思路                              | 工作量 | 优先级 |
| ---- | ----------------------------- | -- | --------------------------------- | --- | --- |
| F41  | 网络接口测试 NPMan                  | ❌  | OkHttp 请求构建器 + Ping + Hcy 解析      | L   | P1  |
| F70  | 网络存储 FTP/FTPS/SFTP/SMB/WebDAV | 🟡 | 现有 FTP/SMB/WebDAV/S3，补 FTPS/SFTP  | M   | P0  |
| F83  | 局域网传输                         | 🟡 | 现有 NanoHTTPD+jmdns，补二维码/PC 网页端    | M   | P1  |
| F100 | 下载器和内置浏览器                     | 🟡 | 现有 WebViewer + DownloadTool，补下载管理 | M   | P1  |

**F41 NPMan**

* `com.freefile.tools.net.NpManActivity`。

* 请求构建：方法、URL、Headers、Query、Body（none/form/JSON/raw/**二进制文件**）、超时、跟随重定向。

* 执行：OkHttp；响应展示状态码/耗时/大小/Headers/Body（JSON 美化、图片预览、Hex 兜底）。

* Ping：`NativeToolRunner` 执行 `ping -c 4`，解析 RTT 统计；无权限时降级为 TCP 连接耗时测量。

* HttpCanary 兼容：`.hcy` 为加密/私有容器，先实现「尽力解析」（识别 ZIP/JSON 结构）+ `request_body.bin` 直接作为二进制 body 载入；解析失败给出明确提示，不假装成功。

* 历史记录存 Room（请求+响应摘要），支持重放、收藏、导出 curl。

**F70 网络存储**

* `RemoteEngine` 已抽象协议；新增：

  * FTPS：commons-net `FTPSClient`（显式/隐式 TLS 两种模式）。

  * SFTP：JSch `ChannelSftp`，实现 `FileEngine` 的 list/stat/openInputStream/openOutputStream。

* `AddNetworkDialog` 增加协议选项与对应字段（端口、TLS 模式、私钥/密码）。

* 凭据存储：`EncryptedSharedPreferences`（与优化文档 P0-5 一并处理），不落明文。

**F83 局域网传输**

* 现状：NanoHTTPD 提供 HTTP 服务 + jmdns 发现。

* 补齐：服务启动后生成二维码（F93 复用 ZXing）供 PC 扫码打开网页；网页端提供上传/下载/新建目录；传输走 `TransferManager` 统一进度。

* PC 端不额外做原生程序，直接用浏览器 Web UI（跨平台、零安装）。

**F100 下载器与浏览器**

* 现有 `WebViewerActivity`（多标签）+ `DownloadToolActivity`。

* 增强：下载任务落 Room + 前台服务 + 断点续传（Range）；下载完成通知；下载目录可在设置中指定（走 VFS）。

* 浏览器：保留 WebView 多标签，补广告拦截可选、下载接管、桌面模式。

***

### C4 通用查看器与编辑器（13 项）

| 编号  | 功能                           | 现状 | 核心思路                              | 工作量 | 优先级 |
| --- | ---------------------------- | -- | --------------------------------- | --- | --- |
| F06 | PDF 预览/合并/加密/分割/提取/解密/删页     | 🟡 | 预览已有，工具用 PDFBox-Android           | M   | P0  |
| F20 | XML 文本格式化                    | ❌  | 流式格式化 + 语法高亮                      | S   | P1  |
| F25 | Smali/Java/AXML 语法高亮编辑器      | 🟡 | 接入 sora-editor + 语言定义             | M   | P1  |
| F39 | SVG ↔ VectorDrawable 互转与预览   | ❌  | Androidsvg 渲染 + path 转换器          | L   | P1  |
| F40 | JSON 可视化/格式化/校验/压缩/转义/XML 互转 | ❌  | 树形视图 + org.json + 转换器             | M   | P0  |
| F58 | 字体预览器                        | ❌  | Typeface 渲染 + sfnt 元数据解析          | M   | P1  |
| F61 | Hex 编辑器                      | ❌  | Compose 虚拟列表 + RandomAccessSource | L   | P0  |
| F74 | 数据库文件编辑器                     | ❌  | SQLite 副本 + 表格 UI + SQL 控制台       | L   | P1  |
| F77 | Markdown 预览器                 | ❌  | Markwon / Compose Markdown        | S   | P1  |
| F78 | HTML 预览器                     | 🟡 | 复用 WebViewer 本地文件加载               | S   | P0  |
| F84 | 点九图片编辑器                      | ✅  | 已有                                | —   | —   |
| F90 | OFD 预览器                      | ❌  | zip+XML 解析 → 页面渲染                 | L   | P2  |
| F91 | PPT/Excel/Word 预览            | ❌  | POI 提取 + Web/Compose 渲染           | XL  | P1  |

**F06 PDF 工具**

* 预览：现有 `PdfViewerActivity`（AndroidPdfViewer）。

* 工具：新增 `com.freefile.tools.pdf.PdfToolsActivity`，用 PDFBox-Android：

  * 合并：`PDFMergerUtility`；分割/提取：`Splitter`；删页：`PageExtractor`/`PDDocument.removePage`。

  * 加密：`StandardProtectionPolicy`（AES-128/256，权限位）；解密：`setAllSecurityToBeRemoved(true)`（需用户提供密码）。

* 大文件：`MemoryUsageSetting.setupTempFileOnly()`，避免 OOM。

* 输出到同目录或用户指定目录，冲突走现有 `ConflictPolicy`。

**F20 XML 格式化**

* 用 `XmlPullParser` 流式读取 + 缩进输出，或对已解码文本做轻量格式化（保留 CDATA/注释）。

* 接入 `CodeEditorHost`（sora-editor）做高亮与撤销；提供「格式化」「压缩」「校验」三按钮。

* 注意：AXML（二进制）不在此列，走 F15。

**F25 语法高亮编辑器**

* 引入 sora-editor，定义语言：smali、java、xml、json、markdown、properties。

* 与 `TextEditorActivity` 的关系：文本编辑器作为通用壳，按后缀自动选择高亮器；大文件仍走只读/流畅模式（修复 P0-1）。

* sora-editor 支持增量编辑与代码折叠，适合 smali 大文件。

**F39 SVG ↔ VectorDrawable**

* SVG：`com.caverock:androidsvg` 解析并渲染预览。

* 转 VectorDrawable：解析 SVG 的 `<path d>`、`fill`、`stroke`、`viewport` → 生成 `<vector>` XML；覆盖常用子集（path/rect/circle/line/polygon/group/transform），不支持的标签给出警告。

* 反向：解析 `<vector>` 的 `pathData` → 生成 SVG `<path>`，保留 viewport。

* 批量：多选文件 → 预览网格 → 一键转换到目标目录。

**F40 JSON 工具**

* 视图：树形（可折叠，显示类型/长度）+ 文本视图（可编辑）。

* 操作：格式化（缩进）、压缩（minify）、校验（高亮错误位置）、转义/反转义、JSON↔XML。

* JSON→XML：递归映射（对象→元素、数组→重复元素、属性用 `@` 前缀约定）；XML→JSON：反向，保留文本节点。

* 大文件限流：>10MB 提示只读或流式查看。

**F58 字体预览**

* `Typeface.createFromFile` + `Paint` 渲染自定义样本文本（多字号、多字重、中英文数字符号）。

* 元数据：解析 sfnt 表（`name` 表取 family/style，`head`/`hhea`/`OS/2` 取 unitsPerEm、 ascent/descent、weight/width）。

* 支持 TTF/OTF/TTC（TTC 列出子字体）；可变字体展示轴（可选）。

**F61 Hex 编辑器**

* 依赖 3.2 的 `RandomAccessSource`（本地 `RandomAccessFile`）。

* UI：`LazyColumn` 虚拟化，每行 16 字节，显示偏移/hex/ASCII；光标选择、插入/覆盖模式、撤销栈。

* 大文件：只渲染可视区，按块缓存；保存增量写回。

* 查找：字节序列/ASCII/正则（限流）；跳转偏移。

* 保存前备份原文件（可关）。

**F74 数据库编辑器**

* 复制目标 db 到 `TempWorkspace`（SAF/远程场景），用 `SQLiteDatabase.openDatabase` 读写，完成后原子回写。

* UI：库→表列表→数据网格（分页 100 行），支持增删改行、执行 SQL（只读/写两种模式，写模式二次确认）。

* 表结构页：列名/类型/主键/索引/外键。

* 注意 WAL/SHM 文件一并处理；加密库（SQLCipher）暂不支持并明确提示。

**F77 Markdown**：Markwon 渲染（表格、代码高亮、图片本地解析），支持「编辑/预览」切换、TOC。
**F78 HTML**：复用 `WebViewerActivity`，用 `file://` + `WebViewAssetLoader` 加载本地文件，禁用外网（可配）。
**F90 OFD**：OFD 是 ZIP 容器（`OFD.xml` + 页面目录 + 资源）。解析目录树与页面 XML，将页面内容（文本/路径/图片）转换为 Canvas 或 SVG 渲染；先支持只读预览与目录跳转，编辑不做。
**F91 Office 预览**

* 方案 A（推荐，保真度较高）：docx/xlsx/pptx 用 POI 提取结构化内容 → 生成 HTML → WebView 渲染（表格、段落、基础样式、图片）。xlsx 也可用 SheetJS 在前端渲染。

* 方案 B（pptx）：POI `XMLSlideShow` 取形状/文本/图片，用 Compose Canvas 近似渲染。

* 明确标注「预览非编辑，复杂排版/动画/公式可能失真」。

***

### C5 APK/DEX 逆向工程（37 项，核心）

> 建议成立独立包 `com.freefile.tools.apk`，下设 `dex/`、`smali/`、`obfuscate/`、`inject/`、`sign/`、`analyze/`。所有操作基于「解包到临时工作区 → 改写 → 回包 → 对齐 → 签名」流水线。

#### 5.1 通用流水线（先做）

`com.freefile.tools.apk.ApkPipeline`：

1. `unpack(apk)` → `ApkWorkspace`（`AndroidManifest.xml`、`classes*.dex`、`res/`、`resources.arsc`、`assets/`、`lib/`、`META-INF/`）。
2. 各功能改写工作区。
3. `repack()` → 用 `zipflinger` 写 zip（保持 `resources.arsc` 存储不压缩）。
4. `align()` → zipalign（4 字节，Android 15 起需 16KB 页对齐）。
5. `sign()` → apksig v1+v2+v3（默认密钥库，或用户导入）。
6. 输出 + 校验 + 可选安装。

密钥管理 `SigningKeyStore`：内置一个「调试通用」keystore（不用于上架，仅本地测试），支持导入 PKCS12/JKS、生成随机密钥（F57）、密码用 `EncryptedSharedPreferences` 保存。

#### 5.2 逐项方案

| 编号  | 功能                   | 现状 | 核心思路                                      | 工作量 | 优先级 |
| --- | -------------------- | -- | ----------------------------------------- | --- | --- |
| F01 | Dex/Jar/Smali 互转     | ❌  | dexlib2 + baksmali/smali + ASM            | M   | P0  |
| F02 | Dex 合并/分割            | ❌  | dexlib2 多 dex 重写 / 类分配                    | M   | P1  |
| F03 | Apk/dex/jar 混淆与字符串加密 | 🟡 | ProGuard/R8(class/jar) + dexlib2(dex 字符串) | L   | P1  |
| F04 | Apk 签名、共存            | ❌  | apksig + 包名替换                             | M   | P0  |
| F10 | 加固判断 + Dex 批量删除类     | ❌  | 特征库识别 + dexlib2 类过滤                       | M   | P1  |
| F11 | 高兼容性字符串加密            | ❌  | 字符串→常量池外置 + 解密桩                           | L   | P2  |
| F13 | Smali 转 Java         | ❌  | jadx-core 反编译                             | S   | P1  |
| F14 | 一键 Xposed 检测 / 弹窗    | ❌  | smali 注入检测桩                               | L   | P2  |
| F16 | 一键添加 LOG             | ❌  | smali 方法插桩                                | L   | P1  |
| F17 | 字符串解密 LOG + Dex 换包名  | ❌  | 插桩 + 包名全局替换                               | L   | P2  |
| F18 | 多种 Apk 字符串加密方案       | ❌  | 策略框架（AES/XOR/反射）                          | L   | P2  |
| F19 | 禁止截屏 + 崩溃日志          | ❌  | Activity/Application 注入                   | M   | P1  |
| F21 | Dex 查看字符常量           | ❌  | dexlib2 扫描 const-string                   | S   | P0  |
| F22 | 超级混淆 3.0（四大组件/多 dex） | ❌  | dexlib2 重命名 + 组件引用修正                      | XL  | P2  |
| F23 | DEX 混淆对抗             | ❌  | 反混淆启发式 + 字符串解密器识别                         | XL  | P2  |
| F24 | Dex 编辑 Plus          | 🟡 | dex→smali 可编辑 + 回编译                       | L   | P1  |
| F26 | 提取混淆字典 / 加密资源 ID     | ❌  | 名称模式统计 + 注入资源 ID 加密                       | L   | P2  |
| F27 | Apk 对齐优化             | ❌  | zipflinger + zipalign                     | S   | P0  |
| F28 | Dex 批量修复             | ❌  | dexlib2 重写 + 校验和修复                        | M   | P1  |
| F32 | class/jar 反编译        | ❌  | jadx-core + ASM                           | M   | P1  |
| F33 | 控制流混淆 5.0            | ❌  | 指令级重写（不透明谓词/扁平化）                          | XL  | P2  |
| F34 | Dex 属性查看             | ❌  | 解析 dex header/map                         | S   | P0  |
| F35 | Smali 语法查询           | ❌  | 内置语法手册 + 搜索                               | S   | P1  |
| F36 | Smali 流程图            | ❌  | CFG 构建 + 图布局渲染                            | L   | P1  |
| F37 | Smali 方法 CodeOffset  | ❌  | 解析 code item 偏移                           | S   | P1  |
| F38 | Smali 方法 IR 查看       | ❌  | dexlib2 指令列表                              | S   | P1  |
| F42 | Apk VM 保护            | ❌  | 模板注入 + 配置规则                               | XL  | P2  |
| F44 | Jar/Dex 单独控制流混淆      | ❌  | 复用 F33 引擎                                 | L   | P2  |
| F45 | Dex 字符串解密            | ❌  | 定位解密方法 + 批量执行                             | XL  | P2  |
| F46 | 控制流防字符串一键解密          | ❌  | 加固策略组合                                    | XL  | P2  |
| F49 | Apk 伪加密/反伪加密         | ❌  | ZIP 头标志位改写                                | S   | P1  |
| F50 | Dex2C                | ❌  | smali→C → NDK 编译                          | XL  | P2  |
| F54 | Apk 函数抽取壳            | ❌  | 方法体抽离 + 运行时还原                             | XL  | P2  |
| F57 | 一键随机签名               | ❌  | 生成密钥 + apksig                             | S   | P0  |
| F76 | APK MCP 服务           | 🟡 | 现有 MCP 协议，补服务端                            | L   | P2  |
| F80 | 布局查看器                | ❌  | Accessibility 层级 dump + 叠加                | L   | P2  |
| F88 | Dex 虚拟化              | ❌  | 自定义解释器 + 字节码转换                            | XL  | P2  |

**F01 Dex/Jar/Smali 互转**

* dex→smali：`baksmali` 库 `Baksmali.disassembleDexFile`。

* smali→dex：`smali` 库 `Smali.assemble`。

* jar↔dex：`dx`/`d8` 已弃用，用 `dexlib2` 无法直接 class→dex；建议引入 `com.android.tools:r8` 的 D8 API（`com.android.tools.r8.D8`）做 class→dex，dex→class 用 `dex2jar` 思路（自研或引入 `dex-reader`）。

* 更稳妥：class↔jar 用 ASM；jar→dex 用 D8；dex→jar 用 jadx 的 `dex-input` 模块导出。

* UI：选择输入 → 选目标格式 → 输出目录。

**F02 Dex 合并/分割**

* 合并：读取多个 dex 的 `DexFile`，按类逐个写入 `DexPool`（dexlib2 `DexRewriter`/自定义 `DexFileFactory.writeDexFile`），处理类重名（后缀重命名 + 引用修正）。

* 分割：按类数量/方法数阈值（如 64K 方法引用）分配到多个 dex，保持 `classes.dex` 为主 dex。

* 回包时替换 `classes*.dex` 并更新 `multidex` 配置。

**F03 混淆与字符串加密**

* class/jar：ProGuard 规则 + `proguard-base`（或 R8），支持保留四大组件/自定义 keep 规则。

* dex 字符串加密：遍历 `const-string`，替换为「加密字符串 + 静态解密方法」：

  * 方案 A（低风险）：新增一个解密类，把明文字符串改为密文字符串 + 调用 `Decryptor.d(id)`；需重写 dex 的方法体与常量池。

  * 方案 B（高兼容）：字符串移到 assets/资源，运行时读解密。

* 需处理：寄存器增量分配、try/catch 范围、注解/签名引用、字符串数组初始化。

* 建议先做「单 dex + 无 try/catch 方法」的 MVP，再扩展。

**F04 Apk 签名、共存**

* 签名：`apksig` 的 `ApkSigner`，支持 v1/v2/v3/v4；输出前 zipalign。

* 共存：解包 → 修改包名：`AndroidManifest.xml` 的 `package`、`resources.arsc` 中包名、dex 中 `Lcom/old/...` 类型引用与 `const-string` 包名、`BuildConfig` 常量、provider authority 字符串 → 回包签名。

* 包名替换要处理「字符串常量中的包名」与「类型描述符」，用 dexlib2 全量扫描替换（可配置是否替换子串）。

* 共存还可改 `appLabel` 后缀区分。

**F10 加固判断 + Dex 批量删除类**

* 加固识别：特征库（常见壳的 `assets/` 文件名、`lib/*.so` 名、Application 类名、dex 数量与体积异常、`META-INF` 特征）。内置 JSON 特征表，可更新。

* 批量删除类：输入类名/包前缀/正则 → dexlib2 过滤类定义 → 同时清理引用（方法/字段/注解），避免 `NoClassDefFoundError`；提供「仅删除方法体」选项。

* 输出报告：删除清单 + 残留引用警告。

**F11 高兼容性字符串加密**

* 目标：不破坏 ART 校验与反射。

* 方案：字符串存入独立的 `StringFog` 类（静态数组 + 索引），原位置替换为 `StringFog.get(i)`；`StringFog` 用简单 XOR/AES 解码。

* 与 F03 的差别：更保守的寄存器策略（只用 `move-result-object` 单寄存器），兼容旧 dex 版本（035）。

* 必须提供「解密还原」能力，否则不可逆。

**F13 Smali 转 Java**

* 用 `jadx-core` 的 `JadxDecompiler` 直接反编译 dex/apk/jar，输出 Java 源码到目录。

* UI：选择文件 → 进度 → 代码树 + 语法高亮查看；支持导出 zip。

**F14 一键 Xposed 检测 / 弹窗**

* 注入点：`Application.attachBaseContext` 或主 Activity `onCreate`。

* 检测桩 smali：遍历 `ClassLoader` 查找 `de.robv.android.xposed.XposedBridge` / 检查栈帧 / 检查 `/system/framework/XposedBridge.jar`；命中则 `Toast` 或 `Dialog`。

* 弹窗模板：可配置标题/内容/按钮；注入为独立 smali 类，避免污染原代码。

* 风险：注入需处理 `invoke-super`、寄存器与 `try/catch`；提供注入预览与失败回滚。

**F16 一键添加 LOG**

* 方法级插桩：在每个方法入口插入 `Log.d(TAG, "→ method(args)")`，出口插入返回值。

* 实现：基于 smali 文本（baksmali 输出）做 AST 级插入，比 dexlib2 指令插入更稳；再回编译。

* 参数打印需要 `p0..pN` 寄存器与类型描述符映射；对象用 `String.valueOf`。

* 排除构造器/静态初始化/抽象方法；支持按包/类过滤与最大方法数限制。

**F17 字符串解密 LOG + Dex 换包名**

* 字符串解密 LOG：在 `const-string` 后插入日志（含原字符串与调用点）；可与 F16 合并为「插桩框架」。

* 换包名：同 F04 的包名替换引擎，独立入口（仅改包名不签名共存）。

**F18 多种字符串加密方案**

* 策略接口 `StringEncryptStrategy`：`XorStrategy`、`AesStrategy`、`ReflectStrategy`、`SplitConcatStrategy`。

* 每种策略生成对应的解密桩 smali + 字符串表；用户选择策略与密钥。

* 统一由 F03 的替换引擎调用。

**F19 禁止截屏 + 崩溃日志**

* 禁止截屏：在每个 Activity `onCreate` 注入 `getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE)`（smali 调用）。

* 崩溃日志：注入自定义 `UncaughtExceptionHandler`，写文件到 `getExternalFilesDir`，再调用原 handler。

* 模板化为可复用 smali 片段，注入点可选（Application/指定 Activity）。

**F21 Dex 字符常量查看**

* dexlib2 遍历所有方法指令，收集 `StringReference`，统计出现次数/所在方法；支持按字符串搜索、按类过滤。

* 输出可导出；支持「一键解密」（对接 F45）。

**F22 超级混淆 3.0**

* 类/方法/字段重命名（保留四大组件、`Application`、`R`、`Serializable`、JNI 方法、反射白名单）。

* 多 dex 全局符号表，保证跨 dex 引用一致。

* 四大组件在 `AndroidManifest.xml`/`resources.arsc` 中的引用同步替换（axml/arsc 重写）。

* 输出映射表（mapping.txt），支持二次混淆与还原。

* 工作量大且极易出错，建议在 F01/F28/F48 稳定后再做。

**F23 DEX 混淆对抗**

* 反混淆启发式：基于名称熵/长度识别混淆名 → 结合 jadx 反编译结果重命名可读（仅展示层，不改 dex）。

* 字符串解密器自动识别：扫描「接收 int/String 参数并返回 String」的方法，尝试常量折叠执行；识别常见加密（XOR/AES/Base64）。

* 与 F45 共用「解密器发现 + 批量执行」引擎。

**F24 Dex 编辑 Plus**

* dex → smali（baksmali）→ sora-editor 编辑（语法高亮、搜索）→ 回编译 → 校验。

* 支持按类搜索、方法跳转、字符常量面板（F21）。

* 保存时做 dex 校验（checksum/signature）并回包。

**F26 提取混淆字典 / 加密资源 ID**

* 字典提取：统计所有类/方法/字段名，按混淆模式（单字母、递增、随机）推断字符集与生成规则，输出候选字典。

* 加密资源 ID：注入一个静态方法，把 `R.id.xxx` 常量替换为运行时计算（`base + offset` XOR key），并同步改写资源引用指令。

**F27 Apk 对齐优化**

* 用 `zipflinger` 重写 zip，`resources.arsc` 保持 `STORED` 且 4 字节对齐；`lib/*.so` 16KB 页对齐（Android 15）。

* 可选 `zipalign -p 4`（页对齐 so）。输出新文件 + 对齐报告。

**F28 Dex 批量修复**

* 解析失败/校验失败的 dex：用 dexlib2 逐类重建，修复 header checksum/signature、map 段、无效指令。

* 适合「被加固破坏」或「下载损坏」的 dex；输出修复报告。

**F32 class/jar 反编译**

* jar：直接 jadx 或 ASM + CFR/Fernflower（`org.benf:cfr`）。推荐 CFR 质量好、纯 Java。

* class：同上。

* UI：代码树 + 高亮 + 导出。

**F33 控制流混淆 5.0**

* 指令级改写，模块化策略：

  1. 不透明谓词（`if (x*x >= 0)` 类恒真/恒假分支）。
  2. 控制流扁平化（switch 调度器 + 状态变量）。
  3. 指令替换（等价指令序列）。
  4. 方法内联/拆分。

* 基于 dexlib2 的 `MutableMethodImplementation` 构建新指令列表，必须处理寄存器、try/catch、调试信息。

* 建议先做单策略 + 方法白名单，逐步扩展；每步都需真机验证 ART 校验通过。

**F34 Dex 属性查看**

* 解析 header：magic/version/checksum/signature/file\_size/header\_size/endian/string\_ids/type\_ids/proto\_ids/field\_ids/method\_ids/class\_defs/data/map\_off。

* 展示 dex 版本、方法数、类数、字符串数、大小；多 dex 汇总。

**F35 Smali 语法查询**

* 内置离线语法手册（Markdown/HTML 资源），按指令/寄存器/类型/注解分类，支持搜索与示例。

* 纯静态内容，成本低。

**F36 Smali 流程图**

* 解析方法指令 → 基本块划分 → 边构建（if/goto/switch/try）→ 图布局（Dagre/自写分层布局）。

* Compose Canvas 绘制，支持缩放/点击块跳转。

**F37 CodeOffset**

* 解析 `code_item` 的 `insns` 起始偏移与每条指令相对偏移；展示方法总字节、指令数、寄存器数。

* 适合定位崩溃 `CodeOffset`。

**F38 Smali IR 查看**

* dexlib2 `MethodImplementation.instructions` + `Instruction.format`，展示 opcode/操作数/十六进制；与 smali 对照。

**F42 VM 保护**

* 本质是把方法体转为自定义虚拟机字节码，运行时解释执行。

* 需：字节码转换器（smali 指令 → 自定义 ISA）、解释器（smali 注入或 JNI C 实现）、方法体替换桩。

* 极高难度且强对抗，建议只做「模板化演示」或不做；否则投入产出比极低。

**F44 Jar/Dex 单独控制流混淆**

* 复用 F33 引擎；入口独立（输入 jar/dex，输出 jar/dex）。

**F45 Dex 字符串解密**

* 识别解密方法（返回 String、参数少、被大量调用）→ 静态模拟执行（常量传播）→ 还原字符串 → 生成新 dex。

* 对复杂加密（AES + 反射）支持有限，提供「运行时解密」（需在设备上执行目标代码，风险高，暂不做）。

**F46 控制流防字符串一键解密**

* 组合：字符串加密（F11）+ 控制流混淆（F33）+ 反调试桩。

* 属于加固策略，不做独立技术，做成「策略组合预设」。

**F49 伪加密/反伪加密**

* ZIP 本地文件头 `general purpose bit flag` 的 bit0 置位表示加密但无实际加密数据 → 部分工具误判。

* 实现：解析 zip 中央目录 + 本地头，批量置位/清除 bit0；注意 `data descriptor` 与 CRC 不变。

* 输出新文件，保留原文件。

**F50 Dex2C**

* smali → 中间表示 → C 代码 → NDK 编译为 .so → 方法体替换为 JNI 调用。

* 需要 NDK 工具链与设备 ABI 匹配，工作量与风险极高；建议不做或仅支持简单方法。

**F54 函数抽取壳**

* 方法体抽离到加密段 + 运行时还原（需注入 loader，通常配合自定义 ClassLoader/Inline Hook）。

* 属于壳开发范畴，合规与技术风险都高；建议不做，或在文档中标注「不实现」。

**F57 一键随机签名**

* 生成随机 RSA 2048 密钥（`KeyPairGenerator`）→ 构造自签名 X.509 证书（BouncyCastle）→ 存 keystore（`KeyStore` PKCS12）→ apksig 签名。

* 提供「每次随机」与「固定随机（保存复用）」两种。

**F76 APK MCP 服务**

* 现有 `com.freefile.tools.ai.mcp.McpClient` 是客户端；新增服务端 `McpServer`（NanoHTTPD + JSON-RPC），把 APK 分析/签名/解包等能力暴露为 MCP 工具。

* 仅监听 `127.0.0.1`，带 token 鉴权；工具清单可配置；写操作需确认。

**F80 布局查看器**

* 非 root 方案：`AccessibilityService` 获取 `AccessibilityNodeInfo` 树（类名、bounds、文本、id）→ 浮层绘制边界 + 层级面板。

* root 方案：`uiautomator dump` + `dumpsys activity top`。

* 仅对「当前前台应用」生效；需用户显式开启无障碍权限。

**F88 Dex 虚拟化**

* 把方法体转为自定义字节码并在运行时解释；与 F42 同源，难度最高。

* 建议不做，文档标注为「长期探索项」。

***

### C6 资源、XML 与 SO（12 项）

| 编号  | 功能                       | 现状 | 核心思路                        | 工作量 | 优先级 |
| --- | ------------------------ | -- | --------------------------- | --- | --- |
| F05 | Res 资源混淆（自定义字典）          | ❌  | arsc+文件重命名 + 引用同步           | XL  | P2  |
| F09 | SO 查看字符常量                | ❌  | ELF 解析 .rodata/.dynstr      | M   | P1  |
| F15 | axml 反编译/回编译 + arsc 字符常量 | ❌  | axml 编解码 + arsc 字符串池        | L   | P0  |
| F29 | assets/res 资源加密保护        | ❌  | 内容加密 + 运行时解密桩               | XL  | P2  |
| F43 | Apk-Res 反混淆              | ❌  | 基于 arsc 值反推可读名              | L   | P2  |
| F48 | Arsc 文件编辑                | ❌  | arsc 解析/写回 + 表格编辑           | XL  | P2  |
| F55 | Apk-arsc 翻译              | ❌  | 字符串导出/导入 + 回写               | L   | P1  |
| F60 | 加密资源文件内容                 | ❌  | 与 F29 同源                    | XL  | P2  |
| F71 | Apk-XML 翻译模式             | ❌  | strings.xml 抽取/回写           | M   | P1  |
| F75 | SO 保护                    | ❌  | strip + section 加密 + loader | XL  | P2  |
| F79 | SO 文件编辑                  | ❌  | ELF section/hex 编辑          | L   | P2  |
| F81 | SO 文件对比                  | ❌  | section/symbol diff         | M   | P1  |

**F15 axml 反编译/回编译 + arsc 字符常量**

* axml：采用 apktool 的 `axml` 实现（`brut.androlib.res.decoder.AXmlResourceParser`）或自研解析器，输出可读 XML；回编译用同库编码。

* arsc：解析 `ResTable`（字符串池、包、类型、条目），展示「资源 ID → 名称 → 值」，支持导出字符串常量。

* UI：`AndroidManifest.xml` 解码查看/编辑/回编译；`resources.arsc` 树形浏览。

* 这是 C5/C6 的地基，优先做。

**F05 Res 资源混淆**

* 重命名 `res/**` 文件与目录（短名），同步更新 `resources.arsc` 中的文件路径字符串与 `AndroidManifest.xml` 引用。

* 自定义字典：字符集 + 长度策略；保证唯一性与合法文件名字符。

* 处理 `R.id`/`R.layout` 等引用（这些是 arsc 内部 ID，文件重命名不影响 ID，但路径字符串需更新）。

* 高风险：需大量机型验证，尤其 `getIdentifier` 反射用法。

**F09 SO 字符常量**

* 解析 ELF：`ELF` 头 → section headers → `.rodata`/`.dynstr`/`.data` → 提取可打印字符串（长度阈值可配）。

* 关联反汇编定位引用（可选，需 capstone/objdump）。

* UI：字符串列表 + 偏移 + 所属 section + 搜索。

**F29/F60 assets/res 资源加密保护**

* 内容级：遍历 assets/res 文件，AES/XOR 加密内容 → 生成解密桩（JNI 或 smali）→ 注入 `Application.attachBaseContext` 在启动时解密到内存/私有目录。

* 挑战：资源加载路径、`AssetManager` 访问、图片解码时机；通常需要壳级改造。

* 建议只做「assets 非资源文件」加密（风险低），res 加密标注为实验性。

**F43 Apk-Res 反混淆**

* 读取 arsc 的字符串池与资源值，结合 `AndroidManifest.xml` 与常见命名规则，为混淆资源生成可读别名并输出重命名映射（仅分析/预览，不强制回写）。

* 与 F05 互逆，可复用 arsc 编辑引擎。

**F48 Arsc 编辑**

* 完整 arsc 读写：字符串池（UTF-8/UTF-16 两种编码）、包结构、类型/条目、复杂值（引用/属性/样式/数组）。

* UI：树形 + 表格 + 搜索；修改后重新打包并更新 `resources.arsc`（保持不压缩）。

* 极高复杂度，需以 apktool 的 `brut.androlib.res.data` 为参考实现。

**F55 Apk-arsc 翻译**

* 导出：按 locale 提取所有字符串资源 → CSV/Excel（列：资源 ID、默认值、各语言值）。

* 导入：读取翻译表 → 回写 arsc 字符串池（可能需要新增 locale 配置）。

* 与 F71 协同：XML 翻译处理 `res/values*/strings.xml`，arsc 翻译处理已编译资源。

**F71 Apk-XML 翻译模式**

* 解包后定位 `res/values*/strings.xml`（或 AXML 解码后的文件），抽取 `<string>` 节点 → 表格编辑 → 回写。

* 支持新增语言目录（`values-ru` 等）与格式化占位符校验（`%1$s` 数量一致）。

**F75 SO 保护**

* strip 符号表（`llvm-strip` 或自研移除 `.symtab`/`.strtab`）。

* section 加密 + 自定义 loader（`.init_array` 中解密）。

* 需处理重定位、GOT/PLT；风险高，建议仅提供 strip 与字符串加密 MVP。

**F79 SO 编辑**

* ELF 结构树（header/program headers/section headers/symbols/relocations）→ 十六进制编辑区 → 保存。

* 修改 section 大小/偏移需重排，风险高；先支持「等长字节替换」。

**F81 SO 对比**

* 比对 ELF section 列表（名称/大小/偏移）、导出符号表、`.rodata` 字符串集合；输出差异报告。

* 比字节级更适合理解版本变化。

***

### C7 媒体处理与播放（7 项）

| 编号  | 功能                  | 现状 | 核心思路                          | 工作量 | 优先级 |
| --- | ------------------- | -- | ----------------------------- | --- | --- |
| F07 | 视频转码/剪切/提取音视频流      | 🟡 | ffmpeg 命令构建器                  | L   | P1  |
| F59 | 音乐播放器               | 🟡 | Media3 + MediaSessionService  | M   | P0  |
| F87 | 流媒体播放 + 投屏          | 🟡 | ExoPlayer + Media3 Cast       | L   | P2  |
| F92 | 图片编辑器与图片工具箱         | ❌  | Compose Canvas + Bitmap 管线    | XL  | P1  |
| F96 | 音乐库与音频工具箱           | ❌  | MediaStore + Room 歌单 + ffmpeg | L   | P1  |
| F97 | 视频播放（字幕/音轨/小窗/继续观看） | 🟡 | ExoPlayer 轨道选择 + PiP          | M   | P0  |
| F98 | 图片工具箱增强             | ❌  | 批量/转 PDF/长图/抽帧/对比/图标/EXIF     | L   | P1  |

**F07 视频转码与提取**

* `com.freefile.tools.media.FfmpegCommandBuilder`：封装常用命令。

* 能力：转码（H.264/H.265/VP9）、剪切（`-ss/-to`，优先关键帧对齐）、提取音频（`-vn -acodec`）、提取视频流（`-an`）、改分辨率/码率/帧率、GIF 导出。

* 长任务走 `LongTaskManager` + 前台通知；进度解析 ffmpeg `-progress pipe:1`。

* 输出到同目录，冲突走 `ConflictPolicy`。

**F59 音乐播放器**

* 用 Media3 `ExoPlayer` + `MediaSessionService` 做后台播放与通知栏控制。

* UI：底部迷你播放条 + 全屏播放页（封面/歌词/进度/循环模式/倍速/定时关闭）。

* 播放列表来自「当前目录音频」或 F96 歌单。

**F87 流媒体播放 + 投屏**

* 流媒体：ExoPlayer 支持 HLS/DASH/RTSP（`media3-exoplayer-hls/dash/rtsp`），网络 URL 输入入口。

* 投屏：`media3-cast` + Cast SDK，检测 Chromecast；DLNA 可选 Cling（注意依赖体积）。

**F92 图片编辑器与工具箱**

* 编辑器：裁剪（自由/比例）、旋转/翻转、缩放、滤镜（亮度/对比度/饱和度/锐化/模糊）、涂鸦/文字/马赛克、撤销栈。

* 实现：`Bitmap` + `Canvas`/`ColorMatrix`；大图用 `BitmapRegionDecoder` 分块；滤镜用 RenderScript 替代方案（Compose/AgSL 或纯 Kotlin 像素循环）。

* 网格/像素切图：按行列或像素尺寸切分，支持拖动分割线。

* 输出：ZIP 打包（zip4j）或逐张保存；保留 EXIF 可选。

**F96 音乐库与音频工具箱**

* 音乐库：MediaStore 查询音频（标题/艺术家/专辑/时长/封面），Room 存歌单与播放历史。

* 音频工具箱（ffmpeg）：格式转换、剪切、合并、变速（`atempo`）、响度标准化（`loudnorm`）、提取声道。

* 均衡器：`android.media.audiofx.Equalizer` 绑定音频会话。

* 睡眠定时：协程倒计时后暂停。

**F97 视频播放增强**

* 字幕：加载外挂 `.srt/.ass`（ExoPlayer `SubtitleConfiguration`），样式设置。

* 音轨：`Player.getCurrentTracks()` 选择音频/字幕轨。

* 小窗：`PictureInPictureParams`（Activity 声明 `supportsPictureInPicture`）。

* 继续观看：Room 记录 `(path, position, duration, updatedAt)`，打开时续播。

* 播放设置：倍速、循环、手势亮度/音量、屏幕方向锁定。

**F98 图片工具箱增强**

* 批量处理：批量压缩/改尺寸/转格式/加水印。

* 图片转 PDF：`PdfDocument` 逐页绘制（A4/原图比例）。

* 长图拼接：纵向/横向拼接，Canvas 绘制。

* 提取帧：`MediaMetadataRetriever.getFrameAtTime` 按时间点抽帧。

* 图片对比：并排/滑动/差异图（像素 diff 高亮）。

* 图标密度：一键生成 mdpi\~xxxhdpi 各尺寸。

* EXIF：读取/编辑（`ExifInterface`），支持 GPS/时间/方向。

***

### C8 文档与电子书（2 项）

| 编号  | 功能                    | 现状 | 核心思路                                  | 工作量 | 优先级 |
| --- | --------------------- | -- | ------------------------------------- | --- | --- |
| F53 | PDF↔Word/PPT/Excel/长图 | ❌  | PdfRenderer/PDFBox + POI + WebView 打印 | XL  | P2  |
| F95 | 电子书/漫画阅读器             | ❌  | 自研解析 + 分页渲染 + TTS                     | XL  | P2  |

**F53 文档互转**

* PDF→长图：`PdfRenderer` 逐页渲染 → 纵向拼接 Bitmap。

* PDF→Word/PPT/Excel：设备端无高保真转换引擎。可行方案：

  * 文本型 PDF：PDFBox 提取文本/表格 → POI 生成 docx/xlsx（保真度中）。

  * 版式复杂：建议接可选云端/PC 端转换，或明确标注「仅文本提取」。

* Word→PDF：POI 读取 docx → 生成 HTML → `WebView.createPrintDocumentAdapter` 通过 `PrintManager` 输出 PDF（保真度中）。

* 长图→PDF：图片序列生成 PDF（`PdfDocument`）。

* 统一在 `com.freefile.tools.docs.ConvertActivity`，全部标注保真度等级。

**F95 电子书/漫画阅读器**

* 格式解析（自研，避免重型依赖）：

  * EPUB：ZIP → `META-INF/container.xml` → OPF（spine/manifest）→ XHTML 页面，WebView 渲染 + CSS 主题注入。

  * FB2：单 XML，解析 `<section>/<p>/<image>` → 转 XHTML。

  * TXT：编码探测（F08）+ 分页（按字符/高度）。

  * CBZ/CB7/CBT：ZIP/7z/tar 内的图片序列；CBR：junrar。

* 阅读器 UI：目录、进度、主题（日间/夜间/护眼/纸张）、字号/行距/边距、翻页模式（仿真/滑动/滚动）、书签、最近阅读（Room）。

* 朗读：`TextToSpeech` 逐段朗读，支持语速/音色。

* 漫画：双页/单页/竖向连续、缩放、预加载相邻页。

***

### C9 安全与密码工具（3 项）

| 编号  | 功能           | 现状 | 核心思路                  | 工作量 | 优先级 |
| --- | ------------ | -- | --------------------- | --- | --- |
| F12 | 字符串转换工具箱     | ❌  | 纯 Kotlin 编解码集合        | S   | P0  |
| F93 | 二维码/条码生成与识别  | ❌  | ZXing + CameraX/MLKit | M   | P1  |
| F94 | 密码箱（多算法离线工具） | ❌  | BouncyCastle + 自研编码   | XL  | P1  |

**F12 字符串转换工具箱**

* 纯本地：Base64、URL 编码、Hex、Unicode（`\uXXXX`）、HTML 实体、二进制、大小写、去空白/去重/排序、时间戳转换、UUID、MD5/SHA1/SHA256。

* UI：输入/输出双栏 + 一键复制 + 历史记录（DataStore，最多 N 条）。

**F93 二维码/条码**

* 生成：ZXing `QRCodeWriter`/`MultiFormatWriter`，内容类型模板：文本、URL、WiFi（`WIFI:T:WPA;S:...;P:...;;`）、联系人（vCard）、短信、电话、地理位置、日历事件。

* 识别：从图片解码（ZXing `MultiFormatReader`）+ 相机实时扫描（CameraX + MLKit Barcode 或 ZXing CaptureActivity）。

* 样式：纠错级别、尺寸、颜色、Logo（可选）。

* 入口：图片工具箱 + 独立工具项。

**F94 密码箱**

* 全部离线，纯 Kotlin/BouncyCastle：

  * 编码：Base64/Base32/Base58/Base85/Base91、摩斯电码、二进制、HTML 实体。

  * 古典密码：凯撒、维吉尼亚、栅栏、培根、Atbash、ROT13。

  * 对称：AES（CBC/GCM，PKCS7）、DES/3DES、XOR（含密钥）。

  * 哈希：MD5/SHA1/SHA256/SHA512/HMAC，文件哈希。

  * TOTP/HOTP：RFC 6238/4226，二维码导入 otpauth URI。

  * JWT：解析（header/payload/signature）、签发、验签（HS256/384/512、RS256）。

  * PEM/DER/JWK：互转（BouncyCastle）、RSA/ECC 密钥解析与检查（位数/曲线/有效期）。

* UI：分组列表 + 表单 + 结果面板；敏感结果支持「隐藏/显示」与自动清空剪贴板。

***

### C10 系统与设备工具（8 项）

| 编号  | 功能                     | 现状 | 核心思路                                    | 工作量 | 优先级 |
| --- | ---------------------- | -- | --------------------------------------- | --- | --- |
| F51 | 屏幕取色器                  | ❌  | MediaProjection/Accessibility 截图 + 取色浮层 | M   | P1  |
| F52 | 屏幕标尺                   | ❌  | 悬浮窗 + 触摸测量                              | S   | P2  |
| F63 | Activity 记录            | ❌  | AccessibilityService 监听窗口变化             | M   | P1  |
| F64 | Shizuku 安装 apk/apks    | 🟡 | Shizuku `pm install` / 会话安装             | M   | P0  |
| F73 | 分贝测试仪                  | ❌  | AudioRecord RMS → dB                    | S   | P2  |
| F85 | 应用管理（批量冻结/禁用/启用/卸载/提取） | ❌  | PackageManager + ShellEngine(pm)        | L   | P0  |
| F86 | 应用详情（权限/组件/AppOps/数据）  | ❌  | PackageManager + AppOpsManager + pm     | XL  | P1  |
| F89 | 进程管理                   | ❌  | /proc 扫描 / ps + force-stop              | M   | P1  |

**F51 屏幕取色器**

* 权限路径：`MediaProjection` 截屏 → `ImageReader` 取像素；或 Android 11+ `AccessibilityService.takeScreenshot`。

* 浮层：`WindowManager` 全屏透明 view，触摸点放大镜 + 色值（HEX/RGB/HSL）→ 点击复制。

* 提供「暂停/继续」「历史颜色」。

**F52 屏幕标尺**

* 悬浮窗画尺子（横/竖/对角线），触摸拖动测量；支持 cm/inch 校准（输入已知长度换算 DPI）。

**F63 Activity 记录**

* `AccessibilityService` 监听 `TYPE_WINDOW_STATE_CHANGED`，记录包名/Activity/时间/前后台；Room 存储 + 列表/搜索/导出。

* 替代方案（root）：轮询 `dumpsys activity activities`。

**F64 Shizuku 安装 apk/apks**

* 单 apk：`Shizuku.newProcess(["pm","install","-r",path])`。

* apks：`pm install-create` → `install-write`（每个 split）→ `install-commit`。

* 无 Shizuku 时降级到 `PackageInstaller` Session API。

* 校验：签名一致性、ABI 匹配、版本降级提示。

**F85 应用管理**

* 列表：`PackageManager.getInstalledApplications/getInstalledPackages`，区分系统/用户应用，支持搜索/排序/多选。

* 禁用/启用：`setApplicationEnabledSetting`（用户应用可直接；系统应用需 root/Shizuku）。

* 冻结：root/Shizuku `pm disable-user --user 0 <pkg>` 或 `pm suspend`。

* 卸载：`Intent.ACTION_DELETE`（用户确认）或 Shizuku `pm uninstall`。

* 提取安装包：`applicationInfo.sourceDir` + `splitSourceDirs`，复制到目标目录，支持「含 split」打包为 ZIP/APKS。

* 批量操作需二次确认 + 结果汇总。

**F86 应用详情**

* 基本信息：包名、版本、UID、target/minSdk、ABI、安装/更新时间、签名证书摘要。

* 权限：`requestedPermissions` + `requestedPermissionsFlags`（已授予/未授予），支持跳转系统权限页。

* 组件：`GET_ACTIVITIES/SERVICES/RECEIVERS/PROVIDERS` 列出并支持详情（exported、intent-filter）。

* AppOps：`AppOpsManager` 查询常用 op 模式（允许/忽略/询问）。

* 数据操作：清数据（`pm clear`）、备份/恢复（root `tar` 或 Shizuku）；无权限时明确提示。

* 入口：应用管理列表项 → 详情页。

**F89 进程管理**

* 枚举：`ActivityManager.getRunningAppProcesses()`（受限）+ root/Shizuku 读 `/proc` 或 `ps -A -o pid,ppid,user,rss,args`。

* 展示：进程名、PID、PPID、用户、内存、关联应用；排序/搜索/过滤系统进程。

* 操作：`am force-stop <pkg>`、`kill -9 <pid>`（root）；结束前确认。

***

## 5. 建议实施路线（不绑定具体日期）

| 阶段        | 目标        | 包含项                                                                                                 |
| --------- | --------- | --------------------------------------------------------------------------------------------------- |
| 2.0 基础设施  | 打通公共能力    | 3.1 NativeToolRunner、3.2 TempWorkspace/RandomAccess、3.3 任务持久化、3.4 PathGuard、3.5 UI 组件、依赖引入          |
| 2.1 基础缺口  | 高频刚需      | C1 全部、C2 F31/F67/F82、C4 F40/F61/F78、C10 F64/F85、C3 F70                                              |
| 2.2 逆向地基  | 解包/编解码/签名 | F15、F34、F21、F27、F57、F04、F01、F28、F49、F48(读)                                                          |
| 2.3 逆向进阶  | 编辑与注入     | F02、F24、F13、F32、F35–F38、F10、F16、F19、F55、F71、F81、F09                                                 |
| 2.4 媒体与文档 | 消费级功能     | F59、F97、F07、F96、F92、F98、F06、F77、F91、F58、F93、F94、F12                                                 |
| 2.5 系统与长尾 | 系统工具与高难项  | F63、F51、F52、F73、F86、F89、F47、F56、F66、F08、F68、F99、F100、F41、F83、F76、F80                                |
| 2.6 高难探索  | 风险自评后再决定  | F03/F11/F18/F22/F23/F26/F33/F44/F45/F46/F42/F50/F54/F88/F05/F29/F43/F60/F75/F79/F30/F62/F90/F95/F53 |

> 说明：2.6 多为字节码级改写、壳对抗或需重型引擎的功能，建议每一项先做技术验证（PoC）再决定是否进入正式排期。

***

## 6. 关键技术风险与对策

| 风险                     | 影响              | 对策                                              |
| ---------------------- | --------------- | ----------------------------------------------- |
| 原生二进制体积与 ABI           | APK 膨胀          | 按 ABI 拆分 `splits`/`abiFilters`；二进制按需下载（可选服务端）   |
| dex 指令级改写破坏 ART 校验     | 生成的 APK 无法安装/闪退 | 每一步回包后 `apksig` 验证 + 真机安装冒烟；提供「还原」与「仅预览」        |
| arsc/axml 重写错误         | 资源错乱、无法解析       | 优先复用 apktool 成熟实现；写回后自动校验并保留备份                  |
| ffmpeg 许可证             | GPL 传染          | 使用 LGPL 构建（禁用 GPL 组件），或仅调用系统 `MediaCodec` 做简单转码 |
| sora-editor LGPL       | 分发合规            | 动态链接 + 保留 LICENSE/NOTICE；或改用 Apache-2.0 的编辑器    |
| 无障碍/MediaProjection 权限 | 功能不可用           | 提供分步引导与降级（如无无障碍则用 root）                         |
| Android 15 16KB 页对齐    | 新系统安装失败         | F27 强制 16KB 对齐 so，作为打包默认                        |
| 大文件 OOM                | 崩溃              | 统一 `readPrefix` + 流式 + `RandomAccess`，禁止全量读     |
| 逆向功能的合规争议              | 上架/法务风险         | 定位为「本地文件分析工具」，不内置破解服务、不上传用户文件；首次使用展示合规声明        |

***

## 7. 与现有优化文档的关系

本方案只回答「功能怎么实现」，`.trae/documents/optimization_and_feature_proposal.md` 中的 P0 缺陷（编辑器截断、引擎缓存键、覆盖删除、移动未 rename、Key 明文、明文流量、大文件读入、TransferManager 生命周期）是上述功能能否稳定运行的前提，**建议在 2.0 阶段一并修复**，否则新增功能会放大既有问题。

***

## 8. 覆盖自查表（100/100）

| 原清单行号     | 功能摘要                          | 编号   |
| --------- | ----------------------------- | ---- |
| L51       | Dex/Jar/Smali 互转              | F01  |
| L52       | Dex 合并、分割                     | F02  |
| L53       | Apk/dex/jar 混淆与字符串加密          | F03  |
| L54       | Apk 签名、共存                     | F04  |
| L55       | Res 资源混淆                      | F05  |
| L56       | PDF 预览合并加密分割提取解密删页            | F06  |
| L57       | 视频转码、剪切、提取流                   | F07  |
| L58       | 文件夹 GBK↔UTF-8                 | F08  |
| L59       | SO 查看字符常量                     | F09  |
| L60       | 加固判断 + Dex 批量删除类              | F10  |
| L61       | 高兼容性字符串加密                     | F11  |
| L62       | 字符串转换工具箱                      | F12  |
| L63       | Smali 转 Java                  | F13  |
| L64       | 一键 Xposed 检测/弹窗               | F14  |
| L65       | axml 反编译/回编译、arsc 字符常量        | F15  |
| L66       | 一键添加 LOG                      | F16  |
| L67       | 字符串解密 LOG、Dex 换包名             | F17  |
| L68       | 多种 Apk 字符串加密方案                | F18  |
| L69       | 禁止截屏、崩溃日志                     | F19  |
| L70       | XML 文本格式化                     | F20  |
| L71       | Dex 查看字符常量                    | F21  |
| L72       | 超级混淆 3.0                      | F22  |
| L73       | DEX 混淆对抗                      | F23  |
| L74       | Dex 编辑 Plus                   | F24  |
| L75       | Smali/Java/AXML 语法高亮          | F25  |
| L76       | 提取混淆字典、加密资源 ID                | F26  |
| L77       | Apk 对齐优化                      | F27  |
| L78       | Dex 批量修复                      | F28  |
| L79       | assets/res 资源加密保护             | F29  |
| L80       | Dex 文件对比                      | F30  |
| L81       | 文本文件对比                        | F31  |
| L82       | class/jar 反编译                 | F32  |
| L83       | 控制流混淆 5.0                     | F33  |
| L84       | Dex 属性查看                      | F34  |
| L85       | Smali 语法查询                    | F35  |
| L86       | Smali 流程图                     | F36  |
| L87       | Smali CodeOffset              | F37  |
| L88       | Smali IR                      | F38  |
| L89       | SVG↔VectorDrawable            | F39  |
| L90       | JSON 工具                       | F40  |
| L91       | NPMan 网络测试                    | F41  |
| L92       | Apk-VM 保护                     | F42  |
| L93       | Apk-Res 反混淆                   | F43  |
| L94       | Jar/Dex 单独控制流混淆               | F44  |
| L95       | Apk-Dex 字符串解密                 | F45  |
| L96       | 控制流防字符串一键解密                   | F46  |
| L97       | Apks/Xapk 转 Apk               | F47  |
| L98       | Arsc 文件编辑                     | F48  |
| L99       | Apk 伪加密/反伪加密                  | F49  |
| L100      | Dex2C                         | F50  |
| L101      | 屏幕取色器                         | F51  |
| L102      | 屏幕标尺                          | F52  |
| L103      | PDF↔Word/PPT/Excel/长图         | F53  |
| L104      | 函数抽取壳                         | F54  |
| L105      | Apk-arsc 翻译                   | F55  |
| L106      | Apk 对比、Manifest 对比            | F56  |
| L107      | 随机签名                          | F57  |
| L108      | 字体预览器                         | F58  |
| L109      | 音乐播放器                         | F59  |
| L110      | 加密资源文件内容                      | F60  |
| L111/L112 | Hex 编辑器（去重）                   | F61  |
| L113      | 数据复用优化                        | F62  |
| L114      | Activity 记录                   | F63  |
| L115      | Shizuku 安装 apk/apks           | F64  |
| L116      | Shizuku 访问 Android/data       | F65  |
| L117      | 文件夹对比                         | F66  |
| L118      | 多压缩格式                         | F67  |
| L119      | 文本批量合并                        | F68  |
| L120      | 终端模拟器                         | F69  |
| L121      | 网络存储 FTP/FTPS/SFTP/SMB/WebDAV | F70  |
| L122      | Apk-XML 翻译模式                  | F71  |
| L123      | ROOT 访问文件系统                   | F72  |
| L124      | 分贝测试仪                         | F73  |
| L125      | 数据库文件编辑器                      | F74  |
| L126      | SO 保护                         | F75  |
| L127      | APK MCP 服务                    | F76  |
| L128      | Markdown 预览器                  | F77  |
| L129      | HTML 预览器                      | F78  |
| L130      | SO 文件编辑                       | F79  |
| L131      | 布局查看器                         | F80  |
| L132      | SO 文件对比                       | F81  |
| L133      | 十六进制对比                        | F82  |
| L134      | 局域网传输                         | F83  |
| L135      | 点九图片编辑器                       | F84  |
| L136      | 应用管理                          | F85  |
| L137      | 应用详情                          | F86  |
| L138      | 流媒体播放 + 投屏                    | F87  |
| L139      | Dex 虚拟化                       | F88  |
| L140      | 进程管理                          | F89  |
| L141      | OFD 预览器                       | F90  |
| L142      | Office 预览                     | F91  |
| L143      | 图片编辑器与工具箱                     | F92  |
| L144      | 二维码/条码                        | F93  |
| L145      | 密码箱                           | F94  |
| L146      | 电子书/漫画阅读器                     | F95  |
| L147      | 音乐库与音频工具箱                     | F96  |
| L148      | 视频播放增强                        | F97  |
| L149      | 图片工具箱增强                       | F98  |
| L150      | 默认打开方式                        | F99  |
| L151      | 下载器与内置浏览器                     | F100 |

