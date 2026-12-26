# Stage 2 · W2 计划（OpenWith 工具精修后，下一阶段）

> 前置：本批次已完成 OpenWith 全部工具页的精修（编辑器/工作区风格 + 能力补齐），
> 详见 `任务执行记录.md` 2026-12-26 批次二。本文件定义下一阶段（E 组媒体 +
> 剩余非 APK 收尾）的实施顺序与验收标准。APK/DEX 处理保持最后阶段，单开 module。

## 一、阶段目标

1. 建立统一的「媒体工作区」体验：播放/编辑类页面同样使用
   `ToolWorkspace`（标题栏 + 工具栏 + 内容区 + 状态栏），不再出现卡片堆叠。
2. 完成 `任务列表.txt` 中 E 组（媒体）核心能力：音乐播放、音乐库、图片编辑、
   视频转码降级、分贝计、取色器、标尺。
3. 补齐 C3 / F83 / F100 / F53 / F95 等剩余非 APK 项。
4. 全程保持 `:app:compileDebugKotlin` 与 `:app:assembleDebug` 通过。

## 二、复用基础设施

| 设施 | 位置 | 用途 |
| --- | --- | --- |
| `ToolWorkspace` | `tools/kit/ToolWorkspace.kt` | 编辑器/工作区骨架（本批次新增） |
| `WorkChip` / `WorkIconButton` / `WorkStatus` / `WorkEmpty` | 同上 | 工具栏、标题栏动作、状态栏、空态 |
| `ToolIo` | `tools/kit/ToolIo.kt` | 统一读写、原子写入、路径工具 |
| `FileChangeBus` | `operations/FileChangeBus.kt` | 写文件后通知文件列表刷新 |
| Media3 / Coil / ExifInterface | `build.gradle.kts` 现有依赖 | 播放、缩略图、EXIF 保留 |

## 三、任务分解

### E1. F59 音乐播放器（`tools/media/MusicPlayerScreen.kt`）

- 播放引擎：Media3 `ExoPlayer`，`MediaSessionService` 后台播放 + 通知栏控制。
- 界面：封面/标题/艺术家、进度条（可拖动）、上一首/播放暂停/下一首、循环与随机、
  播放速度、定时关闭。
- 列表：当前播放队列，可拖动排序（简化为上移/下移）、点击切换。
- 降级：音频焦点被占用时提示；无法解析的格式给出明确错误。
- 验收：切歌不中断、锁屏可控制、退出页面后台继续播放。

### E2. F96 音乐库（`tools/media/MusicLibraryScreen.kt`）

- 数据：MediaStore 音频扫描（歌曲/专辑/歌手/文件夹四种分组）。
- 界面：工具栏切换分组、搜索框、排序（名称/时长/最近添加）、批量加入队列/分享/删除。
- 封面：Coil 加载专辑封面，无封面用占位图。
- 验收：万级条目滚动流畅（分页/懒加载），搜索 200ms 内出结果。

### E3. F92 图片编辑器（`tools/image/ImageEditorScreen.kt`）

- 能力：裁剪（自由/1:1/4:3/16:9）、旋转 90°、水平/垂直翻转、亮度/对比度/饱和度、
  涂鸦（多色/笔宽/撤销）、文字水印、马赛克、缩放预览。
- 保存：JPEG（质量选择，保留 EXIF 方向）与 PNG；输出到同目录或指定路径。
- 降级：超大图先采样预览，保存时按原尺寸合成，避免 OOM。
- 验收：连续 10 步编辑可撤销；保存后方向与颜色正确。

### E4. F07 视频转码（`tools/media/VideoTranscodeScreen.kt`）

- 首选 Media3 `Transformer`（裁剪/缩放/旋转/音量），失败时降级为
  `MediaCodec` + `MediaMuxer` 的基础轨道复制。
- 参数：分辨率档位、码率、帧率、起始/结束时间、音量。
- 进度：进度条 + 预计剩余（不展示时间估计以外的承诺）。
- 验收：1080p 30s 片段可完成转码且音画同步；取消可中断并清理临时文件。

### E5. F73 分贝计（`tools/media/DecibelScreen.kt`）

- `AudioRecord` 采集 PCM，计算 RMS → dBFS，映射到 dB SPL（可校准偏移）。
- 界面：实时数值、峰值/平均值、30 秒滚动曲线（Canvas）、A/C 计权开关（简化）。
- 验收：安静/普通/嘈杂环境数值有明显区分，可保存截图或导出 CSV。

### E6. F51 取色器（悬浮取色，`ui/overlay/ColorPickerService.kt`）

- `MediaProjection` 截屏 + 悬浮窗取色，显示 HEX/RGB/HSL，一键复制、历史色板。
- 降级：无录屏权限时提供「图片取色」入口（选图后点选取色）。
- 验收：取色位置准确（±2px），复制格式正确。

### E7. F52 标尺（`tools/measure/RulerScreen.kt`）

- 屏幕标尺 + 水平仪（加速度传感器），支持 cm/inch、DPR 校准、拖动起点。
- 验收：与实体尺误差 ≤1mm（校准后），水平仪气泡响应平滑。

### E8. 剩余非 APK 收尾

- C3：FTPS/SFTP（JSch 已有）会话管理、目录浏览、上传下载、断点续传提示。
- F83：局域网二维码传输（本地 HTTP 服务 + 二维码展示 + 浏览器上传/下载）。
- F100：下载器增强（多线程、断点续传、限速、任务队列持久化）。
- F53：全格式转换补全（文档/图片/音视频的组合矩阵，依赖外部库实现）。
- F95：电子书阅读器（EPUB 解析，使用现有 epub 库或 Readium，目录/进度/夜间模式）。
- I 组：SO 工具（ELF 头/段表/符号表解析，纯 Kotlin 实现）。

## 四、实施顺序

1. E1 + E2（共享 MediaStore 数据层与播放服务，先做播放器再挂音乐库入口）。
2. E3（图片编辑器，独立于媒体播放链路，可并行）。
3. E4（视频转码，依赖 Media3 Transformer 验证；先做降级路径）。
4. E5 + E7（传感器类，独立小模块）。
5. E6（悬浮窗/MediaProjection，权限链路最复杂，单独验证）。
6. E8 收尾：C3 → F83 → F100 → F53 → F95 → I 组。

## 五、验证与记录

- 每个任务完成后执行 `.\gradlew.bat :app:compileDebugKotlin --console=plain -q`，
  批次结束执行 `.\gradlew.bat :app:assembleDebug`。
- 新工具统一注册到对应域 `xxxTools` 并加入 `ToolCatalog.all`，无需改 Manifest。
- 每批次在 `任务执行记录.md` 追加：范围、关键实现、验证结果、遗留问题。
- 真机验收清单：播放/后台、相册编辑保存、转码取消、分贝权限、悬浮取色授权、
  标尺校准、SFTP 断线重连。

## 六、风险与降级

| 风险 | 降级方案 |
| --- | --- |
| MediaProjection 需每次授权 | 提供图片取色兜底 |
| 部分机型 MediaCodec 编码器缺失 | 降至软编/仅复制轨道 |
| 超大图片 OOM | 采样预览 + 分块合成 |
| EPUB 版权/解析复杂度 | 先支持 EPUB2 文本流 + 图片 |
| 悬浮窗权限被限制 | 提供应用内取色面板 |

## 七、APK 阶段（最后）

- 单独创建 `apk-tools` module，依赖 apksig、apk-parser、jadx、smali/baksmali。
- 主应用只通过接口调用，不在 `app` 内直接引入重依赖。
- 功能：APK 信息/签名校验、反编译查看、DEX 编辑、重打包与对齐、安装测试。
