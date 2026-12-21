# 第四阶段后端 · 验证记录

日期：2026-12-19（Asia/Shanghai）；2026-12-20 增量改造见第 8 节。
工程：`C:\Apps\DeepSeek\workspace\image_back\backEnd`  
范围：真实后端（非验收桩）、真实 SQLite、真实临时目标目录、真实 TCP/HTTP、真实 Chrome 管理页、Android 37 模拟器真实 App 联调。

## 1. 自动化测试与构建

最终执行：

```powershell
cd C:\Apps\DeepSeek\workspace\image_back\backEnd
npm run verify    # typecheck → build → vitest run
```

**结果：通过。**

- `npm run typecheck`：严格 TypeScript（包含 `src/` 与 `test/`）0 错误。
- `npm run build`：`tsconfig.build.json` → `dist/` 成功。
- `npm test`（2026-12-20 最新）：**11 个测试文件、29 个测试全部通过，0 failure / 0 skipped**。

测试使用每个用例独立的临时数据目录和真实临时目标目录（Windows NTFS）；不是 mock 返回成功。唯一被模拟的是时钟（ManualClock）和 deliberate 的目标目录移走/文件外部篡改/暂存丢弃等故障注入。

| 测试文件 | 数量 | 真实覆盖重点 |
|---|---:|---|
| `upload-flow.test.ts` | 1 | 真实 HTTP/JSON/octet-stream 分片：图片 + 9 MiB+视频（4+4+1 MiB+4 KiB 三片）；坏序号/长度/摘要拒绝且不推进；同片幂等；未传完 complete 409；整文件哈希通过才提交；三目标逐字节/SHA-256/原名/无重复；`DONE`=3/3；terminal log success=2；幂等键重放同 op；新 key 全 noop、success=0、不重写 inode/mtime；staging 仅终态且有 verified 后清理 |
| `failures-retry.test.ts` | 4 | 整文件 `HASH_MISMATCH` 不创建 media/replica/目标文件且可重新上传；同名异内容 complete 冲突不覆盖赢家；无启用目标 409；三目标 A/B 成功、C 离线→蓝色 k=2/n=3、日志 success=0 且有疑惑 `仅完成 2/3…`；修复后 retry `reuse` 只复制 C、A/B inode/mtime 不变、success=1、3/3 绿色 |
| `logs-pagination-delete.test.ts` | 1 | 7 条日志 keyset 分页 2/2/2/1 无重漏；非法 cursor/limit；删单条（包含游标边界行）后旧 cursor 仍正确；删除只减 `backup_logs`，operations/replicas/media/counts/timestamps/files 均不变；重复删 404；batch 去重、混合 notFound、>500 `BATCH_LIMIT_EXCEEDED`；管理员 Cookie 写日志必须 CSRF；重启后已删日志不复活 |
| `backfill.test.ts` | 2 | 新增 C 后不自动补；PUT 未来 UTC 起点 → SCHEDULED；重启离线跨点后自动 RUNNING/完成；只写 C、A/B inode/mtime 不变；完成自动 `enabled=false, invalidatedStartAt=startAt, plan=COMPLETED` 且有 backfill 日志；旧失效时间 409；新时间可新计划；无缺口时也完成/失效并写说明；运行中替换时间旧计划 CANCELLED；C 离线时保持 RUNNING + attention、跨多次退避不产生终态日志；修复后自动完成；管理员取消失败计划为 CANCELLED、写有疑惑日志、保留 A/B/C 已验证副本；取消后不因时钟前进复活 |
| `verification.test.ts` | 2 | 完整文件复核 findings=[] 不写日志；外部删 C 正式文件→复核 COMPLETED findings 含名称且 readable，撤销该副本/清 verified 字段，状态蓝 k=1/n=2，verify 日志 success=0/有疑惑原名/不含内部码/哈希/目录矩阵；rescue retry 只复制 C，A/B inode/mtime 不变；同大小内容篡改→复核撤销并保留篡改文件不动；重试返回 `NAME_CONTENT_CONFLICT`、PARTIAL、不覆盖 |
| `recovery.test.ts` | 3 | 追加了未提交 staging 尾 → 关重启后按账本截断，断点仍 nextChunk=1；清目标 `.imageback/tmp` 残留；继续传完字节一致；staging 缺失→会话/操作 FAILED DOUBTFUL 无源；既有 media 无 verified/staging 时允许新 upload 恢复且只一条 media；模拟正式名已链接但 DB 仍 COPYING → 重启后预检摘要直接 VERIFIED、不重写 inode/mtime、无第二份；终态缺日志（`log_generated_at NULL`）重启补一次；删除该日志后标记保留、重启绝不复活 |
| `validation-config.test.ts` | 5 | 图集/文件名路径穿越、保留名、非法字符/长度、类别 MIME/扩展名伪造、非法 size/sha、ordinal/跨图集/重复/空数组/Idempotency-Key、500/501 status；管理员路径绝对/存在/目录根/data 重叠/目标互相包含/重复/探针；重新启用 VERIFIED→PENDING recheck、文件被外部改则撤销；停用/移除/恢复不删文件/副本；设置默认值、非法值不改库、诊断目录写入探测、保存/重启生效、`restartRequired`；管理员初始设置码/口令/会话失效/改口令；第一管理员 setup 码一次有效 |
| `admin-auth.test.ts` | 4 | `/health` 最小 shape；各受保护接口无/错 Bearer 401；管理员 Cookie 与 Bearer 不混用；CSRF 缺失/错误 403；登录 HttpOnly/SameSite=Strict、错误口令；登出后旧会话失效；客户端令牌轮换只返回一次明文、旧令牌失效、新令牌可用；数据库只存 SHA-256、概览/诊断不含明文；`/admin` 单文件/CSP/无外部脚本；首次设置重放边界 |
| `protocol-edge.test.ts` | 3 | 客户端 `by_count` 快照不被后端重选；log notes `按数量 5 发起，实际处理 2 项`；8 个并发相同 Idempotency-Key 仅 1 个 201、其余 200、同 op、仅 1 session/item；两同片并发重试都 200 同进度、账本 1 行；预存小写 `camera` 时 `Camera` 任务复用同一实体文件夹，随后 `camera` 任务也归一为规范名 `Camera`，别名状态查询均绿色；同图集同原文件名异字节仍 conflict，不覆盖已写文件 |
| `album-migration.test.ts` | 3 | Unicode/大小写身份键；合成 v1 库的 `Pictures`/`pictures` 媒体、操作、任务项、上传会话升级到最早拼写并只留一条 `albums`，外键完整且重开幂等；合并将出现重名原始文件时迁移抛错、事务回滚、版本仍为1且不留下 `albums` 表 |
| `upload-progress.test.ts` | 1 | 两启用目标、三项任务只上传第1项：该项先达到 `DONE`、k/n=2/2、目标文件落盘/绿色，后两项仍 `WAITING_UPLOAD` 且操作未终态；再上传第2项后前两项 DONE、第三项仍等待；最后一项完成才整体 COMPLETED |

关键故障注入/中断恢复均用真实文件和真实 SQLite；未使用外部数据库服务、Redis、消息队列或 mock 文件系统。

## 2. 真实进程 + 真实 TCP/HTTP 验证

环境：Windows 10.0.19045，Node.js 24.19.0；用 `npm run build` 后的 `dist/server.js` 在**独立后台进程**启动，不是 Fastify inject。

```text
node dist/server.js --data-dir <临时目录>/data --host 0.0.0.0 --port 8799 --setup-code <一次性>
```

- 实际监听 `Get-NetTCPConnection`：`LocalAddress=0.0.0.0, LocalPort=8799`；从本机和 Android 模拟器经真实 TCP 均可访问 `/health`。
- 首次启动控制台打印一次性管理员设置码；Chrome 完成首次管理员设置后，以**保存值**（host 0.0.0.0、port 8799）不带 CLI 覆盖参数重启成功；不再打印管理员设置码；管理员会话/客户端令牌/目标/数据仍在。
- `scripts/live-api-smoke.mjs` 通过真实 `fetch` 对运行中的进程执行成功：
  - 管理员登录+CSRF 轮换客户端令牌；旧令牌/新令牌验证在 `admin-auth.test.ts` 中覆盖。
  - 1 张 8,238 B 图片、1 段 **9,445,376 B 视频**（3 片：4,194,304 + 4,194,304 + 1,056,768）逐片 PUT + 重复片幂等 + complete；`GET upload` 进度/状态匹配。
  - create 201、同 key 重放同 id；终态 COMPLETED、log successCount=2、doubtful=[]、findings=[]。
  - 3 个真实启用目录逐文件字节/SHA-256 与上传原始字节一致；状态 `green, k=n=3`；概览返回 6 个 VERIFIED 副本。
  - 用户日志字段精确为 `id,kind,createdAt,finalizedAt,successCount,doubtful,notes`，不含 sha、宿主路径、目录矩阵。
- 测试用 `IMAGEBACK_TRACE_REQUESTS=1` 可选访问摘要（默认关闭）只在诊断写方法/路由模板/状态/远端地址；最终诊断 139 个事件 0 error，检查客户端令牌明文、管理员明文口令均**不在诊断**；SQLite 文件原始字节扫描也不含这两个明文。

## 3. 真实浏览器：单 HTML 管理页

用本机 Chrome + `playwright-core`（无浏览器下载）实际操作：

1. 打开 `/admin`：未配置时显示首次管理员设置表单；一次性代码错误/弱口令被拒绝，正确设置后自动进入应用。
2. 点“备份目录”：通过表单添加 3 个真实宿主机目录；每个执行健康探针并显示可写/回读/无覆盖原子提交正常、剩余容量、探测时间。重复/包含/不存在/磁盘根/data 重叠均被拒绝（浏览器 UI 与自动测试）。
3. 点“服务器与存储”：保存 `host=0.0.0.0, port=8799` 等；页面提示与实际进程对比的 `restartRequired`。重启后以无覆盖参数实际绑定保存值。
4. 点“客户端令牌”：确认弹窗后生成；页面只在 token once 区显示一次；点击复制有成功反馈；切换标签后 `#tokenOnce` 已隐藏/清空（不落 localStorage/sessionStorage）。
5. 总览真实数据：3 启用目录、21 VERIFIED 副本、0 待处理/失败、0 进行中任务、0 活跃上传、真实日志数；没有控制台 `pageerror`/`console.error`，CSP 生效，无外部资源。
6. 用户日志页真实渲染两条成功日志（本次 App 的 success=5 + live API 的 success=2）；为测试创建 1 条“已全部校验无需重复写入”的 noop 日志，页面显示 3 条；点该条“删除这条”→确认对话框（自动记录确认文案）→列表 3→2、toast `日志已删除；备份文件、副本和状态未改变`；DB 复核：operations 仍 3 条、被删日志的操作仍 `COMPLETED` 且 `log_generated_at` 保留，media=7、replicas=21、VERIFIED=21 不变。

截图（本仓库内真实 Chrome 截图）：

- [管理页总览（真实数据）](screenshots/admin-07-overview-live.png)
- [备份目录（真实健康检查）](screenshots/admin-03-targets.png)
- [用户日志真实渲染](screenshots/admin-09-logs-live.png)
- [删除 noop 日志后的列表与提示](screenshots/admin-10-logs-after-delete.png)

浏览器冒烟中修了一个非业务问题：浏览器自动请求 `/favicon.ico` 造成 404 console error；添加 data favicon 链接与 `/favicon.ico` 204 后 console 无 error。另一个 UI 细节：删除日志后原先被“用户日志已刷新”覆盖提示，已改为显式“日志已删除…”并复测。

实际使用反馈补充：直接双击 `admin.html` 会得到 `file://` 来源，相对 `/api` 请求无法到达后端，页面显示“无法连接后端服务”。已在 HTML 中显式识别 `file:` 并隐藏无效登录表单，提示保持后端 CMD 运行并从 `http://127.0.0.1:8787/admin`（实际端口以控制台为准）打开；用真实 Chrome 加载本地文件验证能显示该指引且无 page error。正确 HTTP 地址经真实服务验证返回 200 且 `setupRequired=true`。

## 4. Android 37 模拟器真实 App ↔ 真实后端

设备：`phoneApp_API_37`，Android 37 / API 37，1080×2400。真实后端监听 0.0.0.0:8799，App 地址 `10.0.2.2:8799`（模拟器宿主别名）。**非桩**。

### 4.1 联调抓到并修复的手机端问题

1. 清数据全新安装后，填对地址/端口/令牌，点“测试连接”约 8 秒后报 `地址不可达：连接服务器超时`；同时宿主机 `/health` 正常，模拟器 shell 真实 HTTP/1.1 能到 Fastify 返回 200，但请求 trace 中没有 App 的请求。
2. 查 API 37：存在 dangerous 运行时权限 `android.permission.ACCESS_LOCAL_NETWORK`，旧 App manifest 未声明，appops `Uid mode: ignore`，导致 App 的 TCP 被封禁/超时。
3. 修复 `phoneApp`：Manifest 增加权限；`BackupApp.kt` 在 API≥37 用户点“测试连接/验证并保存”时，如未授权则请求 `ACCESS_LOCAL_NETWORK`，授权后自动继续刚才的动作，拒绝则 snackbar 说明；`SettingsScreen.kt` 增加 Android 17 提示。
4. 实测真实系统弹窗：`pm revoke` 后重启 App 打开设置点“测试连接”，系统 `com.google.android.permissioncontroller` 弹出 `Allow 照片备份 to find, connect to, and determine the relative position of nearby devices?`（截图 [android37-local-network-permission.png](screenshots/android37-local-network-permission.png)）；点 Allow 后 pending 动作自动继续并显示 `连接成功，令牌有效 · 服务版本 1.0.0`；`dumpsys package` 为 `USER_SET granted=true`，appops allow。
5. 修复后手机端重新执行 `testDebugUnitTest + assembleDebug + lintDebug`：BUILD SUCCESSFUL、27 tests/0 failed、lint 0 errors/11 warnings；APK 复制覆盖 `phoneApp/dist/image-back-debug.apk`（25,719,965 字节，SHA-256 `5AEE72A9A81C001D8906134D4C8D4343C2A9735A975D6DF19EFA6D4A11EB1CE8`）。更新了 [phoneApp/docs/VERIFICATION.md](../../phoneApp/docs/VERIFICATION.md) 第 7 节和 README。

### 4.2 App 真实流程观察

1. `pm clear` 后重新安装 APK；`pm grant` 媒体权限/通知/本地网络。首次打开读取真实 MediaStore：Camera 5 项（3 图 + 2 视频 11.9 MB）、Screenshots 2、旅行相册 1，初始未连接/中性。
2. 设置填 `10.0.2.2` / `8799` / 客户端令牌；点“测试连接”→成功，再“验证并保存”→UI 显示 `已保存 http://10.0.2.2:8799` / `令牌已加密保存`，响应与 trace 均显示 `/health` 和 `/api/v1/settings/backfill` 200。随后权限撤销/重启动仍保留已保存地址/令牌，重新点测试授权后仍成功。
3. 打开 Camera 点“同步状态”：真实请求 `POST /api/v1/media/status` 200；5 个未上传到真实后端的本地项从中性变蓝色“未备份”，k=0/n=3，带服务器确认时间；Filter 显示未备份5、已备份0，不跨图集。
4. 按数量：输入 n=10 → App 解析“大于未备份数5”→ 确认清单实际 5 项（3 图、2 视频、11.9 MB），列出所有原始文件名/字节数；确认前 `operations` 无本次新行。
5. 确认“开始备份5项”：真实后台服务逐项调用真实后端。最终数据库仅新增 **1 个** App 操作（by_count requestedCount=10、state=COMPLETED、success_count=5、doubtful=[]、notes=`按数量 10 发起，本次实际处理 5 项。`）；新增 5 个 media、15 个 replicas 全部 `VERIFIED`、每个 replica attempts=1；App 上传会话字节：55,836、64,439、105,099、2,848,208、9,437,184 B；其中 9 MiB 视频 3 个 chunk（4,194,304×2 +1,048,576）全部 ledger 相加等于 received_bytes=size。全局合计 media=7、replicas=21、VERIFIED=21、ops=2(有日志的成功操作)、logs=2。
6. App 任务页 `Camera 已完成 / 5项全部 / 5项已结束 / 5项已校验`，逐项 `已校验 3/3`，归档盘A/B/C 三行已校验；见 [android37-real-backend-task.png](screenshots/android37-real-backend-task.png)。
7. App 图集页刷新：`全部5 / 未备份0 / 已备份5`，所有缩略图绿色边框 + 已备份 3/3，真实最近确认时间；见 [android37-real-backend-green.png](screenshots/android37-real-backend-green.png)。
8. App 日志页读取真实后端：第一张为本次 `按数量备份`、成功5、有疑惑无、注意提示 `按数量 10 发起，本次实际处理 5 项。`；第二张为 live API 的 `成功2`；底部“已显示全部日志 · 永久保留，不会自动清理”；见 [android37-real-backend-logs.png](screenshots/android37-real-backend-logs.png)。
9. 原始字节核对：从模拟器真实路径拉出 5 个原始媒体，与后端 3 个目标下对应 15 个正式文件比较，**文件大小和 SHA-256 15/15 完全一致**；9,437,184 B 视频原件摘要 `3DBBAE237D8FF65191ECA1E22D3CB56281E368D3A6E4E06EF00D5C7A2721EFBF`，三目录同名副本一致。没有哈希后缀、改名、转码或额外媒体文件。
10. 管理员 Chrome 总览当时读到启用目录3、VERIFIED 21、0 待处理失败、3 条日志（含 noop 验证行）等真实数据；随后在 UI 删除 noop 日志，App 仍绿色，详见第3节。

## 5. 未验证边界 / 如实说明

- 没有在 realme Android 16 真机上重新做第四阶段联网：该手机在阶段开始时已断开。真机之前的第三阶段 UI/安装结果有效；第四阶段真实联网在 Windows + API37 模拟器完成。Android 17 权限修复仅在该模拟器的真实系统弹窗/授权/续接动作上验证；其他厂商/旧系统的权限行为未实测。
- 未对真实后端做万项相册、十万级日志、数十 GB 文件、持续弱网、真实写满整块磁盘的压力测试；已做 29 个自动化故障/恢复用例以及真实 9 MiB+视频三片、三目录上传。内存设计为受控分片/流式，不承诺具体吞吐。
- 未在真实 App UI 上对该真实后端重放：三目录中一个目录离线导致的部分失败、管理员取消当前补齐、重启后断点续传（这些由后端自动测试+真实文件系统/真实 HTTP 覆盖）；App 之前用临时验收桩做过暂停/继续、补齐、离线 UI 验证，但桩不在仓库。
- 未验证非 Windows 文件系统（ext4/APFS/网络挂载/可移动 exFAT）、硬链接不可用的真实设备行为仅由探针/代码路径覆盖；Windows NTFS 路径已验证。真实写满盘、权限 ACL 变化未做物理级注入（通过目标根目录离线/文件篡改/源丢失等真实故障注入覆盖逻辑）。
- 未进行 TLS/HTTPS、反向代理、多实例/集群、多用户/多设备、远程删除、云端存储、端到端加密；当前交付是局域网可信环境、单后端实例、debug APK。
- 用户日志永久性的边界是产品无自动清理；数据库备份、磁盘耗尽及管理员手动删除不在“永久”保证之外。管理员删除是物理删除，无回收站。

## 6. 运行时和进程清理

- 验收使用临时数据目录（系统临时目录下 `imageback-live-phase4`，不属于仓库交付数据）；真实 Windows 登录口令/客户端令牌均为一次性验收凭据，无写入源码/README/日志。
- 验收结束已关闭临时后端（确认端口 8799 不再监听）、通过 `adb emu kill` 关闭模拟器（`adb devices` 为空），无遗留后台任务。

## 7. 后续真机补充（realme RMX3888）

模拟器验收之后，在同仓真实后端上追加了 realme RMX3888（Android 16 / API 36）真机 50 张照片联调：按数量 50 实际处理 50 张图片、50 个上传会话/63 个分片、总计 107,644,341 B、日志 success=50、单目标 50/50 VERIFIED；手机原始文件和服务端正式副本 50/50 SHA-256 一致。真机核验还发现 Worker 直接终态时 staging 残留 50 个文件，已在 `finalizeOperationInTx` 补上提交后清理队列并强化 `upload-flow.test.ts`（当时 25 个测试全通过；2026-12-20 增量后为 29 个）。完整记录见 [REAL_DEVICE_VERIFICATION.md](REAL_DEVICE_VERIFICATION.md)。

## 8. 2026-12-20 增量：图集别名合并与逐张校验

- `npm run verify` 通过：严格类型检查、构建成功，**11 个测试文件、29 个测试全部通过**（新增 `album-migration.test.ts` 3 项、`upload-progress.test.ts` 1 项；`protocol-edge.test.ts` 的大小写冲突用例改为合并与防覆盖验证）。
- 新请求中 `Camera`/`camera`/`CAMERA` 归到稳定 `albums` 身份及规范显示名，预存小写目录时直接复用；后续任务不再出现同名异大小写文件夹，同图集同原始文件名但字节不同仍拒绝覆盖。
- 上传进度测试在隔离临时目录中真实执行：两目标、三项任务只上传第1项；第1项先 `DONE`、2/2 绿色并落盘，后两项仍 `WAITING_UPLOAD`、操作非终态；第2项同样验证后才轮到第3项。
- 在真实运行库的停机副本上先演练 v1→v2：完整性 `ok`、外键违规 0；随后备份整个 `data/`（373 文件、850,866,927 B；DB 与抽样暂存 SHA-256 一致，备份位于仓库外 `C:\Apps\DeepSeek\backups\image_back-pre-v2-20261220-104715`）并升级真实库。
- 真实库升级后：schema v2；5 个图集身份；一组大小写别名由 6+369 条合并为同一规范图集的 375 条媒体；总计 media632、replica632、operations6、logs6、upload_sessions632 不变；263 个 `VERIFIED`、369 个旧 `ALBUM_NAME_COLLISION` `FAILED` 保留；369 个 staging 文件、263 个目标正式文件保持不变；`PRAGMA integrity_check=ok`、外键违规 0。
- 升级不自动重试旧失败项；用户在 App 对旧任务点“重试未完成项”时才创建新任务/日志，复用既有 staging 和已落盘文件。新后端已恢复运行并监听 `0.0.0.0:8787`，重启日志显示 `server.listening`，没有启动新的上传或补齐。

## 9. 2026-12-21 在线图库只读后端：缩略图、Range 流与真实 App 联调

### 9.1 最终验证结果

最终在 `backEnd/` 执行：

```powershell
npm run verify
```

- `npm run typecheck`：严格 TypeScript（src+test）0 错误。
- `npm run build`：`tsc -p tsconfig.build.json` → `dist/` 成功；真实进程 `node dist/server.js` 运行的即最终代码。
- `npm test`：**12 个测试文件、39 个测试全部通过，0 failure / 0 skipped**。此前 29 项全部保留；新增 `test/library.test.ts` **10 项**。
- 新增依赖固定为 `sharp 0.35.6`、`@ffmpeg-installer/ffmpeg 1.1.0`；`package-lock.json` 已更新。`test/fixtures/tiny-h264.mp4` 为测试用真实 H.264 夹具 4,911 字节。
- 最终 Android debug APK 为 1.3 (4)，25,296,898 字节，SHA-256 `A05AA9D18E08D5C807EB27E1B9AC223164254C16CD67D1D5CAD8C9A1BDE4C95A`；App 侧 12 套件/52 测试通过，详见 [App 验证第 11 节](../../phoneApp/docs/VERIFICATION.md)。

### 9.2 新增自动化覆盖（真实 SQLite、真实目标文件与真实 HTTP）

| 测试 | 覆盖重点 |
|---|---|
| 认证目录与原件/缩略图 | 两个启用目标、真实 JPEG（Sharp 生成 96×64）+ 真实 H.264 MP4；规范图集/媒体 DTO 字段、计数、大小、SHA、稳定 ID/封面；Bearer 目录/缩略图/content/HEAD；管理员 Cookie 不替代；无令牌/错令牌不泄漏 ETag 或目标路径；完整 200/HEAD 头、开放/闭合/后缀 Range 与 If-Range 强 ETag匹配/失效、未知 range unit 忽略、416包络与 `Content-Range: bytes */size`；Sharp 输出 WEBP、FFmpeg 输出 JPEG；缓存只在私有 dataDir、二次命中不变；查看前后 DB 全表与目标树字节摘要完全相同。 |
| 实时资格、多目标回退与只读 | 未登记的 manual 文件不计；删 A 目标正式文件仍从 B 的可读 VERIFIED 副本读取且 DB 仍 VERIFIED；停用但未移除的 B 仍可读；管理员移除 B 配置后停止使用（文件仍在且实际未删）；旧缩略图不能使失去来源的媒体继续可见；`LIBRARY_MEDIA_UNAVAILABLE`/`LIBRARY_ALBUM_UNAVAILABLE`；所有读取不改副本状态。 |
| 规范名聚合与游标 | `Gamma/Alpha/Beta/ALPHA` 合成一个 Alpha（2 项）且仍只一个 `albums(alpha)`/2 个 media；图集与媒体 keyset 分页；删除已返回的边界项后旧游标继续不重不漏；单页末页 seq；非法/宿主机路径/错类型/错绑定游标/limit 422；根不存在图集 404。 |
| 缩略图非致命 | 已验证的文本垃圾伪装 JPG/MP4：缩略图 404 `THUMBNAIL_UNAVAILABLE`，目录计数仍 2，原字节 content 仍 200；副本仍 VERIFIED；无异常/目标路径泄漏。 |
| 范围/流中变化 | 在拿到已打开句柄后同长度改写：部分 Range 的内部流 `completed=false` 且客户端收到字节少于 Content-Length；另一项用真实 TCP HTTP（非 inject）200,000 字节，在 VERIFIED 后等长改写文件，完整 GET 返回 200 头、收到字节严格小于 200,000、`res.complete=false`、未触发正常 `end`，实际文件保持篡改后内容未被服务端修复/覆盖。 |
| 缓存有界 | `IMAGEBACK_THUMBNAIL_CACHE_MB=1` + 9 张 512×512 随机噪声 JPEG 各生成 >100 KB WebP；总缓存最终 ≤1 MiB 且文件数少于9，证明确实按 mtime LRU 淘汰，而非只声明上限。 |
| 基础设施失败不伪装空库 | 上传后把唯一目标根目录改名并放入同名普通文件：albums/媒体目录/content/thumbnail 全部 **503 TARGET_UNAVAILABLE retryable=true**；恢复目录后无需重启/不重扫即回到列表且原内容 200。另把根目录直接改名移走（ENOENT）也断言 albums 503 可重试并恢复。 |
| 目录替换逃逸拒绝 | 把真实 `Linked` 目录改名留存，在原路径创建指向目标外同名文件的 NTFS junction：albums 为成功空列表，媒体 content 404；移除 junction 并恢复真实目录后目录重新可见。 |
| moov-at-end 视频真实缩略图 | 测试运行时用自带 FFmpeg 生成 1280×720、8s、H.264、CRF8、约6.8MB 非 faststart MP4；断言顶层 `moov` 偏移大于 `mdat`（索引在 EOF），经真实上传复制/VERIFIED 后缩略图 200 JPEG >1KB，私有 work 目录清空，原 content 仍逐字节等于输入。 |

### 9.3 只读实现与审查中修好的问题

- 新增 `src/library-service.ts`、`library-http.ts`、`library-thumbnails.ts`，接入 `http.ts`/`runtime.ts`，错误码加入 `LIBRARY_*`/`RANGE_NOT_SATISFIABLE`/`THUMBNAIL_UNAVAILABLE`。没有新增业务表/数据库迁移；`albums/media/replicas/backup_targets` 只 SELECT，派生缩略图只写 `data/derived/thumbnails`。
- **流校验假成功（高）**：只读审查用真实 TCP 发现原先每块立刻发出、末尾仅 destroy stream，声明 Content-Length 的客户端已收满 N 字节会认为完整成功。已改为 verifier 暂扣最新 64 KiB 块，`flush` 核验计数/身份和完整 SHA 成功才发出；失败时 pipeline 销毁输出且路由 `reply.raw.destroy()`。新增真实 TCP 断言字节不足、未正常 end、`res.complete=false`。
- **缩略图按路径重开（高）**：原实现只校验句柄，Sharp/FFmpeg 却按路径重开，有替换/逃逸窗口。图片已改为从同一已校验 `FileHandle` 的 ReadStream 喂给 Sharp 的 input-less pipeline；视频把该句柄原始字节复制到私有随机临时快照（`derived/thumbnail-work`），FFmpeg 只接收服务端临时路径（协议仅 file），成功/失败都立即删除；生成后再次 fstat 核验原句柄身份。解码器不接收用户路径，也不把临时快照当缓存或在线来源。二次只读复核发现最初 stdin pipe 方案会让 moov-at-end 的正常手机视频缩略图失败，已用上述可寻址快照修正并加 6.8MB 非 faststart 真实 H.264 回归（先断言 moov 偏移在 mdat 之后、`moov atom` 位于 EOF，再上传/生成 JPEG，最后确认临时目录为空）；全部测试通过。
- **基础 I/O 错误被吞成空库（中）**：区分“文件消失/非普通/大小不符（资格失败）”与 EACCES/EIO/EMFILE/卷失效等基础设施错误；无任何可看项且出现后者时返回可重试 503，部分仍可读则相对其快照展示。增加目标根故障回归。
- **打开前后路径 TOCTOU（中）**：打开后追加 realpath 仍在该目标根和正式图集目录、当前路径 lstat 非链接且与句柄 dev/ino 一致；打开前仍保留 lstat/fstat/read probe。静态 NTFS junction 替换测试通过；恶意本地并发在打开窗口内精确换回仍无通用目录 fd 级别的完全原子保证，作为同一主机可信管理员/文件权限内的剩余风险。
- **全局 HEAD 回归（低）**：未关闭 Fastify 全局自动 HEAD；只对 content GET 使用 `exposeHeadRoute:false` 并显式增加 content HEAD，其余既有 GET 的 HEAD 保持，新测试覆盖 `/health` HEAD 200 与 content HEAD 长度/无体。
- **目录 HEAD 与根目录消失（二次复核）**：三个库只读元数据/缩略图 GET 也显式 `exposeHeadRoute:false`，带正确 Bearer 的 HEAD 为 404（只有 content 可 HEAD），`/health` 自动 HEAD 保留；目标根 `realpath/stat/readdir` 的 ENOENT/ENOTDIR 等所有根级失败一律视为基础设施不可用，根被移走/卸载时返回可重试 503 而不是成功空库，新增“目录直接移走”和“普通文件占位”两种故障测试。一个目标失败而另一健康目标仍有可读媒体时采用文档中的保守子集降级（展示已确认可读项），不是把整个图库宣告为空。
- **其它**：未知 Range unit 按 RFC 忽略（bytes 的非法语法仍416）；缓存首次计量竞态导致重复计数已修为首个生成前测量、之后按任务记账；缓存读取加独立有界信号量，等待队列有超时，避免大量并发命中/等待无界。并发/队列/恶意解码极端规模仍未压测（见边界）。

### 9.4 真实正式后端 + Android 37 模拟器端到端

- 说明：本节完整模拟器联调使用当轮正式后端构建；随后二次只读复核又修了“moov-at-end 视频缩略图需可寻址临时快照”“三个元数据/缩略图 HEAD 必须404”“目标根ENOENT应503”三处，最终后端以 39 项自动化测试（含 6.8MB 非 faststart 真实 H.264 与根移走故障）复验，没有再重复一遍完整 App 模拟器流程。下面的 UI/保存/哈希/绿色结果仍是同一契约与同一最终 App 1.3 (4) 的真实记录，最终后端增量由自动化覆盖。
- 环境为 Windows + API37 AVD，**隔离临时** `data/`（不打开仓库运行库/用户生产库），两个真实临时目标、最终 `dist/server.js`、端口 8798。通过正式上传 API 真正写入 2 张 JPEG（31,887 / 48,583 B）和 1 段 H.264 MP4（5,800,284 B，8秒 1280×720）；`media=3、replicas=6、VERIFIED=6、operations=1、backup_logs=1、upload_sessions=3`、staging 空。**不是临时契约服务或 mock**。
- 最终 App 从清数据重新配置 `10.0.2.2:8798` 与一次性客户端令牌：目录显示“Library E2E、3 项、图片2·视频1、5.6MB”。清空后端 derived 与 App 在线缓存后，最终后端真实生成 2 个 WebP+1 个 JPEG（来自 JPEG 与 FFmpeg抽帧），App 三列网格与视频帧正常。
- App 图片预览实际 `GET content` 200 并显示原图；视频 ExoPlayer 实际播放到 3.56s 画面；拖至末尾显示 8/8 时 trace 对 content 返回 **206**。最终进程直接 TCP 复核 HEAD/200、Range100-199→206 与 `Content-Range`、越界→416、强 ETag/no-store、未认证401。
- 单项：保存 `e2e-harbor.jpg` → Room `COMPLETED/SAVED`、received31887、MediaStore id40、`Pictures/Library E2E/`、文件 SHA-256 与正式记录一致。
- 整本：在真实后端首次发现 App 1.2 游标缺陷（`nextCursor=null` 首页被误判未前进）；App 修为只拒绝重复非空游标并升1.3(4)，加4项测试。最终确认清单3项(2图1视频)5.6MB，保存结果 **2 项新保存+1项已存在**；Room 视频id43、sunrise图id44、harbor已存在id40；系统路径 `Movies/Library E2E/…mp4`、`Pictures/Library E2E/…jpg`；拉回视频与sunrise SHA-256均与真实后端记录匹配，无 ZIP。
- 本地图集自动出现 `Library E2E` 3项，打开后自动 `POST /api/v1/media/status` 200，三项最终绿色 **已备份 2/2**（两个目标都VERIFIED）。最终后端状态仍为上面的一组计数，没有因目录/缩略图/播放/保存新增 operation/upload/log；保存没有写服务器状态。
- 证据截图：[真实后端在线网格](../../phoneApp/docs/screenshots/24-real-backend-online-grid.png)、[整本保存结果](../../phoneApp/docs/screenshots/25-real-backend-batch-saved.png)、[恢复后本地绿态](../../phoneApp/docs/screenshots/26-real-backend-restored-green.png)、[真实后端原图预览](../../phoneApp/docs/screenshots/27-real-backend-image-preview.png)。详细过程见 [App 验证第 11 节](../../phoneApp/docs/VERIFICATION.md)。

### 9.5 未验证边界与清理

- 上述为 **Windows + Android 37 模拟器**最终验证；未在实体手机、其他 Android/OEM 版本验收，不声称全部 AC-22～AC-32 或全机型完成。未重跑用户生产数据的在线浏览；隔离真实后端联调不等同生产部署。
- 没有做万项/十万级媒体与数十 GB 视频压测；没有对真实 EACCES/EMFILE/断卷全部物理注入（以目标根故障、目录替换、等长篡改、损坏媒体等测试覆盖逻辑）；没有验证所有图片/视频容器、HEIC/AVIF、异常媒体资源上限、持续恶意解码。`@ffmpeg-installer/ffmpeg 1.1.0` 为较旧 LGPL 构建，可 `IMAGEBACK_FFMPEG_PATH` 换受维护版本；详细安全/性能边界见 README 第8节。
- 未在 UI 注入整本保存取消/进程强杀/磁盘不足/同名异内容冲突；App 的恢复状态机/JVM测试与后端Range/416/流失败测试分别覆盖，仍是后续真机与规模验证项。
- 验收结束关闭临时后端（8798）和 AVD；临时 `%TEMP%/imageback-library-e2e` 数据、目标、日志、生成媒体、拉取 Room 副本均未写入仓库；仓库只保留源码/测试/文档/截图与本地构建 APK。

## 10. 2026-12-21 真机反馈：HEVC HEIF/HEIC 缩略图修复

### 10.1 真机现象与根因

- 用户在已配置正式后端的 **realme RMX3888（Android 16）** 上反馈：`comment` 图集内多张图片缩略图只显示图片占位，`Camera` 也有少数图片一样，但点进预览可以正常看原图。App 当时是 1.3 (4)，后端是 8787 上的正式数据目录，不是临时服务。
- 只读统计生产诊断的 `library.thumbnail_failed`：114 次失败归并为 **31 个不同 mediaId**，恰好是 `comment` 的 **29 张**（声明 `image/png`）与 `Camera` 的 **2 张**（声明 `image/heic`），没有其他图集/类型失败。按已生成缓存键逐项核对，修复前这 31 项均无 WebP 缓存；其余已访问的 JPEG 等图片有 300 个 WebP / 55 个 JPEG 视频缩略图。不是 Bearer、Coil 缓存、URL 或文件资格问题。
- 用已校验副本的只读字节复现：这 29 个 `.png` 与 2 个 `.heic` 的实际容器全是 **HEVC 压缩的 HEIF/HEIC**，Sharp `metadata()` 可以读出容器，但解码报“HEVC compression not built in / 需要 libde265”。comment 的真实原因是生产/分享工具把 HEIC 内容命名为 `.png` 并声明 `image/png`；App 原图由 Android 系统解码所以能显示。npm 自带旧 FFmpeg 不能识别 HEIF 容器，单独换 FFmpeg 输入并不能修复。
- 新增正式依赖 `heic-decode 2.1.0`（ISC，依赖 `libheif-js`，实际解码包为 LGPL-3.0；`package-lock.json` 锁定）。用真实 31 个失败文件做只读解码试验，31/31 得到 RGBA 像素，尺寸与 Sharp 容器元数据一致；其中最大的 3.5 MB HEIC 在单进程顺序试验中约 1.17 s，全部 31 个顺序累计约 6.3 s（不是正式 Worker 并发基准）。

### 10.2 实现与资源边界

- `src/library-thumbnails.ts` 在 `renderImage` 从**同一已校验 FileHandle** 读取前 64 字节判断 `ftyp` 与实际品牌，不信任扩展名、客户端 MIME 或数据库 MIME。HEIC/HEVC 分支从同一句柄复制经过资格验证的完整字节；Sharp 对这份字节先只读容器元数据，核对压缩为 `hevc`、像素不超过 50 MP、输入不超过 64 MiB，再交新 Worker 解码；RGBA 回主线程后仍用 Sharp 限到长边 512 px、不放大、WebP quality 76、不写元数据。普通格式继续走原有 Sharp 流式解码。所有返回内容仍由原 `file.handle.stat` 做生成后身份复核，调用方的当前可读性校验、强 ETag/Range、内容只读和缓存 LRU 口径不变。
- `src/heic-worker.ts` 是每次查询独立的 Worker（默认生成并发仍为 2）。`heic-decode` 的解码主要为同步 CPU，不能放 HTTP 主线程；Worker 只收到已验证字节的副本，不接收任何用户可见路径。Worker 成功转移 RGBA 后由主线程终止释放 WASM 内存；失败只返回固定类别，不回传可能带元数据/路径的原始解码异常。超时/启动失败/解码失败/尺寸非法映射为固定 `errorCode` 的 `THUMBNAIL_UNAVAILABLE`，负缓存和原文件可用性不变。
- `src/heic-decode.d.ts` 提供最小类型声明；`tsconfig.build.json` 会把 Worker 编到 `dist/heic-worker.js`。测试直接执行 `.ts` 时由 Node 24 的 erasable TypeScript 支持启动同一 Worker；不依赖系统 libheif、Admin 页面或新环境变量。HEIC 分支不写 `thumbnail-work` 快照（只有视频仍用私有快照）；Worker/WASM 的内存释放依赖成功/失败/超时后的 terminate，本实现每次一用避免常驻池持有 WASM 堆。
- 边界：HEIC 50 MP 是独立的更保守上限（RGBA 每张最多约 200 MiB，另加压缩输入/Worker/WASM 内存；两路并发可能数百 MiB）；大于 50 MP、64 MiB、非 HEVC 的 HEIF、异常/恶意 HEIF 未做兼容及压力保证，会回退 404 不影响原文件。未测 48/50 MP 手机、所有厂商 HEIC 变体或持续并发攻击；不是把“支持 HEIC 缩略图”写成所有图片格式全部验收。

### 10.3 自动化回归

- `npm run verify`：严格 typecheck、构建通过；**12 个测试文件、40 个测试全部通过，0 failure / 0 skipped**。此前 39 项全部保留，`test/library.test.ts` 由 10 增至 **11 项**。
- 新测试夹具 `test/fixtures/example-heic.heic`（718,114 字节）来自 libheif v1.19.7 `examples/example.heic`，随附上游 `examples/COPYING` 的 MIT 许可；夹具是实际 `mif1` 主品牌、兼容品牌含 `heic`、HEVC 压缩、1280×854 图片，不是改后缀的 JPEG。
- 测试用同一真实 HEIC 字节分别以 `comment_camera_export.png / image/png` 和 `IMG_real_camera.heic / image/heic` 经正式上传/复制/VERIFIED；两项目录 MIME 仍如实返回客户端声明，不靠改数据库 MIME 或改名来“修复”。两项 `GET thumbnail` 均 200 WebP、512×342、无 alpha；缩略图由 Worker 从验证字节派生，原 `GET content` 与 HEIC 输入逐字节一致，整库 DB 指纹/目标树摘要未变，`thumbnail-work` 无残留（HEIC 不创建快照）。现有损坏图片 `THUMBNAIL_UNAVAILABLE`、缓存 LRU、非 faststart 视频抽帧、流篡改中止、目录逃逸、503 等 39 项回归全部保留。
- 最终后端（含 HEIC 50 MP/64 MiB 上限）重新构建并加载到正式 8787 进程；App 最终 1.4 (5) 重新安装。此后真机重新进入 comment 和 Camera，新请求无 `library.thumbnail_failed`；对原 31 个失败媒体逐项计算当前 cache key **31/31 WebP 已存在**，`thumbnail-work` 为空。此验证读用户真实数据与私有派生缓存，不改动用户备份状态、目标文件或手机已保存文件；不在仓库提交含私人相册/原名的截图。

### 10.4 未验证边界

- 本轮只验证了 `comment` 的 29 张（伪 PNG/HEIC）和 `Camera` 的 2 张 HEIC 的真实缩略图修复，以及真机 App 的日志页展示；没有对其余全部 4,000+ 生产图片/视频逐个解码，也没有做 HEIC 大尺寸/并发压力。最大 50 MP/64 MiB 是防护边界不是实测兼容承诺。
- 没有重新执行一次新上传、新保存、取消保存或失败重试的真机 UI 流程；本轮只通过 ADB 打开图集/读取已有保存记录，后端只重启加载新构建并让 App 读取派生缩略图。手机保存日志的映射、排序和失败/取消文案由 App JVM 测试覆盖，删除/重试的最终真机交互边界见 App 验证第 12 节。
