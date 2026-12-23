# 轻云图库（ImageBack）· Android App

第三阶段手机端实现，原始依据 `IB-REQ-001 v1.0` 与技术设计说明书 v0.1；此后已落地图集大小写身份合并与逐张上传后立即校验。
第四阶段已新增真实后端 [backEnd](../backEnd/README.md)，并在 Android 37 模拟器完成 App ↔ 真实后端的联网联调；本目录保留 App 源码、构建产物与手机端文档。

> **在线图库已双端实现并完成真实后端联调（2026-12-21）：** Android 端按[需求分析报告 v1.1](../document/照片备份需求分析报告.html)与[技术设计说明书 v0.2](../document/照片备份技术设计说明书.html)提供第五个入口、在线图集/媒体浏览、认证图片与视频预览、单项/整本图集原样保存到系统图集；[正式后端](../backEnd/README.md)也已实现 `/api/v1/library`。1.3 (4) 先在 Android 37 模拟器连接隔离数据目录的真实正式后端完成主链路；随后按 realme RMX3888（Android 16）真机反馈修复 HEIC 缩略图与保存记录位置，最终 debug APK 为 **1.4 (5)**。最终真机实际通过 comment/Camera HEIC 缩略图、在线页清理已完成保存卡片、旧保存记录并入日志页的验证；模拟器记录见[第 11 节](docs/VERIFICATION.md)，本轮真机增量见第 12 节。更早的 1.2 (3) 临时契约服务记录保留在第 10 节。

> **品牌与图标更新（2026-12-22，1.5 (6)）：** 应用显示名由“照片备份”改为 **轻云图库**，本机图集页标题与上传通知默认标题同步。启动图标改用 [轻云.jpg](../轻云.jpg) 的居中裁切：Android 8+ 使用照片前景、模糊背景和 Android 13+ 单色主题层，旧系统使用圆角方形和圆形切图。包名、数据库、接口和备份数据均未改变；本轮版本验收见[第 13 节](docs/VERIFICATION.md)。

> **界面风格重构（2026-12-22，1.6 (7)）：** 按用户提供的 [ui风格.png](../ui风格.png) 重构整套 Compose 界面：晨空浅蓝渐变、云白圆角卡片、毛笔书法主标题、月形刷新按钮、暖金选中光晕与五 Tab 玻璃底部导航；首页采用全宽精选图集 + 两列图集卡，任务、日志、设置、图集详情、在线图库和预览详情同步统一。字体、色板、形状与共用组件见 [UI 风格说明](docs/UI_STYLE.md)。本轮只改表现层和版本资源，不改变备份、保存、数据库或接口行为；新截图见第 [14 节](docs/VERIFICATION.md)。已发布到 [GitHub Release v1.6-build7](https://github.com/yeqinyu01/Image_back/releases/tag/v1.6-build7)。
>
> **2026-12-23 晚补齐时在线图库卡顿修复（后端，不影响 APK）：** App 连接同一 1.7 (8) 包；后端把目录页的资格检查从“整库每文件逐个打开”改为“首选目录真实目录项 + 非链接普通文件”，真正取缩略图/原件仍严格校验单文件。补齐期间 `/health` 平均约从 116 ms 降到 22 ms，生产库目录页服务层耗时约从 600/425 ms 降到 50/39 ms；协议/DTO/错误码未变，详见[验证第 17 节](docs/VERIFICATION.md)及[后端第 13 节](../backEnd/docs/VERIFICATION.md)。

> **旧文件补齐疑惑可删除（2026-12-23 晚，1.8 (9)）：** 在旧文件补齐中逐条列出当前疑惑，点“删除”并确认后持久排除该文件的后续旧文件补齐，不再反复生成相同疑惑；只删补齐待办，不删备份文件、已校验副本或历史日志。状态改为依据当前可处理疑惑，历史结果单独标注“历史”；手机重新上传/重试该文件会恢复以后被补齐的资格。APK 见 [dist/image-back-debug.apk](dist/image-back-debug.apk)，验证见[第 18 节](docs/VERIFICATION.md)。

> **界面逐条精简与在线图片手势（2026-12-23 晚，1.9 (10) 正式版）：** 按用户反馈精简在线图库、图集、任务、日志、设置和旧文件补齐的冗余说明与数量角标；在线图片初次打开保留上下信息，点按图片隐藏全部信息/保存区仅看图，再点恢复；纯图状态左右滑动切换图片（跳过视频），保存按钮跟随当前图片。设置副标题改为用户指定文案；测试连接、备份任务、执行日志和旧文件补齐移除指定说明块。本版本作为正式版发布到 [GitHub Release v1.9-build10](https://github.com/yeqinyu01/Image_back/releases/tag/v1.9-build10)，Release 标题为 **轻云图库**，正式签名 APK 为 [dist/qingyun-gallery-1.9-release.apk](dist/qingyun-gallery-1.9-release.apk)。APK 签名、验证与安装注意见[第 19 节](docs/VERIFICATION.md)及[正式版发布说明](docs/releases/v1.9-build10.md)。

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
- 图集列表、相册封面、图片/视频混排网格；视频有播放标记、时长和真实帧缩略图；缩略图缺失显示类型占位。本地图集缩略图不再在左上角叠加图片/视频类型小方块，选择态勾选框和上传状态仍保留。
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

- 日志页从后端分页读取永久备份日志，同时读取本机已结束的 `restore_tasks` 保存记录，按显示时间倒序合并为统一的“执行日志”；页面不再显示重复的顶部副标题和服务器/本机统计口径说明块。每张卡仍只显示三类内容：成功数量、有疑惑的原始文件名 + 一句原因、其他注意提示。服务器日志保持原分页，本机保存日志不需联网也能显示，来源用“照片备份 / 旧文件补齐 / 保存到手机”标签区分。
- 服务器备份的成功数仍只统计全部启用目录已校验；本机保存日志的成功数是 `SAVED + ALREADY_EXISTS`，明确标“项已保存到手机（含已存在）”，提示条另列新保存、已存在、失败/取消数量，不混入服务器备份成功数。进行中/系统暂停的保存仍只在在线图集显示进度卡；到终态后卡片消失，以同一份固定清单和实际结果作为本机日志展示，**不新增 Room 表或数据库版本**（仍为 v2）。
- 本机保存日志失败/冲突项列出原始文件名和可读原因，有可重试项时卡片/详情提供“重试未完成项”，重试原任务并回到在线图集显示进度。删除本机保存日志会删除对应已终止的 `restore_tasks`/`restore_items` 记录，清理其临时状态，不删除已经写入系统图集的文件，不影响服务器备份状态/日志/副本；服务器日志删除仍只调用日志删除接口。服务器未连接时仍可看、删这些本机保存记录；保存日志保留到手动删除或清除 App 数据，不是服务器永久日志。
- 服务器日志单条删除、勾选多条批量删除；超过 500 个 ID 自动按 500 分批；混合选择时只把 `server:` 键发给后端、`save:` 键交本机恢复记录删除。每类删除都有明确确认，文案说明“只删日志、不删文件/不改变颜色或副本”。已删除服务器日志不复活（服务器契约要求保留 `log_generated_at`）。
- 设置页：IPv4/域名 + 端口（也可粘贴 `http://host:port` 或 `host:port`），不接受路径、查询、用户信息、HTTPS、localhost/127 回环、非法端口等。
- 设置页副标题按用户指定改为“当前仅推荐局域网使用，非局域网出现数据泄露与软件无关”；移除“测试连接/验证并保存”下方两段保存前调用接口与明文/HTTPS 提示，保留 Android 17 本地网络系统授权提示和实际错误/成功 Banner。
- “测试连接 / 验证并保存”先 `/health`，再以令牌访问需认证的 `GET /settings/backfill`；分开提示地址不可达、认证失败、服务版本不兼容、服务未就绪；验证失败不覆盖原设置。
- Android 17+ 的本地网络权限授权结果会续接刚才的“测试连接”或“验证并保存”动作；未授权时不会把网络超时误报成令牌错误。
- 访问令牌输入不回显已保存值；通过 Android Keystore 的 AES-GCM 随机 IV 加密后写 DataStore；`allowBackup=false`；清除连接会清地址和加密令牌，不动服务器数据。
- 旧文件补齐：保留开关、年月日时选择（设备本地时区，保存 UTC 毫秒）、补齐起点与历史记录；移除“补齐状态 · …”标签块以及“补齐有异常，不会计为成功”提示块。4 秒轮询继续更新；当前可处理疑惑仍逐条展示，每条有“删除”键和二次确认；删除只持久停止旧文件补齐处理该媒体，不删除任何备份文件或历史日志。历史 `lastResult.doubtful` 保留原文并标为历史。服务端补齐设置错误仍由独立错误 Banner 显示。
- 补齐开关的失效时间会被界面拦截并提示“先修改日期和时间”；同时处理后端 `BACKFILL_TIME_UNCHANGED`。
- 补齐完成后在历史卡片保留最近成功数量、当时有疑惑数量、时间和提示（补齐起点如已失效仍标注“已失效”）；补齐由后端执行，App 离线不影响。
- 复核入口：调用 `POST /media/{id}/verify`，异步轮询最多约 8 秒后刷新当前状态；结果及“复核日志”由后端写入。

### 在线图库（已与正式后端联调）

- 底部固定五个一级入口：**图集、在线图库、任务、日志、设置**。在线图库只从服务端 DTO 构造内容，不查询 MediaStore 补内容，不要求本地媒体读取权限；本地图集与在线图集返回栈、状态互不覆盖。
- 在线图库副标题只写“只展示第一个备份文件”，移除顶部“在线只读，不等于全部备齐”说明；在线图集列表显示规范名、可用封面、图片/视频数、总字节，移除封面及列表/详情标题行的重复数量展示；本地首页与本地图集详情也去掉图集数量角标、连接状态旁的“已发现 N 个图集 · M 项媒体”统计和标题下的项数行，保留有实际信息的图片/视频/大小元数据。在线媒体页三列混合网格，按游标懒加载；移除“保存整个图集到手机”下方的说明小字。只画“在线只读”和加载/不可用状态，不把在线可查看画成本地绿/蓝边框。
- 在线只读接口：`GET /api/v1/library/albums`、`GET /api/v1/library/albums/{albumId}/media`、`GET thumbnail`、`GET/HEAD content`。全部带现有 Bearer 令牌；不把令牌放入图片/视频 URL。缩略图、原图（含放大预览）和视频使用各自认证通道。
- 图片初次打开保持顶部图片/专辑信息和底部“保存原文件到手机”；点按图片后上下两块全部隐藏只显示图片，再点一次恢复。进入纯图状态后可左右滑动切换当前已加载/可继续加载的图片（跳过视频，到已加载末尾会请求下一页）；图片加载遇到暂时性错误最多自动重试 2 次；缩放后单指拖动用于查看图片、不会误切页。保存按钮始终对应当前显示的图片。图片可双指缩放；视频用 Media3 ExoPlayer + 认证 OkHttp 数据源按 Range 缓冲播放，不预下载整段。缩略图单独有 64 MiB 上限的按服务器基址分区磁盘缓存；原图加载器全局禁用磁盘缓存，视频客户端无 HTTP 缓存。缓存/未完成原图不写入系统图集。
- 可点“保存原文件到手机”或“保存整个图集到手机”。确认框显示原名/类型/大小或整本项数、图片/视频构成、总大小及会重新占用空间的说明；保存前按“总字节＋最大单文件临时副本”做容量预检。
- 保存使用独立本地任务：`restore_tasks` / `restore_items`（Room v2 向前迁移，保留原上传/状态表），不创建服务器 operation 或备份日志。独立 `RestoreForegroundService`（`dataSync`）和“保存到手机”通知渠道（ID 4202），支持后台、通知取消和进程恢复。
- 下载到 App 私有 staged 原始文件，边写边算 SHA-256；按实际已写长度和 ETag 用 Range/If-Range 续传。只有全部期望字节、大小与 SHA-256 都吻合才交给系统图集发布器；失败/取消清理不可见残片，成功或“已存在”才保留本地文件。
- Android 10+ 经 MediaStore `IS_PENDING` 行写入完整校验后的原字节，校验最终 DISPLAY_NAME 未被系统改名后转正；Android 6–9 才在保存时申请 `WRITE_EXTERNAL_STORAGE`。不覆盖：同图集同名同内容判为已存在，不重复；同名异内容为冲突失败、保持原文件、不自动改名。
- 保存到与后续一致的图集名称身份：有匹配本地图集优先复用，视频与图片用同一规范名作桶名，App 本地会归在同一“验收相册”等图集；成功后发出 `savedRevision`，App 合并短时刷新本地图集。新恢复项打开图集时按需补算本地指纹并走原状态接口，只有服务端确认全部启用目录已校验才绿，部分目录成功仍是蓝色 `k/n`，保存本身不写绿、不上传。
- 保存终态进入日志后，在线页只观察 `RUNNING/PAUSED_SYSTEM` 的活动恢复任务，旧的已完成“保存到手机 · Camera”卡不再占在线页；日志页观察全部终态任务，并能按任务重新显示进度。旧版本已保存在 Room 的终态任务在升级后直接显示为日志，无需迁移或重新保存。
- 未配置、地址不可达、认证失效、接口 404、暂存/未校验、只读/不可写和文件冲突均有独立状态；断网不会显示为“没有照片”，在线页不提供离线完整图库。Android 17+ 缺少本地网络权限时沿用现有授权回调续接读取动作。

## 界面截图

以下前 18 张截图由 Android 37 模拟器真实运行截取（1080×2400，无窗口模式），记录第三阶段功能；其数据来自当时临时本机验收桩，详见[验证记录](docs/VERIFICATION.md)，不属于项目后端。第四阶段连接真实 `../backEnd` 后重新上传 5 项、全部变绿、查看真实日志的截图位于 [backEnd/docs/screenshots](../backEnd/docs/screenshots)（`android37-real-backend-*.png`）。在线图库的 `18-online-*.png`～`23-local-album-after-restore.png` 是最初 1.2 (3) 使用临时契约服务的历史验收图；`24-real-backend-online-grid.png`～`27-real-backend-restored-green.png` 是 1.3 (4) APK 连接真实正式后端、重新解码真实缩略图并保存后的截图。1.4 (5) 真机截图含用户私人图片和相册内容，只在现场核对，**没有提交到仓库或截图目录**。`28-qingyun-app-info.png`、`29-qingyun-app-header.png` 是 1.5 (6) 在 Android 37 模拟器上的图标/应用名和本机图集页标题验收图。`30-qingyun-ui-home.png`～`36-qingyun-ui-settings.png` 是 1.6 (7) 界面重构后的模拟器截图：首页、图集详情、在线图集列表/详情、任务、日志、设置；在线图库数据来自隔离的临时后端和用《轻云》照片生成的验收副本，不涉及用户私人图库。`41-qingyun-ui-home-clean.png`～`52-qingyun-ui-local-album-clean.png` 是 1.9 (10) 界面精简后的模拟器验收图（使用隔离临时 Node HTTP 服务与合成图片，含在线预览三态、日志非空态、补齐异常场景、本地图集无类型角标），详见[第 19 节](docs/VERIFICATION.md)。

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
├── transfer/               UploadEngine/Service、RestoreEngine/Service、系统图集发布器
├── data/media/             MediaStore/Fingerprint/Status、认证的在线缩略图与原图加载器
├── data/remote/            旧 v1 DTO/API + 在线图库只读 DTO、分页、Range 调用
├── domain/                 本地模型/算法 + Online*/Restore* 模型、图集身份与进度
├── ui/online/              在线图集列表、媒体页、图片/视频预览、保存确认
└── ui/                     Compose 主题、五 Tab、图集/预览/任务/日志/设置
app/schemas/…/1.json         Room 版本 1 导出 schema
app/schemas/…/2.json         Room 版本 2 导出 schema（新增 restore_tasks/items）
app/src/test/…              14 个测试类、59 个 JVM 单元/协议/进度/恢复、游标、在线预览分页与保存日志映射测试
docs/                       截图、App 侧 API 约定、验证记录
```

### 本地持久化

- `fingerprint_cache`：媒体 ID + `DATE_MODIFIED` + 元数据大小 → SHA-256、实际读取字节数。任何键成员变化即重算。
- `media_status_cache`：服务器基址 + 图集 + 原名 + 实际大小 + SHA-256 → green/blue/unavailable/unknown、k/n、上次确认时间、缓存时间、冲突、mediaId、逐目录 targets JSON。
- `pending_operations` / `pending_items`：本地任务状态、目标服务器基址、幂等键、服务端操作 ID/状态/日志 ID、每项上传会话、chunkSize、服务器已确认字节、nextChunk、逐目录进度、可读错误。
- `restore_tasks` / `restore_items`：只属于本机的在线原文件保存任务；固定清单的期望名、类型、大小、SHA-256，实际接收字节、ETag、暂存条目、目标本地媒体 ID/URI、结果和可读错误。不存令牌或文件字节，不写上传表。终态行同时就是本机保存日志的数据来源，不另存重复日志表；日志页只映射成功/有疑惑/注意三类用户信息，不显示哈希或 URI。
- 用户日志、副本、校验权威记录都在后端；App 不把日志复制进 Room，不把删除日志当成删文件。
- 令牌只在 Keystore 加密后的 DataStore 中；Room 和诊断输出不含令牌或原始媒体字节。
- Room 当前版本为 2；`MIGRATION_1_2` 只新增两张本地恢复表，不修改或删除既有上传、状态缓存、指纹及设置。在线缩略图在 App cache 的 `online_thumbnails/<服务器基址哈希前缀>/`，完整原图不进入该缓存；正在保存的完整临时字节只在 `restore_staging/<taskId>/`，成功/取消/清除后清理。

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

- **正式签名安装包**：[dist/qingyun-gallery-1.9-release.apk](dist/qingyun-gallery-1.9-release.apk)。它由 `assembleRelease` 产物经 `zipalign` 与专用 release 密钥 `apksigner` 签名（v1/v2/v3），公钥证书见 [docs/release-signing-cert.pem](docs/release-signing-cert.pem)。正式包**不能覆盖安装旧 debug 验收包**；请先备份并卸载 debug 包，再安装正式包。私钥和口令不进入仓库，必须离线备份，后续正式版继续用同一密钥。
- 开发/验收用 debug 包：[dist/image-back-debug.apk](dist/image-back-debug.apk)（debug 签名，仅验收与开发；不要作为正式发布资产）。
- GitHub 版本发布：正式版运行 `.\gradlew.bat :app:assembleRelease` 后对 unsigned APK 做上述对齐/签名，把 `dist/qingyun-gallery-<version>-release.apk` 与匹配的 `docs/releases/v<version>-build<versionCode>.md` 提交到 `main`，再推送标签 `v<version>-build<versionCode>`（例如 `v1.9-build10`）。[`.github/workflows/release-apk.yml`](../../.github/workflows/release-apk.yml) 校验标签、`versionName/versionCode`、APK 存在及说明中的 SHA-256，用 GitHub Actions 的临时令牌创建 **标题为“轻云图库”** 的最新正式 Release，上传正式签名 APK，随后回读核对附件大小/SHA-256 并写入 `release-verified/<tag>` 回执标签。`v1.9-build10` 的发布说明见 [docs/releases/v1.9-build10.md](docs/releases/v1.9-build10.md)，历史发布说明见 [docs/releases/](docs/releases/)。
- APK SHA-256 与构建时间见[验证记录](docs/VERIFICATION.md)。
- 首次启动必须由用户在系统弹窗授予媒体权限；通知权限在首次确认备份时再申请。拒绝通知不阻止媒体权限和前台服务工作，只是系统不显示通知内容。
- 在“设置”填入已运行后端的局域网 IPv4/域名和端口、管理员生成的单客户端令牌，“验证并保存”。Android 17+ 首次会再弹出“本地网络”权限，要选择允许。当前仅支持局域网 HTTP；跨公网需在上线前部署 HTTPS，不能直接把本版明文通道暴露公网。

## 验证与边界

已执行：Gradle 单元/协议测试 27 个全通过、debug APK 构建、Android 37 模拟器上真实系统媒体库/权限/缩略图/视频播放/前台服务/3 分片上传/暂停/继续/日志删除/补齐状态/部分授权/离线标记验收。  
第四阶段再次执行 `testDebugUnitTest + assembleDebug + lintDebug`：BUILD SUCCESSFUL，27 测试通过、lint 0 errors / 11 warnings。修复 Android 17 本地网络权限后，重新构建的 APK 连接真实后端，实际完成 5 项（3 图 + 2 视频，含 9 MiB 三分片）上传、三目录校验与真实日志显示。详见[验证记录](docs/VERIFICATION.md)。

2026-12-20 图集合并/逐张校验增量：`testDebugUnitTest + assembleDebug + lintDebug` 再次 `BUILD SUCCESSFUL`，**6 个测试类、31 个 JVM 测试全部通过，lint 0 errors / 11 warnings**；debug 版本升为 `1.1 (2)`，新 APK 同时更新到 [dist/image-back-debug.apk](dist/image-back-debug.apk)。

2026-12-21 在线图库 App 与后端联调：`testDebugUnitTest + assembleDebug + lintDebug` 为 **BUILD SUCCESSFUL，12 个测试套件、52 个 JVM 测试全通过，lint 0 errors / 12 warnings**（均为既有依赖版本提示/ lint 工具检查提示，不涉及新增业务代码）；debug 版本最终为 **1.3 (4)**。与正式后端联调时发现 1.2 (3) 的整本保存把“首页已无下一页（nextCursor=null）”误判成游标未前进，已修复为仅拒绝“重复的非空游标”，新增 4 项游标测试并重新在 Android 37 模拟器验收。最终 APK 覆盖 [dist/image-back-debug.apk](dist/image-back-debug.apk)，大小 **25,296,898 字节**，SHA-256 **`A05AA9D18E08D5C807EB27E1B9AC223164254C16CD67D1D5CAD8C9A1BDE4C95A`**。真实正式后端实测单项保存、整本 3 项保存（2 项新保存、1 项已存在）、三份保存字节 SHA-256 一致、本地图集自动显示绿色 `2/2`；详见[验证记录第 11 节](docs/VERIFICATION.md)。最初 1.2 (3) 通过临时契约服务的记录仍保留在第 10 节。

后续在 **realme RMX3888（Android 16）真机**上覆盖安装同一最新 APK，通过 Wi-Fi 局域网连接真实后端：在 69 张图片的相册按数量处理最早的 50 张（50 图片/0 视频/103 MB），最终任务 50/50 已校验、日志成功 50、相册显示已备份 50/未备份 19；手机原始文件与后端正式副本 50/50 SHA-256 一致。详见[验证记录第 8 节](docs/VERIFICATION.md)及[后端真机记录](../backEnd/docs/REAL_DEVICE_VERIFICATION.md)。

2026-12-21 真机反馈增量（最终 **1.4 (5)**）：`testDebugUnitTest + assembleDebug + lintDebug` **BUILD SUCCESSFUL，13 个测试套件、56 个 JVM 测试全通过，lint 0 errors / 12 warnings**（既有依赖版本/lint 工具提示）。最终 APK 覆盖 [dist/image-back-debug.apk](dist/image-back-debug.apk)：**25,592,604 字节，SHA-256 `99C64E1CA6BD2931485D37599CB1363664E02C7B4CC125FCD61F993C02045A01`**。真机最终确认 comment/Camera HEIC 缩略图实际显示、原 31 个失败项缓存 31/31、在线页旧保存卡消失，已有 3 条 Camera 保存记录与服务器日志合并显示在“备份与保存日志”并带“保存到手机”标签。详见[验证记录第 12 节](docs/VERIFICATION.md)及[后端验证第 10 节](../backEnd/docs/VERIFICATION.md)。

2026-12-22 品牌与图标更新（**1.5 (6)**）：应用名改为“轻云图库”，图标使用用户提供的《轻云》照片并适配自适应图标、单色主题层和旧系统圆角/圆形图标；`testDebugUnitTest + assembleDebug + lintDebug` **BUILD SUCCESSFUL，13 个测试套件、56 个 JVM 测试全通过，lint 0 errors / 12 warnings**。最终 APK 覆盖 [dist/image-back-debug.apk](dist/image-back-debug.apk)：**25,363,286 字节，SHA-256 `AA50468AEC457636AF8105BBC95F7A725BCD78F65A8FD953A8F70C099A385887`**。Android 37 模拟器实际安装后 App info 显示新图标与应用名“轻云图库”，图集页标题同步；详见[验证记录第 13 节](docs/VERIFICATION.md)。

2026-12-22 UI 风格重构（**1.6 (7)**）：按用户提供的风格参考重绘全 App：晨空渐变背景、月起手式刷新、书法字体、首页精选大卡、云白圆角卡片与新底部导航；详见 [UI 风格说明](docs/UI_STYLE.md)。`testDebugUnitTest + assembleDebug + lintDebug` **BUILD SUCCESSFUL，13 个测试套件、56 个 JVM 测试全通过，lint 0 errors / 12 warnings**。最终 APK 覆盖 [dist/image-back-debug.apk](dist/image-back-debug.apk)：**29,215,873 字节，SHA-256 `4196C34D79DE8D881BCAAED9087EDDDAEB79AF9F88E69BC0321CF492B1099780`**。Android 37 模拟器已逐页检查浅色/深色界面、在线图集与日志实数据；详见[验证记录第 14 节](docs/VERIFICATION.md)。

2026-12-23 界面逐条精简与在线图片手势（**1.9 (10) 正式版**）：按用户反馈删除在线图库、图集、任务、执行日志、设置与旧文件补齐的冗余说明和重复数量角标；在线图片点按隐藏/再点恢复上下信息与保存区，纯图状态可左右切图，保存按钮跟随当前图片。`testDebugUnitTest + assembleDebug + lintDebug` **BUILD SUCCESSFUL，14 个测试套件、59 个 JVM 测试全部通过，lint 0 errors / 12 warnings**；后端 `npm.cmd run verify` **13 个测试文件、46 项全部通过**。界面验收使用 1.9 (10) debug 包在 Android 37 模拟器清空数据后连接隔离 Node 验收服务，实际通过点按仅图、左/右滑动换图、恢复第 2 张信息、保存当前图片确认，以及非空日志/补齐异常场景；详见[验证记录第 19 节](docs/VERIFICATION.md)。正式版另行执行 `assembleRelease`（R8/资源优化）、`zipalign` 与专用 release 密钥 `apksigner` 签名，[dist/qingyun-gallery-1.9-release.apk](dist/qingyun-gallery-1.9-release.apk) 为 **8,928,420 字节，SHA-256 `D5D7E2AC861B1702C1450CB9927949D5B1878801A10B0ACEC55201F35D57014F`**，APK v1/v2/v3 验证通过；Android 37 模拟器卸载 debug 包后全新安装正式包并成功启动到“轻云图库”首页。后端本轮未改；未在真机重装正式包。

尚未执行/不在本阶段：

- **真实后端**已在 `../backEnd` 实现；第三阶段截图/暂停等验收所用临时桩不在仓库。第四阶段真实后端联调已完成 App 数量选择 5 项上传、3 目录全部 3/3 校验、真实日志与 Android 17 权限修复，但其他手机端性能/故障场景仍沿用下方边界。
- **在线图库**：App 与正式后端的主链路已在 Android 37 模拟器通过（目录、真实 JPEG/WebP 与 H.264 缩略图、原图预览、视频及 seek 的 206 Range、单项/整本保存、MediaStore 与 SHA-256 核对、恢复后重新确认绿色）；1.4 (5) 又在 realme Android 16 真机上验证 29 张 comment HEIC（伪 `.png`）+ 2 张 Camera HEIC 的真实缩略图、在线页不再显示已完成保存卡、旧保存任务并入日志页。真机未重新保存/取消/重试或逐项抽检全部生产媒体；Android 6–9 旧式保存发布、其他厂商 MediaStore 差异、UI 级故障注入（取消、强杀恢复、磁盘不足、同名异内容冲突）、慢网/大视频播放及大量媒体性能仍未实测，不把已验收项写成全部 AC 或全机型通过。
- **真机与厂商后台策略**：未在实体 Android 13/14/15 设备上验证分类权限全流程、锁屏长时间上传、Android 15 的 `dataSync` 6 小时时限回调、厂商省电回收、视频解码兼容性与万项相册真实性能。模拟器只验证了代码路径和短时行为。
- 第三阶段只在模拟器用一个 9 MiB 样例视频做 3 分片（4+4+1 MiB）暂停/恢复与 SHA-256 一致性；第四阶段真实后端用同尺寸 9 MiB 视频由真实 App 上传为 3 片成功、三目录逐字节一致，但该轮没有重新做暂停/弱网注入。更大视频、长时间断网/弱网和真实大相册未做性能测量。
- 未实现 `Navigation Compose` 依赖；单 Activity 用 Compose 状态切五个一级区域、图集/在线图集详情与预览，返回键/进程重建行为已实现。
- 未使用 `Paging 3`：MediaStore 元数据在 IO 线程一次查询并按图集分组，Compose 网格仅懒组合可见项；在线目录只按服务端游标懒加载。本地指纹在同步/确认或打开图集发现缺失/变化时按需计算，不阻塞首帧。万项相册真实测量仍需补做。
- 已配置独立 release 签名密钥并完成 1.9 (10) 正式签名；该密钥由项目方本地保管且未进入仓库，遗失后无法为已安装正式版提供同签名升级。尚未上架应用商店、未做端到端 TLS/证书校验；当前按设计限于局域网 HTTP。
- 后台补齐只按服务器返回状态显示与轮询，App 不在后台常驻等待补齐；补齐调度是后端职责。

## App 侧接口约定与联调

[docs/API_CONTRACT.md](docs/API_CONTRACT.md) 是当前 App 与后端共同实现的请求/响应形状、字段含义、状态机、幂等/重试与错误码约定。第 1–8 节是既有 v1；第 10 节是**双端已实现并完成 Android 37 模拟器真实后端联调**的在线只读/原文件契约。保存到手机及其日志仍是 App 本机行为，服务器日志 DTO 与删除接口不变。如双方调整字段，应同步修改本文件、App 客户端测试与后端测试。
