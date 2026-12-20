# 第三阶段手机端编码 · 验证记录

日期：2026-12-19（Asia/Shanghai）  
工程：`C:\Apps\DeepSeek\workspace\image_back\phoneApp`  
范围：第三阶段仅 App；当时后端未实现、`backEnd` 保持为空。第四阶段真实后端已实现并完成真实模拟器联调，更新、权限修复与最新 APK 见文末第 7 节。

## 1. 自动测试与构建

执行：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain
```

结果：**BUILD SUCCESSFUL**。2026-12-20 最新增量为 **6 个测试类、31 个 JVM 测试全部通过、0 failure / 0 error / 0 skipped**；第三阶段初次构建为 27 个，新增图集合并/逐张校验的 4 个纯逻辑测试详见本文末第 9 节。debug APK 生成成功。

同时执行 `.\gradlew.bat :app:lintDebug --console=plain`：**lintDebug 通过，0 errors / 11 warnings**（剩余为版本可更新、Compose 参数顺序、生命周期自定义 lint 自身不兼容、依赖图标弃用等非阻断提示；VideoPreview/Media3 的 UnstableApi opt-in 等 6 个错误已修复）。最终包安装后再次启动、打开 Camera 图集验证无 FATAL EXCEPTION，服务器状态同步正常。

| 测试类 | 数量 | 覆盖重点 |
|---|---:|---|
| `SelectionPlannerTest` | 8 | 只选当前图集且服务器确认的蓝色；部分成功仍蓝且被计入；视频各计 1；DATE_ADDED 升序、同时间 _ID tie-break、缺值回退修改时间；n>U 取全部、U=0 空计划、n≤0 拒绝；浏览排序；图集分组计数 |
| `ServerAddressTest` | 7 | IPv4/域名/端口规范化；拒绝 HTTPS、localhost/127、路径/查询/用户信息/非法主机/非法端口；存储地址往返；Unicode 图集名路由编码 |
| `ApiClientTest`（MockWebServer） | 10 | `/health` 不带令牌；Bearer；状态项与 targets；标准错误包；可重试分类；非法响应；创建操作的幂等键/JSON 快照；PUT 原始字节、X-Chunk-SHA256、octet 类型；日志 cursor 与 batch-delete 数组；backfill PUT UTC ms；complete POST |
| `PauseRequestTest` | 2 | 回归：两个值相同但引用不同的字符串 id 必须能清除停止请求，避免“继续后被旧停止请求立即再暂停”；另一操作 id 不清除当前请求 |
| `OperationProgressTest` | 2 | 上传/结束/校验/校验中/可重试计数：前一张 DONE、下一张 REPLICATING、其余等待时 1→2 项已上传、1 项已结束/已校验、1 项校验中；DOUBTFUL/NOOP 计入已结束，只有 DONE 计入已校验，冲突不纳入重试 |
| `UploadPipelineTest` | 2 | 严格每张流水线：第 1 张本地 COMPLETED 且服务器仍 WAITING/REPLICATING 时必须先等它，不能选择第 2 张上传；第 1 张 DONE 后才选第 2；失败不阻塞后续，全部终态返回 None |

`grep`/测试报告复核的关键点为真实字节而不是 mock 成功：

- 分片测试断言 MockWebServer 收到的 `readByteArray()` 与输入字节完全相等，且摘要/序号/长度由验收桩再次计算；
- 模拟器验收桩按 App 声明的整文件 SHA-256 校验所有分片拼接后的字节，9 MiB 视频分三片（4+4+1 MiB）通过；截断/摘要不符会返回失败，不创建正式副本。

## 2. 模拟器环境

- AVD：`phoneApp_API_37`，Android 37（API 37），1080×2400、density 对应手机布局；无窗口运行，adb 实际截图/操作。
- APK：debug，`app/build/outputs/apk/debug/app-debug.apk`。
- 验收后端：**仅用于本机验证的临时 Python 验收桩**，位于系统临时目录，不在仓库；它不是项目后端，不交付，也不代表 `backEnd` 已实现。验收桩对：整文件摘要、分片长度/序号、认证、幂等重放、状态与日志生成做了最小模拟；分片响应人为放慢 1.1 秒，仅为了能截图/验证暂停。
- 测试媒体放在模拟器系统媒体库：Camera 3 张图片 + 1 个 2.7 MiB 真实短视频 + 后加 1 个 9 MiB 分片用样例视频；Screenshots 2 张 PNG；中文图集“旅行相册”1 张 JPG。均为媒体库真实行与真实字节。

## 3. 模拟器验收结果

| 场景 | 结果 / 观察 |
|---|---|
| 首次启动、拒绝未授权 | 未授权时显示权限引导，不显示图集或虚假颜色；不自动扫描上传 |
| 允许全部媒体权限 | 系统弹窗后读到真实 MediaStore 图集/封面/混合网格；Camera 4（3 图 + 1 视频）、Screenshots 2、旅行相册 1；中文/特殊文件名显示正常；截图见 [01](screenshots/01-albums-connected.png) |
| Android 14+ 部分授权 | 通过系统 `pm` 仅给 `READ_MEDIA_VISUAL_USER_SELECTED`：显示“仅显示你允许访问的照片和视频”，0 个可见项目时显示部分授权空态；未授权项不显示为蓝/绿；截图 [17](screenshots/17-partial-photo-permission.png) |
| 两色与 k/n | 服务器确认后：Camera 4 项 = 2 绿（含视频 3/3）+ 2 蓝（0/3、部分 2/3）；边框、短文字、k/n、类型/DATE 标识同时存在；中性未同步项保持灰；见 [02](screenshots/02-camera-statuses.png) |
| 缩略图/视频播放/详情 | 真实视频帧由 Coil VideoFrameDecoder 显示；ExoPlayer 在详情页播放 5 秒样例；显示原名、图集、类型、格式、大小、时长、创建/拍摄时间；逐目录别名和状态来自状态接口 targets；见 [03](screenshots/03-image-preview.png)、[04](screenshots/04-video-preview.png) |
| 逐项手动选择 | “选择”进入，再点逐项勾选；不遮盖绿色/蓝色外框，显示已选数量、总大小；见 [06](screenshots/06-manual-selection.png) |
| 手动确认 | 确认弹窗展示类型/大小/不改原名/不改字节；见 [07](screenshots/07-manual-confirm.png) |
| 按数量 n（N-07） | Camera 蓝色候选 U=2（`IMG_20261201_090600.jpg` 部分 2/3、`IMG_20261202_101500.jpg` 0/3）。输入 n=5 → 提示大于 U，实际清单仅这 2 项、2 图片/0 视频、166 KB；按 DATE_ADDED 取完，无跨图集；部分成功项只补缺失目录（验收桩返回 reuse，不上传）；确认前未建任务；截图 [05](screenshots/05-quantity-preview.png) |
| 小图片实际上传 | 确认后 App 创建任务、FGS 启动、上传一次 `IMG_20261202_101500.jpg` 103 KB；验收桩重算 SHA-256 与声明一致；部分项 reuse 校验/补齐完成后，两者服务器确认 3/3 → 任务 COMPLETED、日志 successCount=2（全绿才计数）|
| 9 MiB 视频多分片、协作暂停 | App 读取真实 9,437,184 字节视频（追加到样例 MP4 后仍由 MediaStore/播放器识别）。确认后三次 PUT（4 MiB + 4 MiB + 1 MiB）；在已确认 4 MB 时点“停止上传”，当前片完成后状态变 `PAUSED_USER`，FGS/通知退出，不把未完成计绿；截图 [09](screenshots/09-task-paused.png) |
| 继续与断点 | 点“继续”后再次 GET 会话，从服务器确认的 nextChunk 恢复；UI 实测“正在上传…上传中 44%/已确认 4 MB”，再升至 8 MB/9 MB；验收桩拼接三片 SHA-256 与声明相同；最终 `已完成`、逐项 `已校验 3/3`、三目录均“已校验”、服务进程结束；截图 [10](screenshots/10-task-resumed-uploading.png)、[11](screenshots/11-task-completed.png) |
| 持续前台服务 | `dumpsys activity services` 实测：`isForeground=true foregroundId=4201 types=0x00000001`（dataSync）、`startRequested=true`；`dumpsys notification` 有 ongoing/ONLY_ALERT_ONCE/SILENT 通知、channel `backup_upload`、标题“正在备份 · Camera”、动作 1 个；见验证日志摘录 |
| 系统回收/进程重建路径 | 调试期间修复服务 idle watcher 后，force-stop 再启动 App，观察 `onAppForeground` 将服务被杀留下的活跃任务转系统暂停并自动重新启动 FGS；服务器日志显示重新 GET 会话 → 传剩余片 → complete。最终包中手动暂停状态经 force-stop 后保持 PAUSED_USER 不自动恢复（符合规则），手动“继续”验证通过。**未做真机 Android 15 六小时超时回调；`onTimeout` 仅静态实现。** |
| 网络瞬时失败 / 离线缓存 | 重启验收桩后的一次状态查询瞬时失败：UI 显示“显示上次确认”和错误，原颜色来自缓存且新 9 MiB 视频保持“未同步”灰色；点击“同步状态”成功后转为服务器结果并清除缓存标记。未把缓存/缓存缺失漂成绿色或蓝色 |
| 重入、切页、设置变更 | 任务页/图集/日志/设置切换正常；设置保存后无需重启 App，MediaVM 的 settingsRevision 重新加载缓存并同步；恢复前后 Room/DataStore 持久化保持 |
| 旧文件补齐 | 初始为 COMPLETED + 已失效时间。打开开关时因时间失效自动弹年月日选择器（日期 2026-12-18、小时 00–23；本地时区），选 15:00 保存 → 状态“进行中”；约 4 秒后验收桩到点完成，界面变“已完成（已失效）”、开关关闭、时间带（已失效）、最近结果更新 success=2 与提示；截图 [12](screenshots/12-backfill-running.png)、[13](screenshots/13-backfill-completed-invalidated.png) |
| 永久日志 | 任务完成后日志页出现含成功数 2、有疑惑无、注意提示的记录；旧日志永久保留列表；30 条/页、cursor 加载更多后有“已显示全部日志 · 永久保留，不会自动清理”；见 [14](screenshots/14-logs.png) |
| 单条删除 | 垃圾桶 → 确认弹窗明确“仅删除日志记录，不删除任何备份文件，不改变绿蓝状态、副本记录或已校验结果”；确认后日志消失并提示；服务器收到 DELETE；随后回 Camera，所有媒体仍维持原来的绿色，不触发重传 |
| 批量删除 | 选择模式勾选 2 条 → 底部“已删除 2 条…”；确认弹窗明确“其他未选日志不受影响”；App 发 `POST /logs/batch-delete`，服务器返回 removed，列表移除两条、未选日志保留；见 [15](screenshots/15-logs-multiselect.png)、[16](screenshots/16-log-batch-delete-confirm.png) |
| 服务器连接与令牌安全 | `/health` + 带令牌轻量接口验证成功才保存；错误地址不可达、健康/认证错误分开映射；保存后 UI 清空输入并以占位表示“已加密保存”。从模拟器抽取 DataStore 文件：138 字节，含 server_base_url + encrypted_access_token，**ASCII 搜索验收测试用的临时令牌明文为 false，无明文令牌**；Room 无令牌列。服务器验收桩全程未收到除 Authorization 头外的令牌记录请求体 |
| App 构建/启动 | 最终 APK 成功安装于 API37；冷启动图集列表正常；`adb logcat` 检查无 FATAL EXCEPTION；首次冷启动该 AVD 约 3.7 秒（模拟器软件渲染，非性能承诺） |

## 4. 联调中发现并已修复的典型问题

这些是自动化单测之外、真实模拟器验收抓到的，已回到代码修复：

1. `ApiClient` 受保护路径漏拼 `baseUrl`（MockWebServer 单测抓到；修复后全部协议测试通过）。
2. Android 9+ 默认禁止明文 HTTP → 局域网后端不可达；在 Manifest 对应用显式允许 cleartext（与设计“当前局域网 HTTP”一致；公网需 TLS 另行处理）。
3. `ApiClient.execute` 读取非小响应体时在 Main dispatcher 续体触发 `NetworkOnMainThreadException`；将等待+读体放到 `Dispatchers.IO`（日志页恢复正常）。
4. FGS idle watcher 在 `engine.start()` 之前订阅 `running.first { !it }`，初始 false 立即命中导致服务启动后立刻 stopSelf、引擎把任务记为系统暂停；改为同步 `start()` 后再订阅退出（并实测服务为 dataSync）。
5. 协作暂停后“继续”又被旧停止请求立即暂停：`AtomicReference.compareAndSet(localId,null)` 用对象身份比较，Room/Activity 传来的值相等但不同引用的 String 清除失败；改为值比较的 `PauseRequest`，新增回归单测并在模拟器连续“暂停→继续→完成”通过。
6. Composable 全屏预览未消费系统栏 Insets 导致关闭按钮与状态栏重叠；已加 `safeDrawing` Insets（见最终预览截图）。
7. 视频卡片底部状态 pill 与时长 badge 在小 tile 重叠；将时长移到右上并保留状态 k/n，外框不遮挡。
8. 首次打开尚无指纹的图集时错误提示不当；改为中性“有 N 项状态尚未确认 / 同步状态”，不再提示“同步未完成”错误。

## 5. 未验证 / 风险边界

- **真实后端（第三阶段时）**：当时未实现、未联调；验收桩不等同后端。第四阶段已在 `../backEnd` 实现并按 [API_CONTRACT.md](API_CONTRACT.md) 完成真实模拟器联调；真实后端自己的自动化、真实文件系统/故障/补齐/复核测试见 `../backEnd/docs/VERIFICATION.md`，不能由 App 验收替代。
- **实体设备/厂商**：未测 Android 13/14 真机运行时权限反复撤销/系统部分照片选择器 UI、锁屏长时传输、厂商杀后台、Android 15 六小时 `dataSync` timeout、强省电、真机各种 HEIC/HEVC/杜比视频解码。模拟器只证明相关代码路径可用。
- **规模/性能**：未测约 10,000 项大相册的首屏、滚动帧率、全量指纹耗时；元数据一次 MediaStore 查询后按需指纹，网格懒组合，但没有做真实性能测量。未采用 Paging 3（见 README 取舍）。
- **超大文件/弱网**：第三阶段桩上实测最大 9 MiB 三分片；第四阶段真实后端上同一 9 MiB 视频经真实 App 上传三片并三目录校验一致。超长断网、分片响应超时重试、服务端慢磁盘/崩溃注入仍需真机故障注入验收；后端崩溃对账由后端自动化覆盖。App 有退避/重试/断点单测与代码路径，但不是全场景压力证明。
- **锁屏/后台通知 UI**：FGS 已实际运行、类型 dataSync 和 ongoing 通知已验证；未在实体锁屏停留观察通知与长时间 CPU/省电策略。
- **日志部分失败/有疑惑样式**：验收桩初始提供了有疑惑样例的日志显示；App 对 DOUBTFUL/targets/hint 的渲染有实现。第四阶段真实后端的三目标部分失败→日志成功数为 0/有疑惑原名→修复后只补 C 的流程由后端自动测试与真实文件系统验证，Android 模拟器连接真实后端只走通了全成功日志（5 项、成功 5、有疑惑无）；未在真实 App 上重做 C 目录离线注入。
- 未进行 release 混淆包构建签名/上架；交付为 debug 验收入口。

## 6. 交付物

- 可安装调试包：[dist/image-back-debug.apk](../dist/image-back-debug.apk)
  - 大小：25,719,965 字节
  - SHA-256：`5AEE72A9A81C001D8906134D4C8D4343C2A9735A975D6DF19EFA6D4A11EB1CE8`
  - 构建时间：2026-12-19 21:03:45（本机时间），debug 签名，仅验收使用
- App 侧联调约定：[API_CONTRACT.md](API_CONTRACT.md)
- 说明与截图：[README.md](../README.md)、[screenshots](screenshots)
- 源码：`app/src/main/java/com/example/image_back/`；测试：`app/src/test/java/com/example/image_back/`；Room schema：`app/schemas/`

## 7. 第四阶段：真实后端联调更新（2026-12-19）

### 7.1 客户端修复：Android 17 本地网络权限

真实后端启动于 Windows、监听 `0.0.0.0:8799`，Android 37 模拟器最初配置 `10.0.2.2:8799` 点“测试连接”后约 8 秒报 `地址不可达：连接服务器超时`。排查结果：

- 宿主机 `/health` 正常、`PORT 8799 LISTEN 0.0.0.0`；从模拟器 shell 用真实 HTTP/1.1 请求 `10.0.2.2:8799/health` 返回 200，TCP 路由正常。
- API 37（Android 17）存在新的 dangerous 运行时权限 `android.permission.ACCESS_LOCAL_NETWORK`；旧 Manifest 未声明，App ops 为 `ACCESS_LOCAL_NETWORK: ignore`，App 的 OkHttp 请求未到达 Fastify（trace 无请求）。
- 修复：`AndroidManifest.xml` 增加 `ACCESS_LOCAL_NETWORK`；`BackupApp.kt` 在用户点“测试连接/验证并保存”时若 API≥37 且权限未授予，则通过 `ActivityResultContracts.RequestPermission()` 请求，授权后自动续接刚才的动作；拒绝时给出可读提示。`SettingsScreen.kt` 在 API≥37 的服务器连接提示区说明原因及重新授权方法。
- 实测：`pm revoke` 后重新启动 App，在设置点“测试连接”确实弹出系统权限对话框（截图 `../backEnd/docs/screenshots/android37-local-network-permission.png`）；点 Allow 后 pending 测试自动继续并在约 2 秒内显示 `连接成功，令牌有效 · 服务版本 1.0.0`。`dumpsys package` 为 `USER_SET` granted，appops allow。Android 13/14/15 等旧系统没有此权限，走原分支。

### 7.2 重新构建与测试

执行：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain
```

结果：**BUILD SUCCESSFUL**；Gradle 汇总 4 个测试套件、**27 tests / 27 passed，0 failures / 0 errors / 0 skipped**；`lintDebug` **0 errors / 11 warnings**（同上，非阻断）。新的 debug APK 已复制覆盖 `dist/image-back-debug.apk`，大小 25,719,965 字节，SHA-256 见第 6 节/下表；已在 API 37 模拟器重新安装、清数据并验证。

### 7.3 真实后端 + 真实 App 的验收结果

真实后端代码/接口/自动化/真实 TCP API 的完整记录见 [backEnd/docs/VERIFICATION.md](../../backEnd/docs/VERIFICATION.md)。App 侧实际观察：

| 场景 | 真实后端联调结果 |
|---|---|
| 管理员配置 | 真实后端首次设置控制台口令后启动；Chrome 实际操作管理页：设置管理员、添加 3 个真实服务器目录、修改监听设置并保存（重启生效）、轮换客户端令牌（仅显示一次）、旧令牌失效。历史管理页截图在被选文档目录中 |
| App 连接 | 清数据后授予媒体权限；填入 `10.0.2.2:8799` 和一次性客户端令牌，先测试成功再验证保存；UI 显示 `已保存 http://10.0.2.2:8799` / `令牌已加密保存`，服务器 trace 收到 `GET /health` 与 `GET /api/v1/settings/backfill` 200 |
| 状态同步 | 打开 Camera 的“同步状态”触发真实 `POST /api/v1/media/status` 200；5 个未上传到新后端的本地项由中性占位变为蓝色“未备份”，显示 `上次确认 2026-12-19 21:06`；其他图集不上传 |
| 按数量确认 | 输入 n=10，提示大于未备份数 5 → 确认清单为 3 图片 + 2 视频，共 5 项、11.9 MB；包含 2,848,208 B 和 9,437,184 B 两段真实视频，确认前服务器无本次操作 |
| 真实上传/落盘/复核 | 点“开始备份 5 项”后 App 发真实分片、complete；数据库 `upload_sessions` 显示 3 张图各 1 片、2.7 MB 视频 1 片、9 MiB 视频 **3 片**（4,194,304 + 4,194,304 + 1,048,576 = 9,437,184），7 个会话全部 COMPLETED；1 个 by_count 操作 success=5，3 个目标 × 5 媒体=15 个新副本全部 VERIFIED（加上前面 API 实测 2 媒体共 21 个，attempts 全为 1） |
| App 任务结果 | 任务页显示 Camera `已完成`、`5 项全部 / 5 项已结束 / 5 项已校验`；每项 `已校验 3/3`，归档盘 A/相册盘 B/离线盘 C 均为已校验；截图 `../backEnd/docs/screenshots/android37-real-backend-task.png` |
| 绿态刷新与日志 | 返回 Camera：`全部 5 / 未备份 0 / 已备份 5`，5 张缩略图绿色边框并显示 `已备份 3/3`、上次确认时间；截图 `android37-real-backend-green.png`。日志页从真实后端加载两条：本次 `按数量 10 发起，本次实际处理 5 项 / 成功 5 / 有疑惑无`，以及 API 脚本的 `成功 2 / 有疑惑无`；底部“已显示全部日志 · 永久保留，不会自动清理”；截图 `android37-real-backend-logs.png` |
| 原始字节一致性 | 从模拟器实际媒体路径拉出 3 JPG + 2 MP4，与后端 3 个目标目录中对应正式文件逐一比较文件名、字节数、SHA-256：**15/15 全部相同**。9,437,184 B 的视频原文件摘要 `3DBBAE237D8FF65191ECA1E22D3CB56281E368D3A6E4E06EF00D5C7A2721EFBF` 三个后端副本一致；未压缩/转码/改名 |
| App 重启持久化 | 撤销权限导致进程被系统杀掉后重新开启，已保存服务器地址/加密令牌、日志页两条永久日志仍从真实后端读取正常；重新授权后继续可用 |
| 管理页真实数据/删除 | Chrome 真实登录：总览显示 3 启用目录、21 已校验副本、0 待处理/失败、0 进行中任务、3 条日志（含验证用 noop）、0 活跃上传；日志页渲染三类字段；删除验证用 noop 日志确认弹窗后列表 3→2，toast 明确“只删日志”，后端验证操作仍 COMPLETED、`log_generated_at` 保留、media/replicas/文件不变。相关截图 `admin-07-overview-live.png`、`admin-09-logs-live.png`、`admin-10-logs-after-delete.png` |

### 7.4 仍未验证的边界（第四阶段更新）

- 这台 realme Android 16 真机在阶段切换时已断开，未重新把它接到真实后端做联调；Android 17 权限修复是模拟器上真实系统弹窗/授权/续接动作验证。Android 16 真机没有 `ACCESS_LOCAL_NETWORK` 权限行为，仍按旧路径。
- App 对真实后端完成了全成功三目录上传、状态同步、日志读取/删除隔离、进程重启后读取；真实后端自动测试/真实文件系统已经覆盖部分目录失败/手动重试/复核撤销/补齐自动失效/崩溃对账，但未在模拟器 UI 上逐项重放这些故障。第三阶段用临时桩做过暂停/继续、离线等 UI 验证，该桩不在仓库。
- 没有 release 签名/正式分发；交付仍是 debug APK。其它性能、万项相册、真机厂商后台/6 小时时限与跨公网 TLS 边界同第 5 节，仍未验证。

## 8. 真机联调：realme RMX3888，Android 16，50 张照片（2026-12-19）

第四阶段真实后端的补充真机验收，详细记录见 [backEnd/docs/REAL_DEVICE_VERIFICATION.md](../../backEnd/docs/REAL_DEVICE_VERIFICATION.md)。

- 最新 APK 覆盖安装成功（25,719,965 B，SHA-256 `5AEE72A9A81C001D8906134D4C8D4343C2A9735A975D6DF19EFA6D4A11EB1CE8`），保留真机系统 MediaStore。授予全部媒体权限；首次启动备份时允许通知权限。
- 真机通过 Wi-Fi 局域网访问宿主 Windows 的 `:8787`，不是 ADB reverse/模拟器。配置中遇到 realme 输入法把连字符全角化/漏字符的问题，最终用输入友好的 40 字符客户端令牌并在 UI 明文态逐字核对；输入时临时切 Sogou IME，完成后已恢复原 WeType。
- 选择一个 69 张图片的相册：同步后 69 项未备份蓝色；按数量输入 `n=50`，确认清单显示最早 50 项、50 图片/0 视频、103 MB；开始后后台显示正在上传，最终任务页 `已完成`，`50 项全部 / 已结束 50 / 已校验 50`，可见项 `已校验 1/1`、目标 `备份1 · 已校验`；日志页成功数 50、有疑惑无、提示“按数量 50 发起，本次实际处理 50 项”。
- 返回相册看到 `全部 69 / 未备份 19 / 已备份 50`；“已备份 50”筛选下卡片为绿色边框+已备份 1/1。后端重启后手机刷新仍保持 50 已备份/19 未备份，无崩溃、无 FATAL EXCEPTION，任务完成后前台服务退出。
- 服务端：一个 by_count 操作 COMPLETED；50 个上传会话 COMPLETED、63 个分片（37 个单片 +13 个两片；13 个文件大于 4 MiB）；总字节 107,644,341，50 个媒体/50 个副本全部 VERIFIED、attempts=1、failed=0；永久日志 success=50。[后端记录](../../backEnd/docs/REAL_DEVICE_VERIFICATION.md)含手机设备侧 `sha256sum` 与后端 DB/正式文件 50/50 一致的证据。
- 真机联调额外发现并修复后端 Worker 直接终态时 staging 未立即清理的问题（手机原文件/正式副本均无损），后端回归测试仍 25 个全通过。真机本轮只覆盖一个启用目标的全成功批次，多目标部分失败/暂停恢复/补齐/复核等由后端自动化及前序设备验收覆盖，未在真机重复。

## 9. 2026-12-20 增量：逐张上传校验、实时任务计数与图集合并

- App 版本升为 `1.1 (2)`；执行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`：**BUILD SUCCESSFUL，6 个测试类、31 个 JVM 测试全通过，lint 0 errors / 11 warnings**。
- 新 APK 25,001,866 B，SHA-256 `5392D4A53BB6F07DC304C82B5A0EA5BFDA8479915FBA428275FEBCCFFA8659D3`，已更新至 `dist/image-back-debug.apk`，与 `app/build/outputs/apk/debug/app-debug.apk` 哈希一致。
- 引擎改为严格 upload-one/verify-one：每张 `complete` 成功后立刻取服务器快照并约 300 ms 轮询该项，只有该项 `DONE/DOUBTFUL` 才选下一张；恢复时本地 `COMPLETED` 但服务器未终态的项同样先补等。没有待上传项时约每 500 ms 轮询整体终态。
- 任务页实时计数纯逻辑 `operationProgress`：已上传（本次已接收字节的 upload 项）、已结束（`DONE/DOUBTFUL/NOOP`）、已校验（`DONE` 且非 noop）、校验中（已上传但未结束）、有疑惑（可重试 `DOUBTFUL`）；任务状态标签在已上传等待回执时显示“校验中”，每项明细显示服务器写入 k/n。通知使用同一计数。
- `OperationProgressTest` 2 项验证 1→2 已上传、1 已结束/已校验、1 校验中及失败/NOOP/冲突计数口径；`UploadPipelineTest` 2 项验证陈旧快照下不能越级上传下一张、第一张 DONE 后才选下一张、失败不阻塞后续。
- App 侧已适配服务器返回的规范图集名（本地任务标题保留来源拼写），状态缓存仍按原图集别名；服务器迁移和真实库演练结果见 [后端验证记录第8节](../../backEnd/docs/VERIFICATION.md)。
- 本次升级安装时 `adb devices` 列表为空（手机未连接），因此 v1.1 尚未写入手机；已保留原安装数据不受影响，待设备重新连接后可执行 `adb install -r dist\image-back-debug.apk` 覆盖安装。本轮没有在真机重跑完整逐张上传，真机行为验证以自动化/真实后端隔离测试为准，不能把旧 v1.0 的真机记录当作本次结果。
