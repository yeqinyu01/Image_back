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

## 10. 2026-12-21 在线图库 App 端首轮编码（当轮使用临时契约服务）

> 本节保留 1.2 (3) 的最初 App 端验收历史，当轮正式后端尚无 `/api/v1/library`。后续正式后端已实现，最终 App 1.3 (4) 已在真实正式后端上重新联调，并修复了本节未覆盖的“单页整本保存 nextCursor=null 误判”缺陷；最终结果和修复见第 11 节。本节任何“成功”都不能替代第 11 节或实体手机/全部 AC 的结论。

### 10.1 范围、构建与测试

- 本轮按 IB-REQ-001 v1.1 / IB-TD-001 v0.2 编码 **Android App 端**：五个一级 Tab、在线图集/媒体页、认证缩略图与图片/视频预览、单项和整本原集保存、Room v2 本地恢复任务、系统图集发布器、保存 FGS/通知、容量预检与缓存隔离。
- 版本升为 **versionCode 3 / versionName 1.2**；新增依赖 `coil-network-okhttp 3.3.0`、`media3-datasource-okhttp 1.8.0`（与既有 Coil/Media3 版本组一致）。Manifest 新增仅 API≤28 需要的 `WRITE_EXTERNAL_STORAGE` 和独立 `RestoreForegroundService`；原上传服务不变。
- 执行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`：**BUILD SUCCESSFUL**；**11 个测试套件、48 个 JVM tests / 48 passed，0 failures / 0 skipped**；`lintDebug` **0 errors / 12 warnings**（为既有依赖更新提示等非阻断项，新增代码的 API24 兼容错误已修复）。
- 新 debug APK：`dist/image-back-debug.apk`，与 `app/build/outputs/apk/debug/app-debug.apk` 完全相同；**25,539,131 字节，SHA-256 `7EB52539BC8FE50AE1270427B9030EC3A8F75AD6E66C3362FBCD0E5A0C2470AF`**，构建时间 2026-12-21 21:06:27（本机时间）。
- 新测试：`OnlineLibraryApiTest` 6、`AlbumIdentityTest` 2、`RestoreResponsePolicyTest` 5、`RestoreProgressTest` 2、`RestoreSpaceTest` 2，共新增 17 项；其余为原有上传、状态、选择与协议测试，全部保留并通过。Room schema 新增 `app/schemas/.../2.json`。

### 10.2 模拟器验证环境

- 设备：Android 37 测试 AVD `phoneApp_API_37`（x86_64，无窗口），通过 ADB 安装。安装 v1.2(3) 后包版本正常，原 v1.1 数据保留；首次进入在线图库弹出并实际授予 Android 17 本地网络权限。
- 正式后端当前没有 `/api/v1/library`，宿主机也无可用的正式后端进程。为验证 App 界面/下载/发布链，临时启动了一个**不提交仓库、只在本机验收期间使用**的 Node HTTP 契约服务（`/health`、已有 `/api/v1/settings/backfill`、`/api/v1/media/status` 及第 10 节在线接口）。该服务接受 App 已保存的任意非空 Bearer，只记录 `authPresent`、路径与 Range 头，不记录令牌值。它用模拟器上本来就有的合成测试媒体导出的 3 个文件（2 JPG + 1 MP4，重命名为 `online_smoke_*`）作为测试夹具，返回一个规范图集“验收相册”的分页目录（2→1 项第二页）；不来自正式后端或用户私人图库，也不属于项目交付物。
- 因此以下均为 **App + 临时契约服务在模拟器上的实际交互结果**，证明 App 端功能路径和界面可用；**不是正式后端通过，不是真机/全机型验证**。临时服务、测试夹具、模拟器数据均不提交 Git。

### 10.3 实际交互结果

| 场景 | 实际观察 |
|---|---|
| 升级安装与首屏 | `adb install -r` 新 APK 成功，`dumpsys package` 为 versionCode=3/versionName=1.2。启动无 FATAL EXCEPTION。本地图集保留原有 Camera/Screenshots/旅行相册及上传数据，底部显示五个文字 Tab，在线图标与任务图标区分。 |
| 未配置 / 无网络 / 不兼容 | 未保存服务器的干净状态显示“先连接你的服务器 → 去设置”；正式接口未启动/不可达时显示“无法连接在线图库”并可重试；权限对话框拒绝不读数据。根路由 404 的 App 映射为“当前服务版本不支持在线图库”（后端实现之前预期如此）。 |
| 在线目录与分页 | 临时服务返回 1 个图集“验收相册”，App 实际显示规范名、在线只读标识、3 项、图片 2 / 视频 1、2.8 MB 及封面；请求为 `GET /api/v1/library/albums?limit=50`，带 Bearer，无令牌 URL。进入后第一次媒体页返回前 2 项、`nextCursor=m:2`，App 自动加载第二页并显示全部 3 个不同缩略图；缩略图请求均带认证，无原文件混用。 |
| 图片预览与只读 | 点第一张图，观测 `GET .../smoke-img-a/content` 200 带 Bearer；App 全屏原图可显示/缩放，标题显示原名、图集、图片、54.5 KB，底部明确“保存原文件到手机”。服务端夹具未被改写；查看和返回后系统图集没有自动出现该文件。 |
| 视频流 | 点视频预览后，观测 ExoPlayer 向同一认证 content 路由发出初始请求及 `Range: bytes=2840583-`、`Range: bytes=48-` 等真实范围请求，画面显示实际视频帧与 0:03 时长；不是先整段下载。未发生播放/解码 FATAL。 |
| 单项保存与校验 | 点“保存原文件到手机”弹出确认框：原名、图片/JPEG/大小，并说明原文件将写入匹配系统图集、完整校验、不覆盖、仅本机、不写绿/任务/日志。确认后独立 FGS 通知 4202 启动，完成后任务 Room 行 `COMPLETED`，项状态 `SAVED`，`localMediaStoreId=39`；MediaStore 查得 `_display_name=online_smoke_a.jpg`、`relative_path=Pictures/验收相册/`、`_size=55836`、`is_pending=0`。从模拟器系统图集拉出的文件 SHA-256 与临时服务原文件一致（`322B53D6…B5A976`）。 |
| 整本三项保存 | 点“保存整个图集”先拉完两页目录得到 3 项固定清单，确认框实际显示“3 项（图片 2、视频 1）· 2.8 MB”。确认后 Room 第二任务 `COMPLETED`：第 1 项 `ALREADY_EXISTS`（系统媒体 ID 39，同内容不重复），第 2 项 `SAVED`（ID 40），第 3 项 `SAVED`（ID 42）；未打包 ZIP。服务端仅收到对应 3 个 content GET（图片/视频各一），无上传/操作/下载日志端点调用。 |
| 视频保存字节与路径 | 照片落在 `Pictures/验收相册/`，视频落在 `Movies/验收相册/`，系统 `BUCKET_DISPLAY_NAME` 均为“验收相册”，App 本地图集按名称归为同一相册。拉出第二张图与视频计算 SHA-256，分别与夹具 `B5EF34E1…3F1058`、`05BD857A…BD8F5` 一致；源/保存大小分别为 64,439 B、2,848,208 B。 |
| 幂等、系统相册与本地状态 | 三项保存后本地图集从 3 个/8 项变为 4 个/9 项，新增“验收相册”，重复保存首项显示已存在而非新增副本。最终 APK 中，进入新恢复的本地图集会自动补算缺失指纹并调用既有 `POST /api/v1/media/status`；临时状态接口返回已校验 1/1 后，3 项全部显示绿色 `已备份 1/1`。这验证“保存后刷新并重新向服务端确认”，不是本地写绿；若服务端只返回部分目录校验，原规则仍应为蓝色 `k/n`。 |
| 缓存与临时文件 | App cache 下可见 `online_thumbnails/<base-url-hash>/` 仅 64 MiB 有界缩略图数据及 Coil journal；未观察到查看时把完整原图写入这一缓存，`coil3_disk_cache` 空；完成/取消后 `restore_staging` 清空。正式发布前待写入内容使用 App 私有 staged 原文件，只有确认保存才会进入系统相册，`IS_PENDING` 对非本 App 不可见。 |

截图（均来自上述临时契约服务 + 模拟器合成数据，不代表正式后端）：[在线图集列表](screenshots/18-online-gallery-albums.png)、[在线图片预览](screenshots/19-online-image-preview.png)、[整本三项保存确认](screenshots/20-online-batch-save-confirm.png)、[三项保存后已保存 2 / 已存在 1](screenshots/21-online-batch-saved.png)、[视频认证 Range 预览](screenshots/22-online-video-range-preview.png)、[本地图集出现恢复文件并由服务端确认](screenshots/23-local-album-after-restore.png)。

### 10.4 本轮发现并修正的问题

- 新恢复项的原始 SHA 已随任务保存，但本地图集缺少新的 `fingerprint_cache` 行：首次打开“验收相册”时原逻辑只查缓存，看到灰色“未同步”，手动点同步才变绿。已改为**打开本地图集时对缺失/变化的指纹按需计算**再走原状态查询；用最终 APK 重新进入后，3 个恢复项未经手动同步均自动由服务端确认显示绿色 1/1。此改动只影响按需补算缺失指纹，不把未确认项预先写绿。
- lint 捕获 `ConcurrentHashMap.newKeySet()` 需 API 24 而 minSdk 23；已改用 API 23 可用的 `Collections.newSetFromMap(ConcurrentHashMap())`，并修正两个新增样式/API 提示。当前 lint 0 error。
- 代码复查补充：保存前容量按“总字节 + 最大单文件副本”预检；旧系统写入权限仅保存时请求；状态改写缓存按服务器 base hash 分区，解除服务器时清 online cache 并取消旧服务器未完成任务；Android 17 本地网络权限请求后只续接已确认的读取动作。

### 10.5 明确尚未验证 / 仍需下一步

- **正式后端未实现** `/api/v1/library`：须据此 App 契约实现 `LibraryReadService`、认证路由、资格检查/回退、Range/If-Range、缩略图派生缓存和真实已校验文件测试；之后才能把 App 连正式后端完成 AC-22～AC-32 端到端。本轮任何“成功”均不能作为正式后端接口已存在的依据。
- 临时契约服务接受任意非空令牌，不是安全测试；认证头缺失/错误拒绝、ID 编码、DTO 校验与 Range 解析由 App 的 JVM 协议测试和真实临时服务请求日志分别覆盖。正式后端仍必须自己验证认证、路径穿越、文件不可读/丢失等。
- 未在实体机验证 Android 6–9 legacy 的 `WRITE_EXTERNAL_STORAGE`、隐藏暂存+硬链接/rename 发布路径（只编译通过并有静态逻辑）；Android 10+ 临时服务/模拟器实测成功，不代表所有 OEM MediaStore 实现。
- 未对正式服务做真实视频/缩略图解码测量；临时服务的视频缩略图是预先合成的占位图，仅验证 App 展示。App 端真实视频播放通过临时契约服务的原始 MP4 Range 流成功。
- 本轮实际跑通了单项保存和整本三项保存及幂等；**未在界面故障注入**下逐项验证取消清理、进程强杀后暂停/恢复、SHA 错配、磁盘不足、同名异内容冲突与旧服务器任务取消。这些路径已编码且 `RestoreResponsePolicy`/进度/容量/响应单元测试覆盖纯逻辑；需要正式后端和模拟器/真机故障注入进一步验收，不能声称全部通过。
- 未连接实体手机；本轮只在测试 AVD 上验证，APK 尚未安装到用户真机。之前的 realme v1.0/v1.1 真机记录不适用于在线图库。

## 11. 2026-12-21 在线图库：正式后端联调、真实缩略图与整本保存修复（最终 1.3 (4)）

### 11.1 最终构建与自动化结果

- 在 Android 37 AVD `phoneApp_API_37` 上安装最终 debug APK；`dumpsys package com.example.image_back` 为 **versionCode=4 / versionName=1.3**。最终 APK 从 `app/build/outputs/apk/debug/app-debug.apk` 复制到 [dist/image-back-debug.apk](../dist/image-back-debug.apk)：**25,296,898 字节，SHA-256 `A05AA9D18E08D5C807EB27E1B9AC223164254C16CD67D1D5CAD8C9A1BDE4C95A`**。
- 执行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`：**BUILD SUCCESSFUL**。最终 **12 个测试套件、52 个 JVM 测试通过，0 failures / 0 errors / 0 skipped**。新增 `OnlineCursorTest` 4 项；其余 48 项保留。
- lint：**0 errors / 12 warnings**（11 项 `NewerVersionAvailable` 和 1 项 `ObsoleteLintCustomCheck`，均为依赖/lint 工具提示，不是业务代码错误）。
- 同日后端最终执行 `npm run verify`（类型检查、构建、Vitest）：**12 个测试文件、39 个测试通过**，其中 `backEnd/test/library.test.ts` 10 项；详见[后端验证第 9 节](../../backEnd/docs/VERIFICATION.md)。

### 11.2 真实正式后端与隔离验收环境

- 启动的是仓库 `backEnd/dist/server.js` 编译后的**正式实现**，不是临时契约服务、不是 mock。使用临时数据目录 `%TEMP%/imageback-library-e2e/data`（不使用仓库 `backEnd/data`、不接触用户生产库），端口 **8798**，监听 `0.0.0.0`，启用现有管理员/客户端令牌认证与请求 trace。
- 两个真实临时备份目标 `drive-a`、`drive-b` 都通过管理员 API 添加并启用；所有测试媒体经正式 `/api/v1/operations`、分片 PUT、complete 真正上传并复制，最终 `media=3、replicas=6、VERIFIED=6、operations=1、backup_logs=1、upload_sessions=3`，`staging` 为空。媒体是脚本生成的合成验收图，不来自用户图库：
  - `e2e-harbor.jpg`：31,887 字节 JPEG（渐变+几何图案，1100×733）；
  - `e2e-sunrise.jpg`：48,583 字节 JPEG（1400×933）；
  - `e2e-motion.mp4`：5,800,284 字节 H.264 MP4（8 秒测试图样，1280×720，用于真实播放/seek/保存）。
- App 在测试 AVD 执行 `pm clear` 后从零填 `10.0.2.2:8798` 和新轮换的客户端令牌，`GET /health` 与 `GET /api/v1/settings/backfill` 验证成功并保存。令牌只存在临时验收状态/App Keystore，最终未写入仓库、报告或验证图；验收临时数据随后清理。
- 直接 TCP/HTTP 对最终进程复核：`HEAD /health` 200 且无体；无令牌 `GET albums` 401 `UNAUTHENTICATED`；带令牌目录 200 返回 1 个规范图集；原件 `HEAD` 200、`Content-Length` 正确、`ETag` 为强 `<sha256>-<size>`、`Accept-Ranges: bytes`、`Cache-Control: private, no-store`、无响应体；`Range: bytes=100-199` 206、`Content-Range: bytes 100-199/5800284`、长度 100；`bytes=<size>-` 416 `RANGE_NOT_SATISFIABLE` 并带 `bytes */5800284`；JPEG 缩略图 200 `image/webp`。

### 11.3 App 对真实后端的实际交互

| 场景 | 实际观察 |
|---|---|
| 在线图集与真实封面 | App 在线页从真实后端读取 `GET /api/v1/library/albums?limit=50` 200，显示“Library E2E、3 项、图片 2·视频 1、5.6 MB”。封面由后端从未修改的 VERIFIED JPEG 解码，不是临时图片或本地相册。 |
| 真实缩略图与媒体网格 | 进入图集后 `GET .../albums/{id}/media?limit=60` 200，返回 3 个不同 `mediaId`，App 三列混排显示两张渐变 JPEG 和视频帧。删除临时后端 `data/derived/thumbnails` 与 App cache 的 `online_thumbnails` 后重启，最终后端重新生成 **2 个 `.webp` + 1 个 `.jpg`** 缓存；trace 三次 `GET .../thumbnail` 均 200。缓存只在临时 `data/derived/thumbnails`，目标目录和数据库未产生缩略图记录。 |
| 图片原图预览 | 点开 `e2e-harbor.jpg`，App `GET .../content` 200 带 Bearer，显示真实原图（不是缩略图）及“Library E2E·图片·31.1 KB/只读”。底部说明只有确认保存才写系统图集。查看后本地系统图集未自动新增该文件；保存前无 restore 任务。 |
| 视频播放与 Range seek | 点开 `e2e-motion.mp4`，ExoPlayer 实际播放出测试图样（约 3.56 秒处可见帧，0:08 总时长）。初始渐进请求 200，播放到结尾/拖动进度条时正式后端记录对同一 content 路由的 **206**。最终直接 TCP 又验证了 206/Content-Range/长度/强 ETag；说明播放器按需取范围，而不是服务端把视频转码或整段自动保存。 |
| 单项原样保存 | `e2e-harbor.jpg` 确认框显示原名、image/jpeg、31.1 KB、目标“Library E2E”与完整校验/不覆盖说明。确认后独立前台服务完成；Room task `COMPLETED`，该项 `SAVED`、`receivedBytes=31887`、`localMediaStoreId=40`、ETag 为实际强 ETag。MediaStore：`_id=40`、`relative_path=Pictures/Library E2E/`、`_size=31887`、`is_pending=0`；拉出文件 SHA-256 `dbc08b94…f5de95` 与真实后端媒体记录一致。 |
| 整本保存与修复后结果 | 修复后点“保存整个图集到手机”，先读完整分页清单，确认框显示“3 项（图片 2、视频 1）· 5.6 MB”。确认后最终结果 **已保存 2、已存在 1**，没有 ZIP；后端收到对应 3 次 content GET（均 200）。Room 任务 `COMPLETED`：视频 `SAVED` / MediaStore ID 43、harbor `ALREADY_EXISTS` / ID 40（同内容不重复）、sunrise `SAVED` / ID 44，全部无 errorCode。系统文件在 `Movies/Library E2E/e2e-motion.mp4` 与 `Pictures/Library E2E/e2e-sunrise.jpg`，大小 5,800,284 / 48,583 B；拉回文件 SHA-256 分别为 `bb62e51d…31a5f7d`、`4a8d639e…813506e`，与两个真实 VERIFIED 副本记录的摘要一致。 |
| 恢复后本地图集与颜色 | 本地“图集”自动出现 `Library E2E`（2 图片、1 视频、5.6 MB），进入后 App 自动调用现有 `POST /api/v1/media/status` 200；3 项均显示绿色 **已备份 2/2**（两个启用目标都已验证），未把保存动作本身当作绿色原因。此前后端副本/操作/日志状态计数与 11.2 完全一致，浏览/保存/本地确认没有新增 operation、upload 或 backup log。 |

最终截图均来自上述真实正式后端 + Android 37 模拟器：

- [真实后端在线图集媒体网格（后端重生成真实缩略图后）](screenshots/24-real-backend-online-grid.png)
- [真实后端整本 3 项保存结果：已保存 2 / 已存在 1](screenshots/25-real-backend-batch-saved.png)
- [保存后本地图集经真实状态接口确认显示绿色 2/2](screenshots/26-real-backend-restored-green.png)
- [真实后端 JPEG 原图只读预览](screenshots/27-real-backend-image-preview.png)

### 11.4 正式联调发现并修复的 App 缺陷

- **现象与根因：** 第一次对只有一个媒体页的正式后端图集点“保存整个图集”时，只请求了一页 200 响应却提示“准备保存清单失败：服务响应格式不兼容”。临时诊断日志（不是提交代码）捕获实际异常：`在线图集分页游标没有前进`。`requestSaveAlbum` 的循环用 `next == cursor` 判断未前进，首页 `cursor=null`，而服务端按契约在已经是最后一页时返回 `nextCursor=null`，于是把正常结束误判为循环；此前临时契约服务首页返回了非空游标，掩盖了该缺陷。
- **修复：** 抽出 `isRepeatedPaginationCursor(previous, next)`，仅当 `next != null && next == previous` 才判重复；终止页 `null` 无论首页还是末页都正常退出。新增 `OnlineCursorTest` 4 项（首页即末页、非空前进、重复非空拒绝、末页 null 结束），其余测试保留。App 版本升为 **1.3 (4)**。
- **复验：** 重新构建/安装后，正式后端整本确认页面正确显示 3 项 2 图 1 视频 5.6 MB，并成功保存 2 项+已存在 1 项；最终 APK 哈希与 11.1 一致。该修复已进入最终 APK，非仅临时测试构建。

### 11.5 明确边界

- 第 11.2～11.4 的完整 App+真实后端联调完成后，二次只读审查又修复了后端的 3 个边缘：非 faststart/moov-at-end 视频抽帧改用已验证句柄的私有临时可寻址快照、三个目录/缩略图 GET 禁止自动 HEAD、目标根 ENOENT 返回可重试 503；最终后端 39 项测试覆盖这些行为（含 6.8MB 非 faststart H.264）。未再重复完整 App 模拟器流程，最终 App APK 与 UI 逻辑未因这三项再变；不把这些自动化补验说成再次人工 App 全流程。
- 真实后端端到端只在 Windows + Android 37 测试 AVD 完成；**未连接实体手机、未验证 Android 6–9 保存路径、不同 OEM MediaStore/厂商后台回收**。不能写成全机型验收或全部 AC-22～AC-32 完成。
- 使用两个启用目标、3 项小型真实媒体（2 JPEG、1 H.264 MP4），不是万项相册/数十 GB 压测；未做慢网、锁屏长视频、取消/强杀恢复、磁盘不足、同名异内容冲突等界面级故障注入。核心容量/进度/取消/冲突恢复策略由 JVM 测试及后端测试覆盖，仍须真机/故障注入补验。
- 缩略图边界：JPEG 与 H.264 已实际生成 WebP/JPEG；其他格式、HEIC/AVIF、异常/恶意媒体资源极限、FFmpeg 旧构建安全边界未做全面验收。缺失/损坏缩略图不影响目录与原件查看/保存的路径由后端测试覆盖。
- 验收用临时数据、目标、生成图片/视频、App Room 数据库拉取副本和日志不写入仓库；仓库只保留源码、测试、文档、本地重建 APK 和上述真实截图。没有验证用户生产后端/生产图库的在线浏览，不把隔离真实后端联调当作生产部署。

## 12. 2026-12-21 真机反馈修复：HEIC 缩略图与保存记录进入日志（最终 1.4 (5)）

### 12.1 真机现场与根因

- 用户提供同一台 **realme RMX3888（Android 16 / API 36）** 真机连接，安装版本核对为 1.3 (4)，使用用户原有正式 8787 后端和本地图库，不是临时契约服务。现场看到 `comment` 多张缩略图只有占位、`Camera` 也有少数占位，点进原图正常；在线页仍有“保存到手机 · Camera / 共 1 项 / 已保存 0 · 已存在 1 / 清除记录”的已完成卡。
- 只读后端诊断得出 114 次 `library.thumbnail_failed` 归并为 **31 个 mediaId**：comment 29 张声明 `image/png`、Camera 2 张声明 `image/heic`，与现场完全对应。实际文件头/Sharp 元数据显示 31 项全是 HEVC HEIF；comment 是伪 `.png` 扩展名。Sharp 预构建可读 HEIF 容器但缺 HEVC 解码插件，旧 FFmpeg 又不识别 HEIF 容器；App 原图由 Android 自己解码，所以可正常查看。不是 App 缓存脏、网络或权限问题。后端最终修复见[第 10 节](../../backEnd/docs/VERIFICATION.md)。
- 保存卡的数据来源是 Room `restore_tasks/restore_items`，此前 `observeLatest()` 不筛终态，在线页一直展示最近任务。保存一直只写本机，服务器 `backup_logs` 没有这些记录，所以应把本机终态任务并到日志页展示，而不是伪造服务器日志或新增重复表。

### 12.2 App 实现（版本 1.4 / versionCode 5）

- 新增 `ui/logs/LogModels.kt`：把服务器 `LogDto` 与本机终态 `RestoreTaskWithItems` 映射为统一 `LogEntry`，按显示时间倒序合并。`kind=save` 的标签是“保存到手机”；成功数=`SAVED + ALREADY_EXISTS`，文案“项已保存到手机（含已存在）”；注意提示包括本次新保存/已存在/失败/取消的准确数量与“不修改服务器/备份颜色”的说明。
- 保存失败、同名异内容冲突或取消的非成功项以原始名+可读原因进入“有疑惑”；`PARTIAL/FAILED` 且有 `FAILED/CONFLICT` 项可“重试未完成项”，调用原 `RestoreEngine.retryFailed`，不新建服务器 operation。重试时该已终止日志退出完成态列表，在线页显示活动进度；再次终态后更新结果。已完成保存不显示可重试按钮。
- `LogsUiState` 分开保存服务器分页与本机终态任务，计算属性 `logs` 合并；服务器分页/游标仍是远端权威，本机日志无网络也能显示，`finishedSaves` 变化会清理失效选择。`LogsViewModel` 处理单条/批量混合删除：`server:` ID 才调用日志删除/批量接口，本机 `save:` ID 调用 `RestoreEngine.dismissTask` 删除已终止本地任务，不调用写入备份状态或删手机文件。`retrySave` 负责本机重试。
- `OnlineLibraryViewModel` 改用 Room `observeActive()`，只观察 `RUNNING/PAUSED_SYSTEM`；已完成/失败/取消任务不再占用在线页卡片，但仍保留 Room 行供日志页立即显示旧记录（**不新增表、不升 Room v2 版本、不动 schema 1/2**）。`BackupApp` 把日志重试回调接到 `LogsViewModel`；日志页标题改为“备份与保存日志”，支持纯本机日志和服务器刷新失败时仍保留本机记录，明确区分标签和删除说明。
- 新增 `SaveLogMappingTest` 4 项：已完成（新保存/已存在汇总）、部分失败/冲突（原文件名、原因、可重试）、取消与活动过滤、混合排序/来源键/标签。既有 52 项全部保留，共 **13 个测试套件、56 项**。

### 12.3 最终构建与真实设备验证

- 最终执行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`：**BUILD SUCCESSFUL**；**13 个测试套件、56 个 JVM 测试通过，0 failures / 0 errors / 0 skipped**；lint **0 errors / 12 warnings**（11 项依赖版本提示 + 1 项 lint 工具检查提示）。后端口径见第 10 节：**12 个测试文件、40 项全部通过**。
- 最终 APK 已复制到 [dist/image-back-debug.apk](../dist/image-back-debug.apk)：**25,592,604 字节，SHA-256 `99C64E1CA6BD2931485D37599CB1363664E02C7B4CC125FCD61F993C02045A01`**。`adb install -r` 成功并保留现有用户数据，`dumpsys package com.example.image_back` 核对 **versionCode=5 / versionName=1.4**。
- 真机后端先加载最终 HEIC 构建，最终 App 覆盖安装后启动。**在线列表**：不再出现“保存到手机 · Camera”已完成卡；打开 comment 图集显示 30 项可查看（29 图片、1 视频），从首屏到底部（包括视频帧和最后几张）均有真实缩略图；返回 Camera 图集，最前两项 `IMG…082854.heic`、`IMG…082908.heic` 均显示真实 HEIC 画面。按修复前 31 个 mediaId 逐项计算缓存键，**31/31** `.webp` 已实际存在；新进程诊断无 thumbnail_failed，`thumbnail-work` 空。两张 Camera HEIC 的缩略图分别约 19.6 KB / 26.8 KB，是真实派生输出，不是 App 用原图/占位替代。
- **日志页**：最终 1.4 (5) 真机 UI 文本核对有标题“备份与保存日志”、三张本地记录标签“保存到手机”和时间 22:15/22:16；顶部卡片显示成功 **1**、文案“项已保存到手机（含已存在）”、有疑惑“无”、注意提示“本次新保存 0 项，手机中已存在 1 项。”及离线/不修改服务器说明。ADB 只读取到 App Room 有 **3 个 COMPLETED Camera 任务**（2 项 `SAVED`、1 项 `ALREADY_EXISTS`），升级后无需迁移全部成为本机保存日志。继续滚动，下面仍有服务器“照片备份”永久日志（成功 500/300 等），说明两类记录真实按时间合并，不是替换服务器日志。没有删除任何用户记录，也未修改已保存到手机的文件。
- 本轮真机现场截图含私人相册原图、私人文件名；与[后端真机记录](../../backEnd/docs/REAL_DEVICE_VERIFICATION.md)第 2 节原则一致，**不复制进仓库截图目录**。只提交源码、测试夹具/许可、文档与重建 APK。

### 12.4 边界

- 本轮在真机实际验证的是已有 3 条已完成保存记录、旧保存卡消失、服务器日志合并、真实 HEIC 缩略图和最终 APK 安装。没有在用户手机上执行新的保存、删除日志、重试失败项或取消，以免改写用户现状；这些路径新增的纯映射/标签/顺序/计数由 4 项 JVM 测试、Room 查询编译与既有恢复状态机测试覆盖，仍缺真实失败/取消/删除 UI 回归。没有变更 RestoreEngine 下载/校验/发布逻辑，不把本轮说成重新跑了完整保存 E2E。
- 更早的 Android 37 模拟器 3 项保存/哈希/绿色记录仍是 1.3 (4) 的历史验证，第 11 节保留不变；最终 1.4 (5) 的真机验证只覆盖上述问题修复范围。其他 Android/OEM、Android 6–9 保存发布、慢网/大视频/万项性能、故障注入和所有图片/视频格式仍属未全面验收边界。
- 后端 HEIC 50 MP/64 MiB、Worker 每次一用与资源上限是新加的防护边界，不是已对全部手机高清 HEIC 做性能认证；详见后端验证第 10.4 节。

## 13. 2026-12-22 品牌与启动图标更新（最终 1.5 (6)）

### 13.1 视觉资源与名称

- 用户提供 [轻云.jpg](../../轻云.jpg)（1706×1279 RGB JPEG，166,515 字节，带 ICC 配置）。资源生成前转换到 sRGB，不做拉伸或调色；取中心 1279×1279 方形裁切（x=213..1491），保留月亮与两朵主要花影。原图留在仓库作后续换图依据。
- Android 8+ 自适应图标（`mipmap-anydpi-v26/ic_launcher.xml` 与 `ic_launcher_round.xml`）：`drawable-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher_foreground.webp` 是 108dp 满版照片层（432px@xxxhdpi 为 13,160 字节）；`ic_launcher_background.webp` 是匹配照片色调的高斯模糊层，供启动器视差/露出边缘时衔接；`ic_launcher_monochrome.webp` 是从暗色花影与亮月牙提取透明通道的无损单色主题层。两套基线 XML 均声明 `background`、`foreground`、`monochrome`，替换了原 Android 机器人矢量图；原先缺 `monochrome` 的 2 条 lint 提示已消除。
- Android 7 及以下旧启动器：`mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.webp` 为 48/72/96/144/192px 圆角方形（20% 圆角），`ic_launcher_round.webp` 为同尺寸圆形；带透明通道并做抗锯齿，旧图已全部被新照片替换。
- `res/values/strings.xml` 的 `app_name` 改为 **轻云图库**；`AlbumsScreen` 本机图集页标题与 `UploadEngine.TransferNotificationState` 默认标题同步为新名称。日志页中的“照片备份”是手动/按数量备份操作的类别标签，不是 App 显示名，保持原语义；`com.example.image_back` 包名、Room 数据库版本/表、备份/在线图库接口和已有设置数据均未改。
- Manifest 版本升为 **versionName 1.5 / versionCode 6**，保证更新包能覆盖旧版且可与 1.4 (5) 发布产物区分。`.github/workflows/release-apk.yml` 的后续 Release 标题改为“轻云图库 <版本> (<构建>) · APK”；本次未推送标签、未上传或改写 GitHub Release。

### 13.2 最终构建与核验

- 执行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`：**BUILD SUCCESSFUL**；**13 个测试套件、56 个 JVM 测试通过，0 failures / 0 errors / 0 skipped**；lint **0 errors / 12 warnings**（12 条均为原有依赖版本提示与 lint 工具检查提示，没有新增图标/资源错误）。本轮未改业务逻辑、测试或数据库。
- 最终 APK 从 `app/build/outputs/apk/debug/app-debug.apk` 复制到 [dist/image-back-debug.apk](../dist/image-back-debug.apk)，两者 SHA-256 相同：**25,363,286 字节，SHA-256 `AA50468AEC457636AF8105BBC95F7A725BCD78F65A8FD953A8F70C099A385887`**（构建时间 2026-12-22 19:19:32，本机时间）。
- `aapt2 dump badging`：包名 `com.example.image_back`，`versionCode='6'`、`versionName='1.5'`，`application-label:'轻云图库'`，应用图标指向 `res/mipmap-anydpi-v26/ic_launcher.xml`；`aapt2 dump xmltree` 可见 adaptive-icon 的 background/foreground/monochrome 三层。`apksigner verify` exit 0（v1/v2 签名，证书为既有 Android Debug 调试签名）；`zipalign -c -P 16 4` exit 0。

### 13.3 Android 37 模拟器验收

- 本轮 `adb devices` 仅列出无窗口测试 AVD `emulator-5554`，实体手机未连接；在 AVD 上 `adb install -r` 成功，`dumpsys package com.example.image_back` 核对 **versionCode=6 / versionName=1.5**，保留模拟器原有图集与连接数据。未在用户真机安装/覆盖，也未改用户手机数据。
- 系统 App info 页面（[28-qingyun-app-info.png](screenshots/28-qingyun-app-info.png)）实际显示圆形自适应新图标：蓝天、月亮和两朵花影居中，无旧机器人图标；其下应用名显示“轻云图库”。`uiautomator` 读取该页文本包含“轻云图库”1 处、无“照片备份”。
- 冷启动最终 APK 后（[29-qingyun-app-header.png](screenshots/29-qingyun-app-header.png)），本机图集页顶部大字为“轻云图库”，状态为服务器已连接、3 个系统图集/8 项媒体（模拟器既有合成验收数据，不是用户真机私图）；`uiautomator` 读到“轻云图库”和“在线图库”，未发现旧标题；应用可正常启动并加载原数据。截图来自无窗口模拟器 1080×2400，仅写入本轮新图。
- 自适应圆形实机渲染已在 App info 中确认；Android 13+ 单色主题层的资源、透明通道与 lint 已通过，但未在启动器中开启“主题图标”开关做像素级验收。Android 7 及以下圆角/圆形图标已检查所有密度的 WebP 尺寸/透明通道并编入 APK，未启动旧系统 AVD 实看。更早第 12 节真机 HEIC/日志功能和后端联调结论不受本轮品牌资源改动影响，但本轮未重跑真机流程。

## 14. 2026-12-22 界面风格重构（最终 1.6 (7)）

### 14.1 参考图、主题与共用组件

- 用户提供 [ui风格.png](../../ui风格.png)（1152×2048 风格参考，只用于设计分析，**不打包进 APK，也不作为运行时背景**）。可落地的视觉语言记为「轻、透、暖、留白」：晨空浅蓝渐变、云白大圆角卡片、墨蓝 / 雾灰双语正文、右上暖金月亮、深色玻璃计数胶囊、月金选中光晕的五栏底部导航；完整设计令牌见 [UI_STYLE.md](UI_STYLE.md)。
- 重写 `ui/theme/Color.kt`、`Theme.kt`、`Type.kt`：浅色为 `#DCEAF9 → #F5F8FD` 天空、`#FDFEFF` 卡片、`#253340` 墨蓝、`#617388` 雾灰蓝、`#E8B45C/#95652A` 月光金；背景绿 / 蓝 / 中性仍是备份语义色并调整为更高对比度。深色为蓝调夜空 `#0C1726 → #172638`、`#152435` 卡片、`#F0C77D` 月光。Shape 提升到 10/14/20/28/34dp；字体层级改为书法标题、Serif 图集名与数值、Sans 正文。
- 新增开源字体 [Ma Shan Zheng](../app/src/main/res/font/qingyun_brush.ttf)（OFL 1.1，见 [许可证](licenses/MaShanZheng-OFL.txt)）；首页「轻云图库」52sp，其余一级页标题由 `PageHeader` 40sp 渲染。`PageHeader` 改为小星标 + 金色 kicker + 独立一行大标题 + 说明，trailing 按钮位于 kicker 行，长标题在 360dp 下不挤压。
- 新增 `ui/components/QingyunBackdrop.kt`：全屏浅蓝纵向渐变、右上径向暖光、左下淡金余光和几条低透明度云丝、少量星尘；只绘制，不接收触摸。`QingyunMoonButton` 是参考图右上的奶油金月亮，同时承担首页刷新，加载时在月亮内显示进度，并提供 `contentDescription`。`QingyunSparkle` 是标题旁的小星标。
- 重绘共用 `ToneBanner`（24dp 圆角、白边、月金/语义色图标圆底、可选胶囊按钮）、`EmptyState`（月晕 + 悬浮小白卡 + 星标）、`SectionCard`、`StatusPill`、`TypeGlyph`；`BackupApp` 的 `Scaffold` 改为透明并包在 `QingyunBackdrop` 中，自绘 `BackupBottomBar` 为上圆角 30dp 的微透明云白浮层，月金选中光晕 + 深铜色图标文字，未选雾灰蓝，任务进行中保留徽标。

### 14.2 逐页重构范围

- **图集首页**（`AlbumsScreen`）：首页专用 `LibraryHeader`（52sp 书法标题 + 一行手写感小句 + 右上月亮刷新）；服务器连接状态改为云白半透明胶囊；分组标题「我的图集」；第一本图集用全宽精选大卡（真实封面、深色玻璃数量胶囊、白色书名区、暖金圆箭头），其余为两列云白卡（28dp 圆角、1.04 封面比例、18sp Serif 书名、双行统计），空封面用天空渐变占位，授权引导重绘为月晕与悬浮卡片。
- **图集详情**（`AlbumDetailScreen`）：统一页面主色；分区标题「本图集媒体」用 Serif 24sp，「按数量备份」用淡蓝 tonally 按钮；筛选 chip 改全圆、淡金选中、白底未选与月金图标；缩略图外圆角 18dp、内 15/17dp（仍保留绿色/蓝色语义边框、类型角标、进度和选择覆盖）；选择确认条与数量对话框改大圆角、去暖色 elevation 染色，数量输入框 18dp 圆角。
- **在线图库**（`OnlineLibraryScreen` / `OnlinePreviewDialog`）：一级页 `PageHeader` 统一书法标题；在线图集卡为两列云白圆角卡（1.08 封面、18dp 缩略图、深色玻璃计数、来源「在线」胶囊与暖金箭头）；图集详情统一按钮/间距、三列圆角 18dp 媒体块；预览仍用深色蓝黑承载媒体，底部操作区改夜空蓝与月金主按钮，减少与浅色主界面的色温割裂。
- **备份任务**（`TasksScreen`）：全白 30dp 卡片、8dp/10dp 柔和阴影；原有统计数字放入淡蓝圆角内嵌块，四/六列 FlowRow 仍在；状态 chip、进度条、展开/收起、继续/停止/重试/日志全部保留。**未改动任何任务状态机或文案语义**。
- **日志**（`LogsScreen`）：标题页采用「备份与保存日志」书法大标题；日志卡 30dp 圆角、冷描边、7dp 阴影，保留绿色成功大数字、分类胶囊、有疑惑、注意提示、详情/重试/删除与多选工具条；选择工具条、完整日志 Dialog 去掉暖色 elevation，形状统一。
- **设置**（`SettingsScreen`）：两张主卡（服务器连接、旧文件补齐）为 30dp 云白卡片、冷描边与 7dp 阴影；三个输入框与图集数量输入框改 18dp 圆角；连接测试 Banner 使用新 `ToneBanner`，令牌掩码/加密/开关/日期选择等业务提示保持原文。**未改动 SettingsViewModel、加密、权限或补齐契约**。
- **预览详情**（`MediaPreviewDialog`）：原图/视频舞台仍为深色；底部详情面板保留浅色主题、上圆角加大到 31dp，新的 Serif 标题、StatusPill、Banner 自动生效。没有给用户图片加滤镜或改文件字节。

### 14.3 最终构建与自动化结果

- 最终执行 `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug --console=plain`：**BUILD SUCCESSFUL**；**13 个测试套件、56 个 JVM 测试通过，0 failures / 0 errors / 0 skipped**（测试全部是原有业务/协议测试，本轮未改测试）。lint **0 errors / 12 warnings**：11 条 `NewerVersionAvailable` + 1 条 `ObsoleteLintCustomCheck`，没有新增 UI/资源/无障碍类告警。
- 最终 APK 为 **versionName 1.6 / versionCode 7**，包名仍 `com.example.image_back`，应用标签仍「轻云图库」。`aapt2 dump badging` 核对版本、label 与 adaptive icon；`apksigner verify --print-certs` exit 0（v1/v2，Android Debug 证书）；`zipalign -c -P 16 4` exit 0。
- APK 已从 `app/build/outputs/apk/debug/app-debug.apk` 复制到 [dist/image-back-debug.apk](../dist/image-back-debug.apk)：**29,215,873 字节，SHA-256 `4196C34D79DE8D881BCAAED9087EDDDAEB79AF9F88E69BC0321CF492B1099780`**，远端与 `dist` 哈希相同。体积较 1.5 增加约 3.85 MB，主要是打包了 5.86 MB 的 Ma Shan Zheng 字体（压缩后约 3.4 MB）；没有新增第三方库或后端依赖。

### 14.4 Android 37 模拟器视觉与交互验收

- 最终 APK 用 `adb install -r` 覆盖安装到无窗口 AVD `phoneApp_API_37` 成功（保留原验收数据），`dumpsys package` 为 versionCode 7 / versionName 1.6。先在浅色系统模式逐页截图，后切换系统深色模式（`cmd uimode night yes`）检查首页与设置再切回浅色；深色仍可读、没有纯黑字落在深底或浅字落在白卡上的问题。实体手机本轮未连接，**未在真机覆盖安装**。
- 为检查有数据的在线图库 / 日志页，在宿主机临时目录 `%TEMP%/qingyun-ui-fixture` 启动仓库已编译的正式 `dist/server.js` 于 **8799**（独立数据目录、独立启用目标、管理员/客户端令牌只用于本轮验收）；通过管理 API 建立 1 个目标，通过 App 使用的正式操作/分片 API 上传 2 个图集共 6 张 JPEG（由用户提供的《轻云》照片裁切/调色生成，仅用于本轮模拟器视觉验收，不是用户真实图库也不进入仓库），两轮任务均 COMPLETED，服务器日志各成功 3 项、无疑惑。该临时后端、数据库、目标、图片与令牌在验收后已停止并清理，未碰 8787 生产后端/数据。
- 模拟器设置页填入 `10.0.2.2:8799` 与仅本轮有效的令牌，点「验证并保存」实际通过：连接 Banner 显示「连接检查通过 / 连接成功，令牌有效 · 服务版本 1.0.0 · 设置已保存」，`uiautomator` 可读到保存后的地址；覆盖安装最终 1.6 后设置保持，截图见 [36-qingyun-ui-settings.png](screenshots/36-qingyun-ui-settings.png)。
- 最终浅色截图（均 1080×2400 无窗口模拟器，新增于 `docs/screenshots/`）：
  - [30-qingyun-ui-home.png](screenshots/30-qingyun-ui-home.png)：书法「轻云图库」、月亮刷新、连接胶囊、全宽精选 Camera 卡、两列次级相册卡与月金选中底部导航。封面来自 AVD 原有样例图集，非用户私图。`uiautomator` 读到标题、刷新按钮与 3 个图集入口。
  - [31-qingyun-ui-album-detail.png](screenshots/31-qingyun-ui-album-detail.png)：Camera 详情页统一标题、按数量按钮、全圆筛选 chip、状态图例与圆角缩略图；隔离后端没有这些本地媒体的备份，故最终截图均为蓝色未备份语义，与 1.4 真机验证的绿/蓝混排是不同数据环境。
  - [32-qingyun-ui-online.png](screenshots/32-qingyun-ui-online.png) 与 [33-qingyun-ui-online-album.png](screenshots/33-qingyun-ui-online-album.png)：在线两列「云边/暮色」花影图集卡、在线详情的三列真实后端缩略图与保存整个图集按钮；实际打开过在线原图预览和本地视频预览，确认深色舞台、底部面板与月金保存按钮可读。在线列表/详情的真实缩略图来自临时后端从上传原文件解码，非 App 本地占位。
  - [34-qingyun-ui-tasks.png](screenshots/34-qingyun-ui-tasks.png)：任务页白色卡片、淡蓝统计内嵌块、完成 chip、展开明细/查看日志；数据来自模拟器已有任务记录。
  - [35-qingyun-ui-logs.png](screenshots/35-qingyun-ui-logs.png)：临时后端的两条真实成功 3 项日志，绿色成功数字、分类胶囊、注意提示和卡片阴影；同一段 `LogsScreen` 也实际显示了「令牌无效」错误 Banner/空态，说明错误状态仍清晰。
  - [36-qingyun-ui-settings.png](screenshots/36-qingyun-ui-settings.png)：设置页新标题、连接状态胶囊、18dp 圆角输入框、新色主按钮、Banner 与白色卡片。

### 14.5 边界

- 本轮是界面表现层重构，不改变包名、Room v2、DataStore 加密、备份任务、在线/保存链路、日志数据源或权限；全部 56 个既有 JVM 测试通过。没有改动 `backEnd/`，因此未重新运行后端 `npm run verify`；仅以仓库已构建后端做隔离数据夹具。
- 视觉验收在 360dp 宽度的 Android 37 AVD 完成，没有覆盖其它屏幕密度/折叠屏/大字体/横屏全页、厂商 ROM 或真机；字体的中文全字库由 Ma Shan Zheng 自带，缺失字形仍由 Android 回退。在线/日志截图的数据为临时隔离后端生成，并非生产 8787 或用户数据。
- 风格参考是设计方向，不是像素级临摹：保留了五个 Tab 与全部功能信息，因此不会照搬参考图的误生成文字/错误计数；在无图片或不同系统字体渲染下外观会随内容变化。未实现动态壁纸、视差动画或复杂转场；仅保留系统交互、加载进度与易读状态反馈。
- 截图在 `docs/screenshots/30`–`36`，设计令牌见 [UI_STYLE.md](UI_STYLE.md)。2026-12-22 已将本轮代码推送到 `main`（`71554bf`），创建并推送 annotated tag `v1.6-build7`（标签对象 `8c10b561885c487b4759ac9d95a7bf2e9a9caf15`），由仓库 [Release APK 工作流](../../../.github/workflows/release-apk.yml) 成功发布 [轻云图库 1.6 (7) · APK](https://github.com/yeqinyu01/Image_back/releases/tag/v1.6-build7)。工作流从 GitHub Release 回读的唯一附件 `image-back-debug.apk` 为 **29,215,873 字节**、SHA-256 `4196c34d79de8d881bcaaed9087edddaeb79af9f88e69bc0321cf492b1099780`，与本地 `dist` APK 一致；远端 annotated receipt tag `release-verified/v1.6-build7`（对象 `2abbe74d39e9e635ea9c299431861a739a9b6699`）记录 `asset_count=1` 及相同大小/摘要。发布标签固定指向 `71554bf`，发布后仅追加本条文档记录，不改已发布 APK。
