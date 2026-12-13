# FreeFile 全功能蓝图 · 板块化总结

> 来源：`feature_blueprint_implementation.md`（1015 行，覆盖 100 项功能 F01–F100）
> 性质：**摘要文档**，只做板块划分与要点提炼，完整方案以原文为准。

---

## 一、文档定位

这是一份面向 FreeFile X1 的**二期功能全蓝图**：

- 对原清单 100 项功能逐条编号（F01–F100），一条不漏；
- 按 **10 个板块 + 1 套横向地基** 归类；
- 每项给出「现状标记 + 核心思路 + 工作量 + 优先级」四要素；
- 附实施顺序、关键风险与对策。

**边界声明**：仅方案设计，不含代码改动，用于分阶段排期与执行。

### 标记体系

| 标记 | 含义 |
| --- | --- |
| ✅ | 现有工程已具备，接入入口即可 |
| 🟡 | 部分具备，需补齐或改造成通用能力 |
| ❌ | 当前缺失，需新建 |

| 工作量 | 含义（相对等级，非工期） |
| --- | --- |
| S | 单点实现，复用现有抽象 |
| M | 新增 1 个模块包 + 1 个入口页 |
| L | 需要新增依赖 / 原生组件 / 后台任务 |
| XL | 涉及字节码级改写、运行时注入或自研引擎 |

| 优先级 | 含义 |
| --- | --- |
| P0 | 基础能力缺口、高频刚需，先做 |
| P1 | 增强体验、差异化功能 |
| P2 | 长尾 / 高难度 / 高合规风险，最后做 |

---

## 二、现状基线：三类底子

| 已有且强 | 已有需补 | 完全空白 |
| --- | --- | --- |
| VFS 四引擎（Local / Shell / Archive / Remote）<br>文件操作与冲突策略<br>压缩（zip/tar/7z/rar）<br>终端 PTY、Agent、文件级加密 | 引擎选择缓存键缺陷<br>远程凭据明文存储<br>查看器缺 PDF 工具箱 / Hex / 数据库 | 逆向工具链（dex/smali/arsc/so）<br>FFmpeg<br>Office / OFD / EPUB<br>图像编辑、二维码、密码箱<br>应用 / 进程管理、屏幕工具 |

---

## 三、板块地图（10 类 / 100 项）

| 板块 | 项数 | P0 项 | 板块性质 |
| --- | --- | --- | --- |
| **C1 文件系统与存储访问** | 7 | F65 F66 F72 F99 | 高频刚需，成本最低，优先落地 |
| **C2 归档、格式转换与对比** | 7 | F31 F67 | 一个 diff 引擎 + 压缩格式补齐 |
| **C3 网络、远程与下载** | 4 | F70 | 在现有 RemoteEngine 上补协议 |
| **C4 通用查看器与编辑器** | 13 | F06 F40 F61 F78 | 消费级功能，可独立交付 |
| **C5 APK/DEX 逆向工程（核心）** | 37 | F01 F04 F21 F27 F34 F57 | 全篇重心，37 项中 17 项为 P2 |
| **C6 资源、XML 与 SO** | 12 | F15 | C5 的地基（axml / arsc 编解码） |
| **C7 媒体处理与播放** | 7 | F59 F97 | ffmpeg + Media3 两条线 |
| **C8 文档与电子书** | 2 | 无 | 全为 P2 / XL |
| **C9 安全与密码工具** | 3 | F12 | 纯本地算法，零风险、高性价比 |
| **C10 系统与设备工具** | 8 | F64 F85 | 依赖 Shizuku / 无障碍 / MediaProjection |

**全局分布**：P0 共 23 项，P2 共 31 项，其余为 P1。
**已完全具备、只需补入口**：仅 F69（终端）、F84（点九编辑器）两项。

---

## 四、横向地基（Stage 2.0，必须先落地）

逆向类、媒体类、系统类功能共同依赖以下 6 块公共能力，作为 2.0 阶段先做，避免重复造轮子。

### 4.1 原生工具链 NativeToolchain

- 布局：`assets/bin/<abi>/`，首次使用解压到 `filesDir/bin/` 并 `chmod 700`。
- 统一执行器 `NativeToolRunner`：可执行名 + 参数数组 + 工作目录 + 超时 + 进度回调；输出 `Flow<String>` 行流与退出码。
- 安全：参数数组调用（不拼 shell 字符串），工作目录限定沙箱。
- 权限分派：普通进程 → `su -c`（root）→ Shizuku `newProcess`。
- **降级策略**：`isAvailable(name)` 探测，不可用时入口置灰并提示，而非崩溃。
- 涉及二进制：aapt2、zipalign、apksigner、baksmali/smali、jadx、ffmpeg、readelf/objdump。

### 4.2 临时工作区与流式 IO

- `TempWorkspace`：`use { }` 自动清理、2GB 配额、启动时清残留。
- `readPrefix(input, maxBytes)`：一次读满即停，修复「先读全量再截断」。
- VFS 新增 `RandomAccessSource`（`length` / `read(offset)` / `write(offset)`），Hex 编辑器 / 数据库 / ELF 解析的前提。

### 4.3 后台任务统一化

- `TransferManager` 升级为 Room 任务表 + 前台服务 + 可恢复。
- 新增 `LongTaskManager`（复用同一前台服务）承载转码、dex 处理、压缩等长任务。
- 每个任务 `Job` + `CompletableDeferred`，取消时回滚半成品。

### 4.4 安全与权限

- `PathGuard` 抽到全局复用：规范化、越权拦截、敏感目录保护。
- 工具一律「读 → 临时文件 → 原子替换」。
- 危险操作二次确认，并提供「先入回收站」。
- 外部输入（Intent / URI）统一校验，禁止路径穿越。

### 4.5 UI 复用组件

| 组件 | 用途 |
| --- | --- |
| `ToolScaffold` | 统一标题栏 / 返回 / 进度 / 结果区 |
| `FilePickerSheet` | 走 VFS 的文件 / 目录选择（支持多选） |
| `OptionSheet` | 参数面板（编码、格式、压缩级别等） |
| `ResultPanel` | 成功 / 失败 / 日志 + 「打开所在目录」「分享」 |
| `CodeEditorHost` | 封装 sora-editor，供 smali/java/xml/json/md 复用 |

### 4.6 依赖清单（摘要）

smali / baksmali / dexlib2、apksig、zipflinger、apk-parser、jadx-core、ASM、POI、PDFBox-Android、Markwon、sora-editor、ZXing、CameraX + MLKit、BouncyCastle、JSch、zstd / lz4、juniversalchardet、java-diff-utils、ffmpeg-kit、Media3 Cast、OFD、libsu（可选）。

> **两处许可风险需先定策略**：sora-editor 为 LGPL（动态链接 + 保留声明）；ffmpeg 若含 GPL 组件会传染（改用 LGPL 构建，禁用 `--enable-gpl`）。

---

## 五、各板块实现主线

### C1 文件系统与存储访问（7 项）

全部复用现有 `ShellEngine` / `FileEngine`，本质是「补入口 + 补权限引导 + 补 UI」。

| 编号 | 功能 | 现状 | 主线 |
| --- | --- | --- | --- |
| F08 | 文件夹 GBK↔UTF-8 转码 | ❌ | 编码探测（前 64KB 采样）+ 清单确认 + 流式重写 |
| F65 | Shizuku 访问 Android/data | 🟡 | ShellEngine 已具备，补快捷入口与分步引导 |
| F66 | 文件夹对比 | ❌ | 双引擎并行遍历 + 差异模型 + 双栏同步滚动 |
| F68 | 文本文件批量合并 | ❌ | 可拖拽排序 + 分隔符 + 流式追加 |
| F69 | 终端模拟器 | ✅ | 已有 PTY，仅补入口与主题 |
| F72 | ROOT 授权访问 | 🟡 | 新增 `RootState` 全局态，切换时清引擎缓存 |
| F99 | 默认打开方式 | 🟡 | `AppSettings.openWithMap` 后缀→处理器映射表 |

### C2 归档、格式转换与对比（7 项）

核心是**一个可复用的 diff 引擎**（文本 / 十六进制 / Dex / Apk 共用）。

| 编号 | 功能 | 主线 |
| --- | --- | --- |
| F30 | Dex 文件对比 | dexlib2 解析为类/方法树，指令摘要哈希 diff |
| F31 | 文本文件对比 | java-diff-utils + 双栏高亮，大文件分块懒加载 |
| F47 | Apks/Xapk 转 Apk | 提取级（先做）/ 合并级（XL，二期）两级方案 |
| F56 | Apk / Manifest 对比 | 文件清单 + axml + arsc 三维度结构化 diff |
| F62 | 数据复用优化 | ZIP 条目去重、多本地头共享 data offset（实验性） |
| F67 | 多压缩格式 | 补 lz4 / zstd，区分「归档格式」与「压缩流格式」 |
| F82 | 十六进制对比 | 分块读取 + 字节级 diff + 偏移对齐视图 |

### C3 网络、远程与下载（4 项）

| 编号 | 功能 | 主线 |
| --- | --- | --- |
| F41 | NPMan 网络测试 | OkHttp 请求构建器 + Ping + `.hcy` 尽力解析 |
| F70 | 网络存储扩展 | 补 FTPS（显式/隐式 TLS）与 SFTP（JSch） |
| F83 | 局域网传输 | 现有 NanoHTTPD + jmdns，补二维码与 PC 网页端 |
| F100 | 下载器与浏览器 | 下载任务落 Room + 前台服务 + 断点续传 |

### C4 通用查看器与编辑器（13 项）

三个支撑件决定成败：`RandomAccessSource`（Hex）、PDFBox（PDF 工具箱）、sora-editor（语法高亮）。

| 分组 | 编号 | 主线 |
| --- | --- | --- |
| 文档 | F06 | PDFBox 合并/分割/加密/解密/删页，大文件用临时文件模式 |
| 文档 | F91 | POI 提取 → HTML → WebView 渲染（方案 A，保真度较高） |
| 文档 | F90 | OFD = ZIP + XML，页面转 Canvas/SVG 只读预览 |
| 文本 | F20 / F25 / F40 | XML 格式化；sora-editor 多语言高亮；JSON 树形 + 转换 |
| 文本 | F61 | Hex 编辑器：虚拟列表 + 随机访问 + 增量写回 |
| 文本 | F74 | 数据库编辑器：副本读写 + 表格 UI + SQL 控制台 |
| 预览 | F77 / F78 / F58 | Markwon 渲染；WebView 本地加载；Typeface + sfnt 元数据 |
| 转换 | F39 | SVG ↔ VectorDrawable，覆盖常用标签子集 |

### C5 APK/DEX 逆向工程（37 项，核心）

**一条统一流水线**：

```
unpack → 改写工作区 → repack(zipflinger) → align(16KB) → sign(apksig v1+v2+v3) → 校验/安装
```

配合 `SigningKeyStore` 管理内置调试密钥、导入 PKCS12/JKS、随机生成密钥。

按风险分三档：

| 档位 | 编号 | 说明 |
| --- | --- | --- |
| **低风险 · 先做** | F34 属性查看、F21 字符常量、F27 对齐、F57 随机签名、F01 互转、F04 签名共存、F49 伪加密 | 单点实现，复用成熟库 |
| **中风险 · 可交付** | F24 Dex 编辑、F13/F32 反编译、F16 插桩、F10 加固判断、F19 禁截屏、F02 合并分割、F28 修复、F35–F38 smali 辅助 | 需要指令级操作，但可控 |
| **高风险 · PoC 或不做** | F22 超级混淆、F23 混淆对抗、F33 控制流混淆、F42 VM 保护、F45 字符串解密、F50 Dex2C、F54 抽取壳、F88 虚拟化 | 字节码级改写 / 壳对抗，投入产出比低 |

### C6 资源、XML 与 SO（12 项）

地基是 **F15**（axml 编解码 + arsc 字符串池），其余功能在其上生长。

| 层次 | 编号 | 主线 |
| --- | --- | --- |
| 地基 | F15 | axml 反编译/回编译 + arsc 树形浏览 |
| 翻译 | F55 / F71 | arsc 字符串导出/导入；values/strings.xml 表格化翻译 |
| 混淆 | F05 / F43 | res 重命名 + arsc 路径同步；反混淆生成可读别名 |
| 资源加解密 | F29 / F60 | assets 内容加密 + 启动解密桩（res 加密标注实验性） |
| SO | F09 / F79 / F81 / F75 | ELF 解析取 .rodata 字符串；section 编辑；section/symbol diff；strip + 加密 |

### C7 媒体处理与播放（7 项）

| 线 | 编号 | 主线 |
| --- | --- | --- |
| ffmpeg | F07 | `FfmpegCommandBuilder` + `LongTaskManager` 进度解析 |
| ffmpeg | F96 / F98 | 音频工具箱（变速/响度/均衡器）；图片批量/转 PDF/长图/抽帧/EXIF |
| Media3 | F59 / F97 / F87 | 后台播放 + 通知栏；字幕/音轨/PiP/续播；HLS/DASH + Chromecast |
| Bitmap | F92 | 裁剪/滤镜/涂鸦/马赛克 + 网格切图 |

### C8 文档与电子书（2 项）

两项均为 P2 / XL，且需明确能力边界：

- **F53**：设备端无高保真转换引擎，只能做「文本级提取」，须标注保真度等级。
- **F95**：EPUB / FB2 / TXT / CBZ / CBR 自研解析 + 阅读器 UI + TTS 朗读。

### C9 安全与密码工具（3 项）

| 编号 | 功能 | 主线 |
| --- | --- | --- |
| F12 | 字符串转换工具箱 | 纯 Kotlin 编解码集合，**最易交付的 P0** |
| F93 | 二维码/条码 | ZXing 生成（含 WiFi/vCard 模板）+ 图片识别 + 相机扫描 |
| F94 | 密码箱 | 编码/古典密码/对称/哈希/TOTP/JWT/PEM 全离线 |

### C10 系统与设备工具（8 项）

全部依赖系统权限通道：

| 权限通道 | 编号 | 功能 |
| --- | --- | --- |
| Shizuku | F64 / F85 / F86 / F89 | 安装 apk/apks；应用批量禁用/冻结/卸载/提取；应用详情；进程管理 |
| 无障碍 | F63 / F80 | Activity 记录；布局查看器 |
| MediaProjection | F51 | 屏幕取色器 |
| 悬浮窗 | F52 / F73 | 屏幕标尺；分贝测试仪 |

---

## 六、实施顺序（2.0 → 2.6）

| 阶段 | 目标 | 包含项 |
| --- | --- | --- |
| **2.0 基础设施** | 打通公共能力 | 第四节 6 块地基 + 修复优化文档中的 8 个 P0 缺陷 |
| **2.1 基础缺口** | 高频刚需 | C1 全部、F31/F67/F82、F40/F61/F78、F64/F85、F70 |
| **2.2 逆向地基** | 解包 / 编解码 / 签名 | F15、F34、F21、F27、F57、F04、F01、F28、F49、F48(读) |
| **2.3 逆向进阶** | 编辑与注入 | F02、F24、F13、F32、F35–F38、F10、F16、F19、F55、F71、F81、F09 |
| **2.4 媒体与文档** | 消费级功能 | F59、F97、F07、F96、F92、F98、F06、F77、F91、F58、F93、F94、F12 |
| **2.5 系统与长尾** | 系统工具与高难项 | F63、F51、F52、F73、F86、F89、F47、F56、F66、F08、F68、F99、F100、F41、F83、F76、F80 |
| **2.6 高难探索** | 风险自评后再决定 | 25 项字节码 / 壳类功能，**逐项 PoC 后再决定是否排期** |

---

## 七、三条硬约束（贯穿全篇）

1. **工程约定不变**：单模块、不新增 Gradle module；功能页为「独立 Activity + Compose」；读写走 `FileEngine`，长任务走 `TransferManager`，完成后 `FileChangeBus.notify(dir)`。
2. **大文件禁止全量读入**：统一 `readPrefix` + 流式 + 随机访问，这是 OOM 的唯一对策。
3. **逆向功能合规**：定位「本地文件分析工具」，不内置破解服务、不上传用户文件，首次使用展示合规声明。

---

## 八、关键风险与对策

| 风险 | 影响 | 对策 |
| --- | --- | --- |
| 原生二进制体积与 ABI | APK 膨胀 | 按 ABI 拆分，二进制按需下载 |
| dex 指令级改写破坏 ART 校验 | 生成的 APK 无法安装 / 闪退 | 每步回包后 apksig 验证 + 真机冒烟；提供「还原」与「仅预览」 |
| arsc / axml 重写错误 | 资源错乱 | 复用 apktool 成熟实现；写回后自动校验 + 保留备份 |
| ffmpeg 许可证 | GPL 传染 | LGPL 构建，或仅用系统 MediaCodec 做简单转码 |
| sora-editor LGPL | 分发合规 | 动态链接 + 保留 LICENSE/NOTICE |
| 无障碍 / MediaProjection 权限 | 功能不可用 | 分步引导 + 降级（无无障碍则走 root） |
| Android 15 16KB 页对齐 | 新系统安装失败 | F27 强制 16KB 对齐 so，作为打包默认 |
| 大文件 OOM | 崩溃 | readPrefix + 流式 + RandomAccess |
| 逆向功能合规争议 | 上架 / 法务风险 | 本地分析工具定位 + 合规声明 |

---

## 九、与优化文档的关系

本方案只回答「功能怎么实现」。`optimization_and_feature_proposal.md` 中的 8 个 P0 缺陷（编辑器截断、引擎缓存键、覆盖删除、移动未 rename、Key 明文、明文流量、大文件读入、TransferManager 生命周期）是新增功能能否稳定运行的前提，**必须在 2.0 阶段一并修复**，否则新功能会放大既有问题。
