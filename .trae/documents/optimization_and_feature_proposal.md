# FreeFile 新功能与优化建议（代码审查版）

> 审查日期：2026-11-06
> 代码基线：`app/src/main/java` 下 132 个 Kotlin 文件、36,272 行；中英文资源各 927 条；单元测试 5 个
> 审查方式：逐模块阅读源码（VFS / 文件操作 / UI / 搜索 / Agent / 设置 / 构建配置），结论均标注证据位置
> 文档目的：给出一份"可直接排期"的优化与功能清单，避免凭印象堆功能

***

## 0. 结论摘要

当前功能面已经非常完整（双窗格、Root/Shizuku、远程存储、压缩、终端、脚本、查看器、加密、Agent、Gallery），**真正的短板不在功能数量，而在长任务可靠性、跨引擎一致性、大文件安全和工程化**。

建议优先顺序（详细论证见第 2、3 节）：

| #  | 事项                        | 类型  | 价值                    | 复杂度 |
| -- | ------------------------- | --- | --------------------- | --- |
| 1  | 修复编辑器大文件保存截断源文件           | 缺陷  | 数据安全，必做               | S   |
| 2  | 修复 `EngineSelector` 引擎缓存键 | 缺陷  | 引擎选择正确性 / 减少重复探测      | S   |
| 3  | 覆盖冲突改为"先入回收站"             | 缺陷  | 防永久误删                 | S   |
| 4  | 同引擎移动改用 `rename`          | 优化  | 大文件移动从 O(n) 拷贝降到 O(1) | S   |
| 5  | 传输任务持久化 + 前台服务 + 断点续传     | 优化  | 后台任务不再丢失，体验质变         | L   |
| 6  | API Key 加密存储 + 关闭云备份泄露面   | 安全  | 隐私承诺兑现                | S–M |
| 7  | 大文件统一限长/流式读取              | 缺陷  | 避免 OOM 与卡死            | M   |
| 8  | 搜索防抖 + 预编译匹配 + 增量索引       | 优化  | 搜索从"可用"到"顺手"          | M   |
| 9  | 标签系统一级化（复用现有数据）           | 新功能 | 低成本差异化                | M   |
| 10 | 文件夹对比与同步                  | 新功能 | 双窗格的自然延伸              | M–L |

***

## 1. 审查基线

| 维度     | 现状                                                                                               |
| ------ | ------------------------------------------------------------------------------------------------ |
| 架构     | 单模块 app，MVI + Compose，包边界清晰（`vfs` / `operations` / `ui` / `tools` / `data`）                      |
| VFS    | `LocalEngine`、`ShellEngine`（Root/Shizuku）、`ArchiveEngine`、`RemoteEngine`（WebDAV/FTP/SMB/S3）      |
| 任务调度   | `TransferManager` 应用级协程单例，内存态任务列表                                                                |
| 持久化    | Room 主库 + Agent 独立库；DataStore 两份（主设置 / Agent 设置）                                                 |
| 依赖     | 无 WorkManager、无 MediaSession（`media3-session`）、无 SSH/SFTP、无 R8 混淆                                |
| 工程     | `targetSdk 33`、`versionCode 1`、release 未签名未压缩、无 lint / CI、5 个单测                                  |
| 代码体量热点 | `MainScreen.kt` 2326 行、`Dialogs.kt` 1819 行、`ToolTrayScreen.kt` 1696 行、`TerminalScreen.kt` 1274 行 |

总体判断：核心抽象（`FileEngine` / `VfsEntry` / `FileOperations`）是健康的，后续功能可以复用；问题集中在抽象之外——**保存语义、冲突语义、长任务生命周期、搜索实现细节**。

***

## 2. 代码审查发现

### 2.1 P0：正确性与数据安全

#### P0-1 编辑器打开 >1MB 文件后保存会截断源文件

- 证据：[TextEditorScreen.kt](../../app/src/main/java/com/freefile/ui/editor/TextEditorScreen.kt) 加载逻辑第 148–168 行：先 `readBytes()` 读全文件，再 `raw.copyOf(min(raw.size, 1MB))` 截断。
- 同一文件保存逻辑第 265–280 行：直接 `engine.openOutputStream(filePath)` 写入当前 `content`。
- 关键点：`fileTooLarge` 只用于提示和显示"流畅模式"，**没有把编辑器设为只读**；`readOnly` 只对压缩包 / 非绝对路径 / 远程路径生效。
- 影响：用户打开 2MB 文本 → 只看到前 1MB → 保存 → 后 1MB 被永久覆盖，且无提示。
- 建议：
  - 最小修复：`readOnly = result.second || result.third.second`，大文件禁止原地保存。
  - 更完整：改为分页/分段编辑，保存时按段拼回；或提供"另存为"并提示原文件未被修改。
  - 同类风险：[RichEditorScreen.kt](../../app/src/main/java/com/freefile/tools/richeditor/RichEditorScreen.kt) 第 129 行整文件读入内存，超大文件有 OOM 风险。

#### P0-2 `EngineSelector` 的引擎缓存键计算错误

- 证据：[EngineSelector.kt](../../app/src/main/java/com/freefile/vfs/EngineSelector.kt) 第 46–69 行：
  - 读取缓存用完整路径 `engineCache[path]`；
  - 写入缓存却用 `path.substringBefore('/', path).ifEmpty { "/" }`，对绝对路径 `/storage/emulated/0` 结果是 `"/"`。
- 影响：
  1. 缓存几乎永远不命中（查找键与写入键不一致），每次 `select()` 都重复探测；
  2. 唯一的 `"/"` 键一旦写入，就会把某个引擎"固化"给根路径；
  3. Root/Shizuku 状态变化后缓存不失效（`setMode` 以外没有清理入口）。
- 建议：缓存键改为"路径所属目录 + 访问模式代际"，例如 `"$modeEpoch:${path.substringBeforeLast('/')}"`；使用 LRU（容量 256–512）；在 Root/Shizuku 授权状态变化时清空。
- 另注意：`select()` 内部直接调用 `LocalEngine.canAccess()`（`File.canRead()`），而 `FileViewModel.createFolder / rename` 在 `viewModelScope`（主线程）调用 `select()`，存在主线程磁盘探测，建议统一切到 IO。

#### P0-3 覆盖冲突直接永久删除目标文件

- 证据：[FileOperations.kt](../../app/src/main/java/com/freefile/operations/FileOperations.kt) 第 133–135 行：`action == OVERWRITE` 时执行 `dstEngine.delete(destPath, recursive = true)` 再复制。
- 影响：项目已有回收站，但覆盖路径完全绕过了它；用户误选"覆盖"后原文件不可恢复，属于直接的数据丢失事故。
- 建议：
  - 覆盖前把旧目标移入回收站（复用 `Repository.moveToTrash` 或抽成 `TransferManager.enqueueTrash`），回收站配额 + 自动清理；远程目标不要走"下载回本地回收站"（大文件代价过高），改为远端重命名到隐藏的 `.trash/` 目录；
  - 或在冲突对话框中增加"覆盖前备份（推荐）"开关，默认开启；
  - 大目录覆盖时先做一次磁盘空间预估，空间不足直接拒绝。

#### P0-4 "移动"并未走同引擎 `rename`

- 证据：[FileOperations.kt](../../app/src/main/java/com/freefile/operations/FileOperations.kt) 第 166–184 行：注释写"同引擎同分区优先 rename"，实现却是无条件 `copy()` 再删除源。
- 影响：同一分区移动 5GB 文件会完整复制一遍（约 2 倍 IO + 峰值双份空间），失败时还可能留下半成品；根目录间移动尤其慢。
- 建议：
  1. 源与目标同为 `LocalEngine` 且同一 `File.stores` 卷 → `rename()`，O(1)；
  2. Root/Shizuku 同引擎 → 直接 `mv`；
  3. 其余走 copy + 删除，并在删除前校验目标存在、大小一致（可选哈希）；
  4. 跨引擎移动保持现有语义，但进度要按字节回报（当前按文件）。

#### P0-5 Agent API Key 明文存储且会被云备份

- 证据：
  - [AgentSettings.kt](../../app/src/main/java/com/freefile/tools/ai/data/AgentSettings.kt) 第 67–69 行：`apiKey` 直接写入普通 DataStore。
  - [AndroidManifest.xml](../../app/src/main/AndroidManifest.xml) 第 51 行：`android:allowBackup="true"`。
  - [data\_extraction\_rules.xml](../../app/src/main/res/xml/data_extraction_rules.xml) 与 [backup\_rules.xml](../../app/src/main/res/xml/backup_rules.xml) 均为空模板，未排除任何目录。
- 影响：Agent 的 Key、会话、操作日志（含路径）会被系统云备份带走，与"Key 仅保存在本机"的产品承诺不一致。
- 建议：
  - 立即：`allowBackup=false`，或在备份规则中排除 DataStore / Agent 数据库；
  - 中期：Key 迁移到 `EncryptedSharedPreferences`（AndroidX Security）或 Keystore + 数据库密文；
  - 可选：解锁 Agent 设置时要求生物识别。

#### P0-6 对外暴露面偏大 + 全局明文流量

- 证据：
  - [AndroidManifest.xml](../../app/src/main/AndroidManifest.xml) 第 61 行 `usesCleartextTraffic="true"`，且 [network\_security\_config.xml](../../app/src/main/res/xml/network_security_config.xml) 第 17–22 行 `base-config` 也是 `cleartextTrafficPermitted="true"`，使前面的私网白名单实际失效，等于全局允许明文；
  - 第 216–229 行点九编辑器 `exported="true"` 且带 `VIEW image/png` 过滤器（PROGRESS 已标为开源前 P0）；
  - 第 129–150 行 `OpenWithActivity` 以 `*/*` 接收 VIEW/SEND/SEND\_MULTIPLE；
  - PDF / 网页查看器同样 `exported="true"` 且带 BROWSABLE 过滤器。
- 建议：
  - 明文流量改为 `networkSecurityConfig` 仅允许私网网段（快传），其余 HTTPS；
  - 点九编辑器改为 `exported=false` 或移除 VIEW 过滤器；
  - 对外部传入的路径/URI 统一走 `PathGuard` 校验，避免任意文件读取与路径穿越。

#### P0-7 大文件存在多处"全量读入内存"

| 位置                                                                                                         | 写法                                  | 风险                           |
| ---------------------------------------------------------------------------------------------------------- | ----------------------------------- | ---------------------------- |
| [SearchEngine.kt](../../app/src/main/java/com/freefile/search/SearchEngine.kt) 第 155–160 行                 | 先 `readBytes()`，再截断 4MB             | 100MB 文本 → 100MB 堆内存         |
| [TextEditorScreen.kt](../../app/src/main/java/com/freefile/ui/editor/TextEditorScreen.kt) 第 156 行          | 全量 `readBytes()` 后截断 1MB            | 同上，且触发 P0-1                  |
| [FileOperations.kt](../../app/src/main/java/com/freefile/operations/FileOperations.kt) 第 257–259 行         | `readText()` 全量读入（当前仓库内无调用方，属潜在死代码） | 后续功能一旦复用即 OOM，建议直接改成限长/流式或删除 |
| [TextEditTools.kt](../../app/src/main/java/com/freefile/tools/ai/tool/TextEditTools.kt) 第 74/169/260/332 行 | 多次 `readBytes()`                    | 同上                           |
| [ScriptScreen.kt](../../app/src/main/java/com/freefile/ui/script/ScriptScreen.kt) 第 66 行                   | `readBytes().take(maxBytes)`        | 先读完再取前缀，没有省内存                |
| [LuaEngine.kt](../../app/src/main/java/com/freefile/script/LuaEngine.kt) 第 104 行                           | `readBytes()`                       | 脚本读大文件 OOM                   |

- 建议：抽一个 `readPrefix(input, maxBytes)` 工具（读满即停、不扩容），统一替换上述读法；内容搜索改为流式逐块匹配（支持二进制尽早跳过）。

#### P0-8 `TransferManager` 任务生命周期与线程安全

- 证据：[TransferManager.kt](../../app/src/main/java/com/freefile/operations/TransferManager.kt)
  - 第 23–38 行：任务只存在内存（`_tasks` / `jobs`），进程被杀即丢失，没有落库也没有 Service；
  - 第 38 行声明普通 `HashMap`，第 149、219、223 行被不同线程读写，无同步；
  - 第 165–180 行：完成回调靠每 200ms 轮询任务列表；
  - 第 199、227–229 行：每次进度回调都 `_tasks.update { list -> list.map { ... } }`，全量复制列表。
- 影响：后台被系统回收后大文件任务无声消失；并发入队/取消有竞态；多任务同时跑时进度刷新开销放大。
- 建议：
  - `TransferTaskEntity` 落 Room（状态、参数、进度、错误、创建时间）；
  - 前台服务（`FOREGROUND_SERVICE_DATA_SYNC` 权限已在 Manifest 声明但无 Service）持有通知与进度；
  - 完成后用 `Job.join()` 或 `CompletableDeferred` 替代轮询；
  - 每个任务独立 `StateFlow<TransferProgress>`，或至少 100ms 合并一次；
  - 中断恢复：启动时读取未完成任务，提示"继续/丢弃"。

***

### 2.2 P1：性能与体验

#### 搜索

| 问题                      | 证据                                                                                                                       | 建议                                                            |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------- |
| 每次按键都触发搜索               | [MainScreen.kt](../../app/src/main/java/com/freefile/ui/MainScreen.kt) 第 2199–2201 行 `onValueChange = { vm.search(it) }` | 300ms 防抖 + 至少 2 字符；深度搜索改为"回车/按钮"触发                            |
| 每个文件都新建 `Regex`         | [SearchEngine.kt](../../app/src/main/java/com/freefile/search/SearchEngine.kt) 第 98–114 行                                | 先编译一次 Matcher，循环复用；通配符可转成简单前缀/后缀判断                            |
| 索引正则搜索 `loadAll()`      | 第 225–229 行                                                                                                              | 加 Room FTS4 或至少按前缀/后缀 SQL 预筛，再内存匹配                            |
| 索引只能全量重建                | 第 255–299 行                                                                                                              | 增量索引：`FileChangeBus` 触发的目录局部更新；增加忽略规则（`.nomedia`、缓存目录、大目录黑名单） |
| 实时搜索固定使用根路径的引擎          | 第 192 行 `val engine = EngineSelector.select(root)`，之后所有层级复用同一引擎                                                          | 子目录逐级 `select(node.path)`，或按目录缓存引擎（否则需要 Root 的子目录会被静默跳过）      |
| 结果上限写死 1000 / 200000 节点 | 第 198 行                                                                                                                  | 改成可配置 + "继续搜索"入口                                              |

#### 列表与大目录

- [FileListContent.kt](../../app/src/main/java/com/freefile/ui/files/FileListContent.kt) 第 337、418 行为每一行/格创建 `horizontalScroll(rememberScrollState())`。长列表滚动时会产生大量滚动状态对象；建议改用 `Modifier.basicMarquee()` 或仅在文本溢出时启用。
- `UiState.entries: List<VfsEntry>` 一次性持有整目录数据，`selection: Set<String>` 每次切换复制。10 万级目录建议分页窗口（每批 200–500 条）+ 索引式选择。
- 排序 comparator 每次比较都 `name.lowercase()`（[VfsEntry.kt](../../app/src/main/java/com/freefile/vfs/VfsEntry.kt) 第 41–54 行），建议预先计算小写键或用 `compareTo(ignoreCase = true)`。
- 列表完全使用类型图标，没有图片/视频/APK 缩略图。可基于现有 Coil 配置（`FreeFileApp.newImageLoader` 已注册 `VideoFrameDecoder`）做懒加载缩略图 + 可视区预取。

#### 冷启动

- [AppSettings.kt](../../app/src/main/java/com/freefile/data/settings/AppSettings.kt) 第 67–77 行在 `init()` 里 `runBlocking { dataStore.data.first() }`，属于主线程磁盘 IO。
- [AgentSettings.kt](../../app/src/main/java/com/freefile/tools/ai/data/AgentSettings.kt) 第 88–97 行同样 `runBlocking`（首次访问 Agent 时触发）。
- 建议：主设置改为"默认值先上屏 + 异步校正"；Agent 设置延后到进入 Agent 页面时初始化；启动阶段减少同步初始化（`Repository` 构造、`SearchEngine.restoreIndexState` 已异步，可保持）。

#### 进度与取消

- 压缩取消只在"每个文件开始"检查（[CompressionEngine.kt](../../app/src/main/java/com/freefile/tools/unzip/CompressionEngine.kt) 第 127、165、183、205、234 行），单个超大文件压缩中途无法取消；ZIP 分卷路径（`createSplitZipFile*`）没有字节级进度。
- `FileOperations.copy/delete` 的取消同样只在文件粒度，超大单文件取消延迟明显。
- 建议：在 `CountingInputStream` / `streamCopy` 的字节回调里检查取消标志，每 N 次读取抛 `CancellationException`。

***

### 2.3 P2：工程化与可维护性

| 问题              | 说明                                                                                                                                  | 建议                                                                                      |
| --------------- | ----------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------- |
| 无 lint / detekt | PROGRESS 已注明                                                                                                                        | CI 中加 `lintDebug`；可选 ktlint                                                             |
| 无 CI            | 无 GitHub Actions                                                                                                                    | 编译 + 单测 + lint 三件套                                                                      |
| 测试仅 5 个         | 集中在 Agent                                                                                                                           | 补 `FileOperations`（冲突/移动/进度）、`EngineSelector`、`SearchEngine`（通配符/正则/深度）、`FileCrypto` 往返 |
| release 配置      | `isMinifyEnabled=false`、无签名、`versionCode=1`                                                                                         | 开启 R8 + 资源压缩；补 signingConfig 或写清发布流程                                                    |
| `targetSdk 33`  | 低于 Android 14/15 要求                                                                                                                 | 评估升到 34/35：前台服务类型、精确通知权限、预测性返回                                                          |
| 无崩溃收集           | 只有 logcat                                                                                                                           | 本地崩溃日志 + "导出诊断"页面（不上传），与隐私承诺一致                                                          |
| 巨型文件            | MainScreen 2326 / Dialogs 1819 / ToolTrayScreen 1696 行                                                                              | 按"对话框 / 工具栏 / 抽屉"拆分文件，降低改错率                                                             |
| 代码细节            | 未使用的 import、重复的 copy 分支（[FileOperations.kt](../../app/src/main/java/com/freefile/operations/FileOperations.kt) 第 206–213 行两个分支完全相同） | 顺手清理                                                                                    |
| 回收站             | 位于 `getExternalFilesDir/Trash`，卸载即丢；无配额；跨分区复制无进度                                                                                    | 配额 + 定时清理 + 卸载前提示；大文件入回收站走 `TransferManager`                                            |

#### 其他值得修的小问题

1. [FileViewModel.kt](../../app/src/main/java/com/freefile/ui/files/FileViewModel.kt) 第 428–437 行：搜索协程启动后再读取 `_ui.value.path`，用户在搜索过程中切换目录会搜错根目录；应在启动前捕获路径并校验。
2. [FileViewModel.kt](../../app/src/main/java/com/freefile/ui/files/FileViewModel.kt) 第 555–563 行：粘贴刷新用 `viewModelScope`，页面销毁后回调丢失且未发 `FileChangeBus`；建议统一走 `TransferManager` 完成回调 + `FileChangeBus`。
3. [Repository.kt](../../app/src/main/java/com/freefile/data/repo/Repository.kt) 第 130–147 行：恢复时目标已存在则 `rename` 失败返回 false，回收站条目原样保留但无提示；建议复用冲突对话框。
4. [FileOperations.kt](../../app/src/main/java/com/freefile/operations/FileOperations.kt) 第 110–116 行：`totalFiles` 把目录也算作文件，`totalBytes` 只算文件，进度百分比会出现"文件数走满但字节未满"的错位；建议分开统计。
5. `MainScreen.doTransfer` 与 `FileChangeBus` 的通知已分两套；建议 `TransferManager` 内部统一在完成时广播，调用方不必各自 notify。

***

## 3. 新功能建议

原则：**优先复用已有底座**（`FileEngine`、`FileOperations`、`FileChangeBus`、`Repository`、`AgentTools`、`ShareServer`、`ScriptEngine`），不做"从零造轮子"的功能。

### 3.1 第一梯队（高价值、与现有架构衔接自然）

#### ① 传输中心升级：前台服务 + 任务持久化 + 断点续传

- 为什么：大文件复制/压缩/解压是文件管理器最高频的重操作，当前一旦切后台被杀就丢任务。
- 基础：`TransferManager` 已有任务模型、进度、取消；Manifest 已有 `FOREGROUND_SERVICE_DATA_SYNC`。
- 实现要点：Room 任务表；`TransferService` 前台通知（总进度 + 取消）；进度 100ms 合并；进程重启恢复；断点续传按字节偏移（本地/Range 支持的远程）。
- 规模：L（但价值最高，建议作为 v1.1 主线）

#### ② 主界面操作撤销（复用 Agent 的 `UndoManager`）

- 为什么：现在只有 Agent 的写操作能撤销，主界面的复制/移动/重命名/删除无法回退。
- 基础：`UndoManager` + `InverseOpsTest` 已存在，逆操作模型可直接复用。
- 实现要点：普通操作完成后写入"最近操作"栈（内存 + Room 可选）；工具栏/抽屉提供"撤销上一次"；重命名/移动可精确逆操作，覆盖类操作只能借助回收站快照。
- 规模：M

#### ③ 文件夹对比与同步

- 为什么：双窗格已经存在，但两个窗格之间只能复制/剪切；"对比 + 同步"是双窗格产品最自然的下一步。
- 基础：`EngineSelector` / `FileOperations` / `FileOperations.hash` 可直接复用。
- 实现要点：
  - `SyncEngine.compare(left, right, options)` → `DiffEntry(relPath, state: SAME / ONLY_LEFT / ONLY_RIGHT / NEWER_LEFT / NEWER_RIGHT / CONFLICT)`
  - 浅比较 size+mtime，深比较复用 MD5/SHA-256；
  - `SyncActivity`：双列差异列表、只显示差异、单项/批量选择方向（左→右、右→左、较新覆盖、跳过）；
  - 执行走 `TransferManager`（自动获得进度/取消/冲突策略）；
  - 保存为"同步任务"（Room），支持手动/定时触发（需要 WorkManager，周期 ≥15min）；
  - 先做本地↔本地、本地↔远程单向；双向同步的冲突需逐项确认（沿用项目"预览→确认→执行"范式）。
- 规模：M–L

#### ④ 标签系统一级化

- 为什么：现在标签只存在于 Agent 的 `TagStore`（[OrganizeTools.kt](../../app/src/main/java/com/freefile/tools/ai/tool/OrganizeTools.kt) 第 33–71 行，JSON 文件 `filesDir/agent_tags.json`），普通用户完全用不到。
- 基础：数据模型（path → tags）、Agent 工具（`TagTool`）已就绪。
- 实现要点：
  - 迁移到 Room（`TagEntity(path, tag, color, createdAt)`），`TagTool` 改为共用仓库；
  - 文件属性面板显示/编辑标签；筛选栏增加标签筛选；
  - 侧拉栏"标签"视图（按标签聚合文件）；
  - 标签颜色、重命名、批量删除；导出 JSON。
- 规模：M

#### ⑤ 存储清理中心

- 为什么：Agent 已有 `AnalyzeStorageTool` / `ScanDuplicatesTool` / `DeleteEmptyDirsTool`（[StorageTools.kt](../../app/src/main/java/com/freefile/tools/ai/tool/StorageTools.kt)），但埋在对话里，普通用户不知道。
- 实现要点：
  - 抽出 `CleanupEngine`（大文件 Top N、重复文件 size+分批哈希、空目录、陈旧下载、回收站）；
  - 新增"清理"页面：扫描进度、分类卡片、多选、移入回收站、白名单；
  - 相似图片可选（感知哈希 dHash，缩略图由 Coil 生成）；
  - 与 Agent 共用同一套扫描实现，避免逻辑分叉。
- 规模：M

#### ⑥ SFTP 支持

- 为什么：已有 WebDAV / FTP / SMB / S3，NAS 用户最常见的协议缺口是 SFTP；比继续加云盘 SDK 更轻。（FTPS 可在现有 FTP 客户端上补 TLS 开关，成本更低，可一并评估。）
- 实现要点：
  - 依赖 `com.hierynomus:sshj`（纯 Java，Android 可用）；
  - 新增 `RemoteTypes.SFTP` 与 `SftpClient : RemoteClient`（list/stat/read/write/mkdir/rename/delete）；
  - `AddNetworkDialog` 增加端口（22）、认证方式（密码/私钥）、私钥选择；
  - 复用现有 `NetworkLocation` 表与 `remote://` 路径语法，无需改 UI 路由。
- 规模：M

#### ⑦ 保险箱（目录级加密容器）

- 为什么：现有 `.cry` 只能单文件加密，用户实际需要"把一个文件夹锁起来"。
- 实现要点（建议分两步）：
  - 第一步：批量加密文件夹内文件（复用 `FileCrypto`），保留目录结构，生成 `.cry` 集合 + 清单；
  - 第二步：自定义容器 `.ffv`：加密的索引 + 流式 AES-GCM 分块，`VaultEngine : FileEngine` 挂载为虚拟目录，退出即卸载、后台自动锁定；
  - 密码派生沿用 PBKDF2；可选生物识别解锁；容器内禁止被搜索索引、Agent 工具、回收站触碰（与 `PathGuard` 一致）。
- 规模：L

### 3.2 第二梯队（中价值，按需投入）

| 功能                   | 说明                                                                                                                                                                                  | 规模  |
| -------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --- |
| 快传升级（二维码 + 网页下载页）    | `ShareServer` 基于 NanoHTTPD 已就绪；加二维码、网页上传/下载、Range 断点；对方无需安装 App                                                                                                                     | S–M |
| 媒体库/相册页              | 基于 `MediaStore`（Agent 已有 `QueryMediaStoreTool`）+ 时间轴/位置/相册分组；复用 Coil                                                                                                                | M   |
| MediaSession + 通知栏控制 | 新增 `media3-session` 依赖 + `MediaSessionService`；音频锁屏、后台播放、耳机按键                                                                                                                       | S–M |
| 文档查看补齐               | DOCX 查看器已就绪（当前隐藏）；加 Markdown 预览（富文本编辑器可复用）、EPUB；压缩包内预览                                                                                                                              | S–M |
| 自动化规则                | 触发（App 内 `FileChangeBus` / 定时 / 手动）+ 条件（扩展名/大小/正则）+ 动作（移动/改名/压缩/同步/跑脚本）；注意 `FileChangeBus` 只覆盖 App 自身操作，外部变化需补 `FileObserver` / MediaStore 观察；带预览、撤销、日志；定时需要 WorkManager（周期 ≥15 分钟） | L   |
| 拖拽跨窗格 + 键盘快捷键        | `DualPaneLayout` 目前只支持分隔条拖动；新增长按拖拽到另一窗格、Ctrl+C/V/X、F2、Delete、Enter                                                                                                                  | M   |
| 桌面快捷方式 / 小组件         | Manifest 已声明 `INSTALL_SHORTCUT` 但无实现；App Shortcuts（快传/终端/清理）+ 最近文件                                                                                                                  | S–M |
| Root 高级工具            | chmod/chown、软链接、挂载、SELinux 上下文；仅在 Root 模式显示                                                                                                                                         | M   |
| 打开方式记忆               | 按扩展名记住默认动作（图片总用查看器、文本总用编辑器），减少每次选择                                                                                                                                                  | S   |
| Agent 增强             | 语音输入、对话导出、定时任务、离线小模型；压缩包内写操作受 `ArchiveEngine` 只读限制，可作为可选项评估                                                                                                                         | M–L |

### 3.3 不建议现在做

| 事项                                         | 原因                               |
| ------------------------------------------ | -------------------------------- |
| 全量文件版本历史                                   | 存储成本高、实现复杂；只做"文本保存/覆盖前快照"的轻量版即可  |
| 全家桶云盘 SDK（Google Drive / OneDrive / 阿里云盘…） | 每个 SDK 各自认证与维护成本，WebDAV 已覆盖大部分场景 |
| 继续增加查看器格式                                  | 边际收益低；先把 DOCX/Markdown 打磨好       |
| 自研压缩/加密格式增强（7z 加密等）                        | 受上游库能力限制，投入产出比低                  |
| 通用 AI 助手大改                                 | 当前 Agent 已满足文件场景；优先补可靠性与工具闭环     |

***

## 4. 路线图建议

### 迭代 A：稳定性与安全（优先）

1. 编辑器大文件只读 / 限长读取（P0-1、P0-7）
2. `EngineSelector` 缓存修复（P0-2）
3. 覆盖先入回收站（P0-3）
4. 移动走 `rename`（P0-4）
5. API Key 加密 + 备份排除（P0-5）
6. 明文流量收口 + 点九编辑器收口（P0-6）
7. 搜索防抖、Regex 预编译、索引增量（P1）
8. 前台服务 + 任务持久化（P0-8）
9. 崩溃日志页 + CI + lint + 补齐 10 个左右核心单测

### 迭代 B：互操作与手感

1. 传输中心 UI（通知、暂停/继续、失败重试）
2. 主界面撤销
3. SFTP + 远程位置体验补全（连接复用、超时/重试、断线提示）
4. 拖拽跨窗格 + 键盘快捷键
5. MediaSession
6. 打开方式记忆、列表缩略图

### 迭代 C：差异化

1. 文件夹对比与同步
2. 标签系统一级化
3. 存储清理中心
4. 快传二维码 / 网页下载页
5. 保险箱
6. 桌面快捷方式 / 小组件

***

## 5. 改动落点清单（便于直接开工）

| 目标        | 主要文件                                                                                                                  | 备注                |
| --------- | --------------------------------------------------------------------------------------------------------------------- | ----------------- |
| 编辑器大文件安全  | `ui/editor/TextEditorScreen.kt`、`tools/richeditor/RichEditorScreen.kt`、新增 `util/StreamRead.kt`                        | 只读 + 限长读取工具       |
| 引擎缓存修复    | `vfs/EngineSelector.kt`                                                                                               | 键 = 模式代际 + 目录；LRU |
| 覆盖备份      | `operations/FileOperations.kt`、`operations/TransferManager.kt`、`data/repo/Repository.kt`                              | 快照入回收站            |
| 移动 rename | `operations/FileOperations.kt`                                                                                        | 同引擎同卷判断           |
| 搜索优化      | `search/SearchEngine.kt`、`ui/MainScreen.kt`（SearchPanel）、`data/db/*Dao`                                               | 防抖、Matcher、FTS/增量 |
| 任务持久化     | `operations/TransferManager.kt`、新增 `operations/TransferService.kt`、`data/db/TransferTaskEntity`、`AndroidManifest.xml` | 前台服务              |
| 安全加固      | `AndroidManifest.xml`、`res/xml/*`、`tools/ai/data/AgentSettings.kt`、新增 `security/SecureStore.kt`                       | 备份排除、Key 加密       |
| 撤销        | `tools/ai/security/UndoManager.kt`、`ui/MainScreen.kt`、新增 `operations/OpHistory.kt`                                    | 复用逆操作             |
| 文件夹同步     | 新增 `operations/SyncEngine.kt`、`ui/SyncActivity.kt`、`data/db/SyncJobEntity`                                            | 复用 FileOperations |
| 标签        | 新增 `data/db/TagEntity`、`TagRepository`；改 `OrganizeTools.kt`、`FileViewModel`、`MainScreen` 筛选栏                          | 迁移 JSON           |
| 清理中心      | 新增 `operations/CleanupEngine.kt`、`ui/CleanerActivity.kt`；复用 `StorageTools.kt` 逻辑                                      | 与 Agent 共用        |
| SFTP      | 新增 `vfs/remote/SftpClient.kt`；改 `RemoteTypes.kt`、`RemoteEngine.kt`、`AddNetworkDialog.kt`、`build.gradle.kts`           | sshj              |
| 保险箱       | 新增 `security/VaultEngine.kt`、`ui/VaultActivity.kt`                                                                    | 复用 FileCrypto     |

***

## 6. 验收要点（建议逐条写进回归清单）

- 编辑器：打开 2MB/20MB 文本，修改保存不会改变文件长度（大文件应只读或另存为）。
- 引擎：AUTO/ROOT/SHIZUKU/LOCAL 切换后，同一路径立即使用正确引擎；Root 授权变化后缓存失效。
- 覆盖：覆盖同名文件后，旧文件能在回收站找到并恢复。
- 移动：同分区移动 1GB 文件耗时接近 rename，且不出现磁盘空间峰值翻倍。
- 传输：复制/压缩 500MB 文件时切后台、锁屏、杀进程再回来，任务仍在并可继续。
- 安全：`adb backup` 或云备份不包含 API Key/会话；HTTPS 外域不再被 `usesCleartextTraffic` 放行。
- 搜索：连续输入 5 个字符只发起 1 次深度搜索；10 万文件索引下首屏结果 < 1s。
- 大文件：搜索内容/脚本/Agent 读取 100MB 文本不 OOM。
- 新功能：同步 dry-run 的差异数与实际执行一致；标签迁移后原有 Agent 标签不丢失；清理中心扫描可取消。

***

## 7. 一句话总结

**先修 4 个会伤数据或伤正确性的点（编辑器截断、引擎缓存、覆盖删除、移动拷贝），再把长任务变成"杀不死"的前台任务，然后才考虑文件夹同步、标签、清理中心这些差异化功能。**
