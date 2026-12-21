# 照片备份 · Android App

第三阶段手机端实现，原始依据 `IB-REQ-001 v1.0` 与技术设计说明书 v0.1；此后已落地图集大小写身份合并与逐张上传后立即校验。
第四阶段已新增真实后端 [backEnd](../backEnd/README.md)，并在 Android 37 模拟器完成 App ↔ 真实后端的联网联调；本目录保留 App 源码、构建产物与手机端文档。

> **设计增量待实现：** 2026-12-21 已将[需求分析报告 v1.1](../document/照片备份需求分析报告.html)与[技术设计说明书 v0.2](../document/照片备份技术设计说明书.html)更新为新增“在线图库”（服务端只读浏览、单项/整本原图保存回系统图集）。该增量**尚未编码、未包含在现有 APK 或下面的已实现功能与 API 契约中**；现有运行实现和验证记录仍对应此前的本地备份基线及已落地增量。

- Android：Kotlin 2.2.10、Jetpack Compose、Material 3、minSdk 23、compile/targetSdk 37
- 本地：Room、DataStore、Android Keystore（AES-256-GCM）
- 媒体：MediaStore + ContentResolver、Coil 3 + VideoFrameDecoder、Media3 ExoPlayer
- 传输：OkHttp、kotlinx.serialization、Foreground Service（`dataSync`）
- 后端交互：按 App 侧的 [v1 接口约定](docs/API_CONTRACT.md) 实现；真实后端位于 `../backEnd`，两端按同一约定联调通过

## 已实现的功能

### 图集、权限与媒体

- 只通过系统 MediaStore 读取当前获准访问的图片和视频，不遍历任意目录，不写回原文件。
- 分别处理 Android 6～12 存储权限、Android 13 图片/视频权限、Android 14+ 全部授权和“仅选择部分照片/视频”。
  部分授权显示明确提示，只展示当前可见集合，不将未授权项目推断为蓝色或绿色；无权限不能上传。
- Android 17 / API 37 及以上新增运行时“本地网络”权限（`ACCESS_LOCAL_NETWORK`）：点“测试连接/验证并保存”时若尚未授权，系统会弹出授权请求；拒绝后提示到系统设置开启再重试。旧系统没有此权限，直接按原流程运行。
- 图集列表、相册封面、图片/视频混排网格；视频有播放标记、时长和真实帧缩略图；缩略图缺失显示类型占位。
- 浏览排序遵循 FR-A02：拍摄时间倒序，缺失回退到添加/修改时间；数量选择严格使用 N-07 的创建时间口径。
- 支持按“全部 / 未备份 / 已备份”筛选；未同步为中性占位，未获服务器确认不变绿。

### 备份状态与选择

- 图集和 `k/n` 状态来自服务器批量状态接口；离线显示“上次确认”与时间，颜色来自本地缓存，不自行写绿。
- 状态缓存按“服务器基址 + 图集 + 原始文件名 + 实际字节数 + SHA-256”归属；换服务器不会复用另一服务器的旧颜色。
- 手动逐项选择：点击选择/取消，显示已选数量、总大小，确认后创建任务。
- 按数量选择 n：
  - 仅当前图集，图片/视频各计 1 项；
  - 只选服务器确认的蓝色候选，包含 `0 < k < n` 的部分成功项；
  - 按 `DATE_ADDED` 从早到晚（缺失回退 `DATE_MODIFIED`，相同按 `_ID` 升序）取最早的 n 项；
  - n 大于未备份数时取当前图集全部未备份项；U=0、n≤0 或状态未完整确认时不创建任务；
  - 先计算全部缺失指纹并向服务器刷新全部状态，再展示实际原始文件名、图片/视频数量、总大小；确认前不建任务；
  - 确认后发送固定清单快照；之后不再扫描或自动加入新媒体。
- 预览只读：图片双指缩放；视频用 ExoPlayer 播放；详情显示原名、图集、类型、格式、大小、时长、创建/拍摄时间、各启用目录别名与状态、最近确认、本机任务进度、冲突提醒、复核入口和日志提醒。

### 持续上传与恢复

- 用户确认后启动 `UploadForegroundService`（`dataSync`，通知渠道“备份上传”，持续通知带真实进度和“停止上传”动作）。
- 一张图片/一段视频只由 App 上传一次；不压缩、不转码、不改名、不修改 EXIF，App 不指定宿主机目录。
- 按服务器会话返回的 `chunkSize`（v1 固定 4 MiB）顺序分片；每片从 ContentResolver 按偏移只读原始字节，内存占用约 4 MiB + 流缓冲，不把大视频整段读入。
- PUT 带 `X-Chunk-SHA256`，支持重复同摘要分片；网络错误、认证暂时失效、HTTP 5xx/可重试错误指数退避 + 抖动持续重试，不把任务标成功。
- 前台服务/进程被回收后保留 Room 状态、会话 ID、分片位置；重新进入 App 自动把活跃任务置为 `PAUSED_SYSTEM` 并恢复，先向服务器查询 `receivedBytes/nextChunk` 再传剩余分片。
- 用户“停止上传”是协作停止：当前分片完成后不再发下一片，持久化为 `PAUSED_USER`；只有用户点“继续”才开始同一任务，不重选、不重复成功目录。
- **逐张上传、逐张校验**：每张 `complete` 成功后立刻 `GET /operations/{id}` 并约每 300 ms 轮询，等该项到 `DONE` 或 `DOUBTFUL` 后才开始下一张待上传项；恢复时若本地已有 `COMPLETED` 但服务器尚未给出该项终态，也先补等该项，不会并发上传后续项。每轮快照立即写入 Room，任务页实时显示“已上传 / 已结束 / 已校验 / 校验中”等计数，单项目标 `verifiedCount` 也随每个启用目录校验完成递增。
- 没有待上传项后进入 `WAITING_REMOTE`，约每 500 ms 轮询服务器操作直到终态；只有服务器确认所有启用目录 `VERIFIED` 后，刷新状态才显示绿色。
- 终态：
  - `COMPLETED / PARTIAL / FAILED / CANCELLED` 显示结果、可读原因、日志入口；
  - `PARTIAL/FAILED` 的 `DOUBTFUL` 项支持“重试未完成项”，创建**新操作 + 新幂等键 + 新日志**，只带未完成项，已校验目录不重写；
  - 创建前失败（如无启用目录、输入不合法）保留可重试/可移除的本机记录；
  - 服务器上已删除/丢失的操作或会话显示可读错误，不会假成功。
- `onTimeout(startId, fgsType)` 处理 Android 15+ 的前台服务时限：协作标记系统暂停，不假完成。

### 日志、设置与补齐

- 日志页从后端分页读取永久日志；每张卡只显示三类内容：成功数量、有疑惑的原始文件名 + 一句原因、其他注意提示。
- 成功数直接采用服务器只统计全部启用目录已校验的结果；App 不把部分成功计入成功。
- 单条删除、勾选多条批量删除；超过 500 个 ID 自动按 500 分批；每类删除都有明确确认，文案说明“只删日志、不影响文件/颜色/副本/校验”。
- 删除日志后只从本地列表移除并刷新；不调用状态变更，不改变状态缓存、任务副本或任何备份文件；已删除日志不复活（服务器契约要求保留 `log_generated_at`）。
- 设置页：IPv4/域名 + 端口（也可粘贴 `http://host:port` 或 `host:port`），不接受路径、查询、用户信息、HTTPS、localhost/127 回环、非法端口等。
- “测试连接 / 验证并保存”先 `/health`，再以令牌访问需认证的 `GET /settings/backfill`；分开提示地址不可达、认证失败、服务版本不兼容、服务未就绪；验证失败不覆盖原设置。
- Android 17+ 的本地网络权限授权结果会续接刚才的“测试连接”或“验证并保存”动作；未授权时不会把网络超时误报成令牌错误。
- 访问令牌输入不回显已保存值；通过 Android Keystore 的 AES-GCM 随机 IV 加密后写 DataStore；`allowBackup=false`；清除连接会清地址和加密令牌，不动服务器数据。
- 旧文件补齐：开关、年月日时选择（设备本地时区，保存 UTC 毫秒）、待开始/进行中/需处理/已完成（已失效）/已停止等状态；4 秒轮询并在回到页面/手动刷新时更新。
- 补齐开关的失效时间会被界面拦截并提示“先修改日期和时间”；同时处理后端 `BACKFILL_TIME_UNCHANGED`。
- 补齐完成后显示自动失效、最近成功数量/有疑惑数量/时间/提示；补齐由后端执行，App 离线不影响。
- 复核入口：调用 `POST /media/{id}/verify`，异步轮询最多约 8 秒后刷新当前状态；结果及“复核日志”由后端写入。

## 界面截图

以下 18 张截图由 Android 37 模拟器真实运行截取（1080×2400，无窗口模式），记录第三阶段功能；其数据来自当时临时本机验收桩，详见[验证记录](docs/VERIFICATION.md)，不属于项目后端。第四阶段连接真实 `../backEnd` 后重新上传 5 项、全部变绿、查看真实日志的截图位于 [backEnd/docs/screenshots](../backEnd/docs/screenshots)（`android37-real-backend-*.png`）。

| | |
|---|---|
| ![首次启动授权引导](docs/screenshots/00-onboarding.png) | ![已连接图集列表](docs/screenshots/01-albums-connected.png) |
| 首次启动：仅申请媒体权限，不自动上传 | 已连接后的系统图集与真实缩略图 |
| ![图集两色状态](docs/screenshots/02-camera-statuses.png) | ![图片预览详情](docs/screenshots/03-image-preview.png) |
| 两色边框 + 文字/k-n + 中性占位；部分成功仍为蓝色 | 图片缩放预览、原名、大小、逐目录结果、最近确认 |
| ![视频预览详情](docs/screenshots/04-video-preview.png) | ![按数量确认清单](docs/screenshots/05-quantity-preview.png) |
| ExoPlayer 只读预览视频；显示时长与逐目录结果 | n 大于未备份数时取全部；展示实际清单、数量和总大小 |
| ![逐项手动选择](docs/screenshots/06-manual-selection.png) | ![手动备份确认](docs/screenshots/07-manual-confirm.png) |
| 逐项手动选择；选择/进度标记不遮盖外框 | 确认后按原始字节上传；仅手动发起 |
| ![任务准备中](docs/screenshots/08-task-preparing.png) | ![手动暂停](docs/screenshots/09-task-paused.png) |
| 前台服务已启动，等待首个分片确认 | 当前分片完成后协作暂停；显示已确认 4 MB |
| ![恢复上传](docs/screenshots/10-task-resumed-uploading.png) | ![任务完成](docs/screenshots/11-task-completed.png) |
| 从已确认分片续传；按服务器真实进度显示 | 所有启用目录校验后完成，显示逐目录结果和日志入口 |
| ![补齐进行中](docs/screenshots/12-backfill-running.png) | ![补齐完成并失效](docs/screenshots/13-backfill-completed-invalidated.png) |
| 到点由服务器执行，App 显示进行中 | 完成后开关自动关闭、时间失效并更新最近结果 |
| ![永久日志](docs/screenshots/14-logs.png) | ![多选日志](docs/screenshots/15-logs-multiselect.png) |
| 成功数量、有疑惑的原始名称、注意提示三类内容 | 勾选多条后批量删除；文案明确只删日志 |
| ![删除确认](docs/screenshots/16-log-batch-delete-confirm.png) | ![部分照片授权](docs/screenshots/17-partial-photo-permission.png) |
| 删除前确认：仅删日志，不改颜色、副本或文件 | Android 14+ 部分授权提示；未授权不推断状态 |

## 工程结构

```
app/src/main/java/com/example/image_back/
├── MainActivity.kt / ImageBackApplication.kt / AppContainer.kt  手工 DI、前后台恢复钩子
├── domain/                 纯 Kotlin 模型、SelectionPlanner、域名地址规范化
├── data/local/             Room 实体/DAO/AppDatabase（导出 schema）
├── data/remote/            v1 DTO、OkHttp 客户端、错误映射
├── data/settings/          DataStore + Keystore AES-GCM 令牌
├── data/media/             MediaStoreSource、FingerprintService、BackupStatusRepository
├── data/OperationRepository.kt  意图落库、幂等键、服务端快照合并、重试
├── transfer/               UploadEngine、UploadForegroundService、PauseRequest
└── ui/                     Compose 主题、四 Tab、图集/预览/任务/日志/设置
app/schemas/…/1.json        Room 版本 1 导出 schema
app/src/test/…              31 个 JVM 单元/协议/进度测试
docs/                       截图、App 侧 API 约定、验证记录
```

### 本地持久化

- `fingerprint_cache`：媒体 ID + `DATE_MODIFIED` + 元数据大小 → SHA-256、实际读取字节数。任何键成员变化即重算。
- `media_status_cache`：服务器基址 + 图集 + 原名 + 实际大小 + SHA-256 → green/blue/unavailable/unknown、k/n、上次确认时间、缓存时间、冲突、mediaId、逐目录 targets JSON。
- `pending_operations` / `pending_items`：本地任务状态、目标服务器基址、幂等键、服务端操作 ID/状态/日志 ID、每项上传会话、chunkSize、服务器已确认字节、nextChunk、逐目录进度、可读错误。
- 用户日志、副本、校验权威记录都在后端；App 不把日志复制进 Room，不把删除日志当成删文件。
- 令牌只在 Keystore 加密后的 DataStore 中；Room 和诊断输出不含令牌或原始媒体字节。

### 上传引擎关键行为

- 任务严格串行流水线：同一操作内按 ordinal 选下一项，App 同时只发一个分片；一张上传被服务器接收后先等该项 `DONE/DOUBTFUL`，再选下一项。状态判定由纯 Kotlin `nextUploadStep` 提供并单测，避免陈旧快照导致下一张抢先上传。
- 每次恢复先 `GET /uploads/{id}` 获取 `nextChunk/receivedBytes/chunkSize`，不信任本地上一次的瞬时进度；服务端确认值是断点依据。
- `CHUNK_REJECTED` / `UPLOAD_STATE_INVALID` 不盲目重发同一片，而是重新查询会话；摘要或大小不符不进入成功。
- 网络失败、5xx、401 会持续退避重试；操作已暂停/工具被取消不会误标成功。引擎的停止请求使用值比较清除，避免重复 `String` 对象导致“继续后又被旧停止请求暂停”。
- UI 任务计数由 `operationProgress` 从 Room 的服务器快照计算：已上传=本次已接收字节的 upload 项，已结束=`DONE/DOUBTFUL/NOOP`，已校验=`DONE`（不含 noop），校验中=已上传但未结束，有疑惑=可重试的 `DOUBTFUL`；通知标题/进度/计数由同一引擎状态镜像，前台服务退出后通知移除。

## 构建与运行

本机已安装 Android Studio、Android SDK 37 和 JDK；无需额外环境变量。

```powershell
cd C:\Apps\DeepSeek\workspace\image_back\phoneApp
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r .\app\build\outputs\apk\debug\app-debug.apk
```

- 可安装调试包：[dist/image-back-debug.apk](dist/image-back-debug.apk)（debug 签名，仅验收用；正式发布需打 release 包并由项目方签名）。
- APK SHA-256 与构建时间见[验证记录](docs/VERIFICATION.md)。
- 首次启动必须由用户在系统弹窗授予媒体权限；通知权限在首次确认备份时再申请。拒绝通知不阻止媒体权限和前台服务工作，只是系统不显示通知内容。
- 在“设置”填入已运行后端的局域网 IPv4/域名和端口、管理员生成的单客户端令牌，“验证并保存”。Android 17+ 首次会再弹出“本地网络”权限，要选择允许。当前仅支持局域网 HTTP；跨公网需在上线前部署 HTTPS，不能直接把本版明文通道暴露公网。

## 验证与边界

已执行：Gradle 单元/协议测试 27 个全通过、debug APK 构建、Android 37 模拟器上真实系统媒体库/权限/缩略图/视频播放/前台服务/3 分片上传/暂停/继续/日志删除/补齐状态/部分授权/离线标记验收。  
第四阶段再次执行 `testDebugUnitTest + assembleDebug + lintDebug`：BUILD SUCCESSFUL，27 测试通过、lint 0 errors / 11 warnings。修复 Android 17 本地网络权限后，重新构建的 APK 连接真实后端，实际完成 5 项（3 图 + 2 视频，含 9 MiB 三分片）上传、三目录校验与真实日志显示。详见[验证记录](docs/VERIFICATION.md)。

2026-12-20 图集合并/逐张校验增量：`testDebugUnitTest + assembleDebug + lintDebug` 再次 `BUILD SUCCESSFUL`，**6 个测试类、31 个 JVM 测试全部通过，lint 0 errors / 11 warnings**；debug 版本升为 `1.1 (2)`，新 APK 同时更新到 [dist/image-back-debug.apk](dist/image-back-debug.apk)。

后续在 **realme RMX3888（Android 16）真机**上覆盖安装同一最新 APK，通过 Wi-Fi 局域网连接真实后端：在 69 张图片的相册按数量处理最早的 50 张（50 图片/0 视频/103 MB），最终任务 50/50 已校验、日志成功 50、相册显示已备份 50/未备份 19；手机原始文件与后端正式副本 50/50 SHA-256 一致。详见[验证记录第 8 节](docs/VERIFICATION.md)及[后端真机记录](../backEnd/docs/REAL_DEVICE_VERIFICATION.md)。

尚未执行/不在本阶段：

- **真实后端**已在 `../backEnd` 实现；第三阶段截图/暂停等验收所用临时桩不在仓库。第四阶段真实后端联调已完成 App 数量选择 5 项上传、3 目录全部 3/3 校验、真实日志与 Android 17 权限修复，但其他手机端性能/故障场景仍沿用下方边界。
- **真机与厂商后台策略**：未在实体 Android 13/14/15 设备上验证分类权限全流程、锁屏长时间上传、Android 15 的 `dataSync` 6 小时时限回调、厂商省电回收、视频解码兼容性与万项相册真实性能。模拟器只验证了代码路径和短时行为。
- 第三阶段只在模拟器用一个 9 MiB 样例视频做 3 分片（4+4+1 MiB）暂停/恢复与 SHA-256 一致性；第四阶段真实后端用同尺寸 9 MiB 视频由真实 App 上传为 3 片成功、三目录逐字节一致，但该轮没有重新做暂停/弱网注入。更大视频、长时间断网/弱网和真实大相册未做性能测量。
- 未实现 `Navigation Compose` 依赖；单 Activity 用 Compose 状态切四个一级区域与图集详情，返回键/进程重建行为已实现。
- 未使用 `Paging 3`：MediaStore 元数据在 IO 线程一次查询并按图集分组，Compose 网格仅懒组合可见项；指纹只在同步/确认时按需计算，不阻塞首帧。万项相册真实测量仍需补做，未来可替换为 Paging。
- 未配置 release 签名、上架混淆实测、端到端 TLS/证书校验；当前按设计限于局域网 HTTP。
- 后台补齐只按服务器返回状态显示与轮询，App 不在后台常驻等待补齐；补齐调度是后端职责。

## App 侧接口约定与联调

[docs/API_CONTRACT.md](docs/API_CONTRACT.md) 是当前 App 已编码的请求/响应形状、字段含义、状态机、幂等/重试与错误码约定。真实后端 [backEnd](../backEnd/README.md) 已按此实现并与 App 完成 Android 37 模拟器联调；如双方调整字段，应同步修改本文件、App 客户端测试与后端测试。
