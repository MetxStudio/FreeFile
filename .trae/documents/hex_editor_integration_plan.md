# Hex 编辑器集成审计与分阶段实施计划

> 状态：阶段 1 实施中。本文用于跨会话恢复上下文；严格按阶段提交，每阶段可编译、可测试、可回滚。

## 1. 目标与硬约束

- 输入文件已传入时直接打开；否则用 SAF `OpenDocument` / `CreateDocument`，并申请持久 URI 权限。
- 原始文件只读，编辑统一进入 BinEd `DeltaDocument` 变更层。
- 通过 `ContentResolver.openFileDescriptor` / `FileChannel` 访问；不假定 SAF 支持 `map`、`position`、`size`，必须探测并降级。
- 禁止整文件加载、每字节一个 TextView/Composable、主线程 I/O 或搜索、引入 GPL Hex 应用代码。
- 插入、覆写、删除、撤销重做、字符集和编辑模式统一走 BinEd 内核；UI 不维护第二套字节文档或撤销栈。
- 主视图固定 16 字节/行，`LazyColumn + Canvas`，只绘制可见行。
- 保存异步、可取消、有进度，并尽可能事务性回写；不能安全覆盖的 SAF Provider 强制另存为。
- 最终验收：1GB 不 OOM、逐字节选区复制、插入删除撤销重做、连续搜索稳定、SAF 保存回读一致、旋转缩放命中准确。

## 2. 当前实现审计

旧文件：`app/src/main/java/com/freefile/tools/viewer/HexEditorScreen.kt`

问题：

1. `ToolIo.readBytes()` 整文件加载；超过 16MiB 只能查看前缀。
2. 每写一个字节都 `bytes.copyOf()`，没有 Delta 层。
3. `find()` 在 UI 调用栈搜索，违反后台搜索要求。
4. 没有选区、剪切粘贴、插入删除、撤销重做、事务保存。
5. 每行一个 `Text` 不能满足 Canvas 光标、选区、缩放命中要求。

## 3. 已核实依赖（Maven Central，Apache-2.0）

```kotlin
implementation("org.exbin.auxiliary:binary_data:0.2.2")
implementation("org.exbin.auxiliary:binary_data-array:0.2.2")
implementation("org.exbin.auxiliary:binary_data-delta:0.2.2")
implementation("org.exbin.bined:bined-core:0.2.2")
implementation("org.exbin.bined:bined-operation:0.2.2")
implementation("com.google.code.findbugs:jsr305:3.0.2")
```

不引入：

- `bined-swing` / `bined-operation-swing`：依赖 `java.awt` / `javax.swing`。
- `binary_data-paged`：其页列表实现不作为大文件只读缓存核心。
- 第三方 Hex 编辑器应用源码。

工程 `minSdk=24`，可使用 BinEd 所需 `Optional`，无需额外 desugaring。

## 4. 复用的 BinEd 类

### BinaryData

- `BinaryData`、`EditableBinaryData`
- `BinaryDataInputStream`、`BinaryDataOutputStream`
- `ByteArrayEditableData`

### Delta

- `DeltaDocument`、`DeltaDocumentWindow`
- `DataSource`、`SegmentsRepository`
- `DataSegment`、`SourceSegment`、`MemorySegment`
- `DefaultDoublyLinkedList<DataSegment>`
- `DeltaDocumentInputStream`、`DeltaDocumentOutputStream`

### 编辑器模型

- `CodeAreaCaretPosition`、`DefaultCodeAreaCaretPosition`
- `CodeAreaSelection`、`SelectionRange`
- `EditMode`、`EditOperation`、`CodeAreaSection`
- `CodeAreaUtils`、`CharsetCapable`、`CharsetStreamTranslator`

### 命令/撤销

- `BinaryDataCommand`、`BinaryDataUndoableCommand`
- `BinaryDataCompoundCommand`
- `BinaryDataUndoRedo`、`BinaryDataAppendableUndoRedo`
- `BinaryDataModifiedState`

注意：官方现成 `CodeAreaUndoRedo` 与具体命令位于 `bined-operation-swing`，依赖 Swing。Android 阶段 2 必须沿用 BinEd 命令接口和 Delta 段链做适配实现；UI 不另建文档状态。搜索与大小端检查器不是 BinEd Core 现成功能，将作为只读 BinaryData 上的独立分块算法实现。

## 5. 数据源设计

### 5.1 打开规则

1. `session.files` 有路径或 URI：直接打开。
2. 无输入：`ActivityResultContracts.OpenDocument`。
3. 另存为：`ActivityResultContracts.CreateDocument("*/*")`。
4. SAF 返回后：

```kotlin
contentResolver.takePersistableUriPermission(
    uri,
    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
)
```

不支持持久授权时捕获 `SecurityException`，保留本次临时授权。

### 5.2 能力探测与降级

降级顺序：

1. 本地路径：`RandomAccessFile(path, "r").channel` 定位读取。
2. SAF 可定位 FD：`FileInputStream(pfd.fileDescriptor).channel.read(buffer, offset)`。
3. SAF 不可定位或大小未知：流式 spool 到应用缓存文件；内存只保留固定页缓存，已读前缀落盘，请求后方偏移时继续顺序拉流。

探测内容：

- `ParcelFileDescriptor.statSize`
- `Os.lseek(fd, 0, SEEK_CUR)`
- `FileChannel.position()` / `size()` / 定位读取实测

`FileChannel.map` 不是基础依赖，也不是必要优化；主路径采用定位读取。

### 5.3 只读 BinaryData

- 固定上限页缓存，例如 32 页 × 64KiB。
- `getByte` / `copyToArray` 分块读取。
- `copy()` 返回自身；范围 `copy()` 返回视图，不复制整段。
- `saveToStream()` 使用 64KiB 缓冲循环。
- 所有读取在 `Dispatchers.IO`；Canvas 只消费预取的可见行快照。

### 5.4 Delta DataSource

- `ReadOnlyDeltaDataSource` 实现 BinEd `DataSource`。
- `getDataLength`、`getByte`、`read` 委托只读源。
- `setByte`、`write`、`setDataLength` 抛 `UnsupportedOperationException`。
- `DeltaDocument(SegmentsRepository(), readOnlySource)` 持有唯一编辑状态。

## 6. UI 结构

```text
Material3 TopAppBar
┌────────────────────────────────────────────┐
│ 打开 保存 撤销 重做 搜索 跳转 检查器 书签 Diff │
├──────────────────────────────────┬─────────┤
│ 中央 Hex 编辑区                   │ 右侧工具栏 │
│ LazyColumn + 每行一个 Canvas      │ 复制/剪切 │
│ 固定 16 字节/行、固定行高          │ 粘贴/全选 │
│ 光标/选区/搜索命中直接绘制         │ 插入/覆写 │
│                                  │ 插入/删除 │
│                                  │ 填充      │
│                                  │ 字符集     │
│                                  │ 大小端     │
│                                  │ 书签/缩放  │
├──────────────────────────────────┴─────────┤
│ 偏移 │ 选区长度 │ 文件大小 │ 编码 │ LE/BE │ INS/OVR │
└────────────────────────────────────────────┘
```

- Compose 用 Material3 `TopAppBar` 承担 MaterialToolbar 职责。
- 中央编辑区 `weight(1f)`，右侧工具栏可垂直滚动。
- `HexLayoutMetrics` 统一处理字体、密度、缩放、列宽、坐标换算。
- ViewModel/SavedStateHandle 保存光标、选区、滚动偏移、模式、编码、大小端和缩放。

## 7. 阶段 1：内核 + 最小可见行 UI

### 文件

- `app/build.gradle.kts`
- `tools/hex/io/SeekableReadSource.kt`
- `tools/hex/io/FileChannelReadSource.kt`
- `tools/hex/io/SafReadSource.kt`
- `tools/hex/io/SpooledReadSource.kt`
- `tools/hex/io/ReadOnlyBinaryData.kt`
- `tools/hex/io/DeltaHexDocument.kt`
- `tools/hex/ui/HexLayoutMetrics.kt`
- `tools/hex/ui/HexRowCanvas.kt`
- `tools/hex/HexEditorViewModel.kt`
- `tools/viewer/HexEditorScreen.kt`
- `app/src/test/.../ReadOnlyBinaryDataTest.kt`
- `app/src/test/.../HexLayoutMetricsTest.kt`

### 验收

- 空文件、小文件、非 16 倍数字节文件。
- 随机偏移与 `RandomAccessFile` 对照。
- SAF 可 seek / 不可 seek / 未知 size 降级。
- 1GB 文件打开与末尾跳转，无 OOM。
- 快速滚动不触发主线程 I/O。

### 回滚

独立提交 `hex-stage1`，revert 恢复旧 HexEditorScreen 和 Gradle。

## 8. 阶段 2：编辑、搜索、撤销、跳转

### 文件

- `tools/hex/command/HexBinaryDataCommands.kt`
- `tools/hex/command/HexUndoRedo.kt`
- `tools/hex/HexEditorController.kt`
- `tools/hex/search/HexSearchEngine.kt`
- `tools/hex/ui/HexGestureHandler.kt`
- 更新 ViewModel、Canvas、Screen 与测试

### 要点

- 修改全部封装为 BinEd `BinaryDataUndoableCommand`，复合操作用 `BinaryDataCompoundCommand`。
- 撤销恢复 Delta 段链/命令逆操作，UI 不持有字节副本。
- 搜索分块 KMP，处理跨块 pattern；支持下一个/上一个、环绕、取消、任务代次号。
- 搜索结束/取消后用 `FocusRequester` 聚焦输入框。
- 复制限制大选择区内存，大段数据提供导出而不是巨型 ByteArray。

### 验收

- 插入、删除、覆写、剪切粘贴后撤销重做。
- 半字节输入、Insert/Overwrite。
- 跨行/跨页/反向拖拽选区。
- pattern 跨 64KiB 边界。
- 连续搜索、取消、修改关键字后旧任务不覆盖新结果。
- 偏移跳转支持十进制和 `0x`。

### 回滚

独立提交 `hex-stage2`，回滚后保留阶段 1 只读查看器。

## 9. 阶段 3：Material 外壳、检查器、书签、Diff、保存、旋转缩放

### 文件

- `tools/hex/ui/HexTopBar.kt`
- `tools/hex/ui/HexSideToolRail.kt`
- `tools/hex/ui/HexStatusBar.kt`
- `tools/hex/ui/HexSearchPanel.kt`
- `tools/hex/ui/HexJumpDialog.kt`
- `tools/hex/ui/HexInspectorSheet.kt`
- `tools/hex/ui/HexBookmarksSheet.kt`
- `tools/hex/save/HexSaveManager.kt`
- `tools/hex/diff/HexDeltaDiff.kt`
- 更新 ViewModel、Screen

### 保存

本地：临时文件分块写出 → flush/fsync → 原文件备份 → 原子替换 → 失败恢复。

SAF 可定位可写：缓存完整结果和原文件备份 → `rw` FD 从 0 写入 → truncate/force → 回读校验 → 清理；失败尝试回滚。

SAF 不可定位或不能安全覆盖：不直接覆盖原 URI，强制 `CreateDocument` 另存为。

### 验收

- 本地/SAF 保存后重新打开逐块校验。
- 取消保存原文件不变，无临时残留。
- 空间不足、写失败、Provider 断开。
- 8/16/32/64 位整数、浮点、字符解码、大小端。
- 书签与 Diff 分块处理。
- 横竖屏、字体缩放、双指缩放后命中准确。
- 完整 1GB 验收链路。

### 回滚

独立提交 `hex-stage3`，回滚不影响前两阶段内核。

## 10. 实施记录

- [x] 集成审计与计划保存。
- [ ] 阶段 1 数据源。
- [ ] 阶段 1 最小 UI。
- [ ] 阶段 1 测试与静态核对。
- [ ] 阶段 2。
- [ ] 阶段 3。
