# 真机补充验收：realme RMX3888 × 50 张照片

日期：2026-12-19 21:29–21:42（Asia/Shanghai）  
环境：Windows 主机上的真实 `backEnd`（Node.js 24.19.0，`0.0.0.0:8787`）+ USB 连接的 realme RMX3888（Android 16 / API 36）+ 最新 debug APK。  
与 [VERIFICATION.md](VERIFICATION.md) 的 Android 37 模拟器验收相互补充；本轮未用临时桩、未清空真实图库，只通过 ADB 操作真实系统 UI 与真实后端。

## 1. 安装与真机配置

- `adb devices -l` 确认设备 `RMX3888` 在线；`adb install -r phoneApp/dist/image-back-debug.apk` 返回 Success，`versionName=1.0`, targetSdk=37，`lastUpdateTime=2026-12-19 21:29:27`。APK 为此前 Android 17 本地网络权限修复后的构建：25,719,965 B，SHA-256 `5AEE72A9A81C001D8906134D4C8D4343C2A9735A975D6DF19EFA6D4A11EB1CE8`。
- 首次打开由系统授予“全部照片和视频”媒体权限；启动首次 50 项备份时由系统弹出通知权限并允许。Android 16 无 API 37 的 `ACCESS_LOCAL_NETWORK` 运行时分支。
- 后端原只监听回环且没有客户端令牌。为真机联调，在停服期间由本机管理员把已保存的工作设置设为 `host=0.0.0.0, port=8787`（持久化；以后 `npm start` 直接监听局域网），生成新的客户端令牌并只保存其 SHA-256。令牌明文不写入文档或诊断。
- 真机输入访问令牌时发现：realme 的输入法会把连字符 `-` 变成全角 U+FF0D，还在长串中漏掉部分数字/插入分词空格。最终用适合人工输入的 40 字符（小写字母 + 2–9 数字交替分组，熵约 174 bit）令牌，输入后通过 UI 可访问文本逐字核对，真机 `测试连接` 成功才保存。输入期间临时切到 Sogou IME 完成准确输入，随后已恢复设备原 IME（WeType）。管理页“复制令牌/粘贴到 App”可避免此输入法问题。
- App 设置：后端主机为 Windows 主机的 Wi-Fi 局域网 IPv4（与手机同一 `/24`）、端口 8787；先“测试连接”显示 `连接成功，令牌有效 · 服务版本 1.0.0`，再“验证并保存”显示 `连接检查通过 / 设置已保存`。后端真实监听 `0.0.0.0:8787`，手机通过局域网可达（不是 ADB reverse，也不是模拟器）。
- 管理员此前已启用目标 `备份1`（真实目录 `C:\Apps\File_xf\image_back`）。真机测试前目标健康、`enabled=1`，该目录只存在内部 `.imageback`，没有旧媒体。

## 2. 真机操作与用户可见结果

1. 连接后打开图集 Tab：显示 `服务器已连接`、读取到真实 MediaStore 图集和媒体数。
2. 进入一个含 **69 张图片**的相册，初始全部未同步中性；点“同步状态”后向真实后端批量查询，69 项全部成为未备份蓝色候选（目标 1 个，k=0/n=1）。此时后端 `operations=0, media=0, logs=0`。
3. 点“按数量备份”，输入 `n=50`，下一步先核对实际清单。界面显示：`按创建时间戳从早到晚，选取最早的 50 项（共 69 项未备份）`；汇总 **50 项、50 图片、0 视频、103 MB**；实际清单 50 行，均为图片。
4. 点“开始备份 50 项”。首次触发通知权限弹窗；允许后任务继续。上传期间观察到任务页 `正在上传`、进度，后端计数从 40→47→50 持续增长，最终自动结束。
5. 最终 App 任务页：`已完成`、`按数量备份 · 输入 50 项 · 本次处理 50 项`、`50 项全部 / 50 项已结束 / 50 项已校验`；可见项逐条 `已校验 1/1`、目标 `备份1 · 已校验`。任务结束后前台服务已退出，应用进程正常存活，logcat 未发现 FATAL EXCEPTION。
6. 最终日志页：成功数 **50**、`项全部启用目录已校验`、有疑惑 **无**、其他注意提示 `按数量 50 发起，本次实际处理 50 项。`；`已显示全部日志 · 永久保留，不会自动清理`。App 仅展示三类用户内容，没有哈希/目录矩阵/内部错误码。
7. 回到相册：顶部实际计数 `全部 69 / 未备份 19 / 已备份 50`。点“已备份 50”筛选后，可见卡片均为绿色边框 + `已备份 1/1` + 最近确认时间；未被选中的 19 张仍为蓝色。随后重启后端，手机上点刷新仍保持 `已备份 50 / 未备份 19`，没有退化为上次确认缓存。

说明：真机截图含私人相册缩略图/文件名，只用于本次现场验证，不复制进仓库文档或截图交付目录。

## 3. 服务端数据库与真实文件核验

最终 SQLite 事实：

- `operations`：1 条，`kind=by_count, mode=by_count, album_name=bili, requested_count=50, state=COMPLETED, hint=NULL`；`created_at`→`finalized_at` 约 36.6 秒；`finalized_at=log_generated_at`，同事务。
- `operation_items`：50 条，ordinal 0..49 连续；`action=upload` 50、`state=DONE` 50。
- `upload_sessions`：50 个全部 `COMPLETED`；`received_bytes=size_bytes`、`next_chunk=ceil(size/chunk_size)` 50/50 平衡；`chunk_size` 全为 4 MiB。**共 63 个分片：37 个会话 1 片，13 个会话 2 片**；单文件最小 6,799 B、最大 7,892,350 B，总原字节 **107,644,341 B**（确认页约 103 MB）。
- `replicas`：50 条全部 `VERIFIED`，`failed=0`，`attempts` 全为 1，单个启用目标 `备份1`。
- `backup_logs`：1 条 `kind=by_count, success_count=50, doubtful_json=[]`，notes=`按数量 50 发起，本次实际处理 50 项。`；日志不含哈希、大小、路径或内部码。
- 正式目录 `C:\Apps\File_xf\image_back\bili`：**恰好 50 个文件**，无额外文件；目标根目录只有 `.imageback` 与 `bili`。服务端逐文件重新计算 SHA-256/大小并与 DB 的 `media` 行比较：**50/50 完全一致**，合计 107,644,341 B，无哈希后缀、无改名、无额外临时文件。

手机原始文件核验：

- 用设备 `content query` 读取真实 images MediaStore，按 50 个 DB 原始文件名匹配：**50/50 唯一匹配**，均位于设备 `/storage/emulated/0/Pictures/bili/`，无同名重复候选；手机 `_size` 与 DB `size_bytes` 50/50 一致，合计 107,644,341 B。
- 在实体手机上用 `sha256sum` 计算这 50 个原始文件的设备侧 SHA-256，与后端 DB 已校验摘要逐项比较：**50/50 完全一致，0 缺失，0 不一致**。结合服务端对落盘正式文件的重新摘要，证明手机原字节 → 后端正式副本全链路一致。

## 4. 真机发现的后端 bug 与修复

核验时发现：任务已 `COMPLETED` 且 50 个正式文件校验成功，但 `backEnd/data/staging` 竟残留 50 个 `.part`，`media.source_upload_id` 仍非空。

- **根因**：Worker 通过内部 `refreshOperationInTx → finalizeOperationInTx` 完成任务时，绕过了公开的 `refreshOperation()` 包装器；清理只在包装器/部分 HTTP 路径调用，因此“Worker 驱动的正常终态”不会立即排队清理。此前自动化测试在任务后又创建了 no-op 操作，意外用同一媒体触发了清理，漏掉了该路径。
- **修复**：在 `finalizeOperationInTx` 设置终态后直接 `queueStagingCleanup([op.id])`；微任务在外部事务提交后运行，清理函数重新检查操作确为终态、确有 `VERIFIED` 副本才删除 staging 并清空 source 引用。事务回滚时状态检查会阻止误删。
- **回归测试**：强化 `upload-flow.test.ts`，在 Worker 终态之后、创建 no-op 之前立即断言 `stagingDir` 为空且所有 media 的 `source_upload_id=null`，旧代码会失败。
- **实测复核**：`npm run verify` 重新通过（25 tests）；重启当前真机数据的后端加载修复后，启动对账清理遗留的 50 个 staging：`stagingFiles=0, mediaStillReferencingStaging=0`；重启后再核对正式目录仍 **50 文件、50 个 SHA-256 全部匹配 DB**，`media=50, VERIFIED=50, COMPLETED operations=1, logs=1`。手机上刷新后仍 50 已备份/19 未备份。

## 5. 边界

- 这轮真机联调使用 **1 个启用目标**，验证 50 张真实图片（其中 13 个文件 >4 MiB，走了两片；其余单片）全成功、全部绿、日志 success=50。多目录部分失败/重试/取消补齐/复核撤销/暂停继续等已由后端自动化与 Android 37 临时桩/真实后端上一轮覆盖，本轮未在真机重放。
- 未对真机做长时间锁屏、系统回收、跨 Wi-Fi 切换、真实空间不足或 50 张以外的压力测试；未测试 Android 17 的本地网络权限于 realme Android 16 上不存在。
- `host=0.0.0.0:8787` 已保存，`npm start` 会监听所有网卡以允许局域网手机。安全仍依赖客户端令牌和管理员口令，只在可信局域网使用，不适用于公网明文 HTTP。
- 验收结束时保留真实后端运行（可见 CMD 窗口 `ImageBack Backend (LAN)`），手机仍连接并停留在“已备份 50”绿色筛选，便于现场复查；没有删除任何手机照片、备份副本或真机日志。临时测试截图/映射文件不属于仓库交付，不修改项目文档截图目录。

## 6. 2026-12-21 在线图库真机反馈：HEIC 缩略图与保存记录

- 同一台 realme RMX3888（Android 16）在后续版本上连接正式后端，已通过 1.3 (4) 成功保存过 Camera 图片；反馈 comment 的图片与 Camera 的少数图片只有在线网格占位，点开原图正常，并且每次保存到手机后在线页留下“保存到手机 · Camera”卡片。
- 根因是生产文件的**实际编码**：comment 的 29 个 `.png` 和 Camera 的 2 个 `.heic` 都是 HEVC HEIF，Sharp 预构建缺 HEVC 解码器。后端加 `heic-decode` Worker 分支后，在最终 1.4 (5) App 中重新进入两个图集：comment 三列网格的图片和视频帧全部显示，Camera 顶部两张 HEIC 均显示；31/31 个原失败项都有实际派生 WebP，新进程无 thumbnail_failed 诊断，无临时快照。数据和隐私边界详见 [VERIFICATION 第 10 节](VERIFICATION.md)。
- App 1.4 (5) 把已结束的 `restore_tasks` 直接作为本机保存日志，与服务器备份日志按时间合并到“备份与保存日志”页；结束时不再在在线图集显示保存卡片。真机日志页显示 3 条原有已完成 Camera 保存记录（2 条新保存、1 条已存在；顶部为“本次新保存 0 项，手机中已存在 1 项”），标为“保存到手机”，并可见下方较早的服务器照片备份 500/300 等永久日志；在线页不再出现旧的已完成保存卡片。
- 本轮通过 ADB 实际截图仅用于现场核对，截图含私人相册，未复制到仓库或文档截图目录；没有删除用户保存日志/文件，没有新增上传、保存、重试或服务器备份日志，手机里的原有文件保持不动。新增/删除/重试保存日志的真机 UI 边界见 [App 验证第 12 节](../../phoneApp/docs/VERIFICATION.md)。
