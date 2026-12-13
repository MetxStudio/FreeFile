工作周期计划已生成：[work_cycle_plan.md](computer:///d:/1AndroidProject_D/FreeFile2/.trae/documents/work_cycle_plan.md)

## 审计发现（关键问题，均带代码位置）

审计了 15 个已有模块，其中 4 个判定为 🔴 需重构：

| 模块 | 核心问题 |
| --- | --- |
| 文本编辑器 | [TextEditorScreen.kt](file:///d:/1AndroidProject_D/FreeFile2/app/src/main/java/com/freefile/ui/editor/TextEditorScreen.kt#L156-L164) 读全量后截断 1MB 却仍可保存 → **保存即覆盖丢数据**；保存固定 UTF-8，UTF-16 文件保存后乱码 |
| 传输任务 | [TransferManager.kt](file:///d:/1AndroidProject_D/FreeFile2/app/src/main/java/com/freefile/operations/TransferManager.kt#L35-L38) 任务仅存内存、`HashMap` 无同步、200ms 轮询，无前台服务/断点续传 |
| 音频播放 | [AudioPage.kt](file:///d:/1AndroidProject_D/FreeFile2/app/src/main/java/com/freefile/ui/media/audio/AudioPage.kt#L79-L84) 每页新建播放器、切走即暂停，不是真正的播放器 |
| 局域网快传 | [ShareServer.kt](file:///d:/1AndroidProject_D/FreeFile2/app/src/main/java/com/freefile/share/ShareServer.kt#L26-L33) 只有 JSON 接口，**PC 浏览器无法传文件** |

另外发现 [CompressEngine.kt](file:///d:/1AndroidProject_D/FreeFile2/app/src/main/java/com/freefile/tools/unzip/CompressEngine.kt) 整文件被注释（死代码）；PDF 与媒体查看器只接受本地 Uri，远程/压缩包内文件打不开；点九、富文本、终端、网页查看器基础较好，属 🟡 打磨级。

## 计划结构

**7 个工作周期，按依赖排序，以「退出标准」为界（不绑定固定时长）**：

| 周期  | 主题 | 硬门槛 |
|-----| --- | --- |
| W1  | 数据安全与稳定性 | 大文件不再截断、编码不变形、杀进程任务有归宿 |
| W2  | 文件浏览与操作 | 3000 项目录流畅、拖拽/批量改名/冲突决策可用 |
| W3  | 查看器成熟化 | 文本/PDF/网页支持状态恢复与远程打开 |
| W4  | 媒体中心 | 音频后台播放、退出续播、远程视频可播 |
| W5  | 工具模块 | 点九/富文本/终端/工具托盘达到可交付质量 |
| W6  | 网络与远程 | PC 浏览器完成传文件、断网重连不丢任务 |
| W7  | 打磨与发布 | 全量回归通过、无 P0/P1 崩溃、release 可安装 |
| W8  |

文档中还包含：66 条具体任务（涉及文件 + 验收标准 + 责任人 A/B）、双人协作约定（分支/提交/互审/冲突预防）、18 项合并前回归清单、逐任务勾选追踪表、周期结论模板。

建议先执行 **W1**，因为编辑器丢数据和任务丢失会放大后续所有功能的问题。需要我现在开始 W1 的具体实现吗？