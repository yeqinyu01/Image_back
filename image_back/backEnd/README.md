# ImageBack 后端（第四阶段）

这是 `phoneApp` 已编码 v1 接口的**真实后端实现**：Node.js 24、TypeScript、Fastify、Node 内置 SQLite（WAL）、本机文件系统。它不是验收桩，也不在仓库里依赖任何模拟后端。

> **在线图库后端已实现并完成真实联调（2026-12-21）：** 正式后端已按 [App 侧契约第 10 节](../phoneApp/docs/API_CONTRACT.md)提供 `/api/v1/library` 图集/媒体目录、认证缩略图、原文件 GET/HEAD、强 ETag、Range/If-Range 与可重试错误。只读视图从现有 `albums/media/replicas/backup_targets` 与实时可读的 VERIFIED 正式副本派生，不新增数据库表、不改备份状态机。1.3 (4) 已在 Android 37 模拟器连接隔离数据目录的真实后端完成浏览/保存主链路；随后在 realme RMX3888 真机反馈中定位并修复了 HEVC 编码 HEIF/HEIC（包括扩展名为 `.png` 的 comment 图片）缩略图失败，最终 debug APK 为 **1.4 (5)**。实现与验证详见[验证记录第 9、10 节](docs/VERIFICATION.md)。
>
> **2026-12-23 补齐性能与响应性修复：** 补齐调度由“每 250 ms 全量扫任务项并逐条 SELECT”改为事件驱动的增量状态更新，仅启动、计划/目录变化、新上传或重试恢复时做一次 SQL 集合对账；复制队列优先新上传/复核并至少留 1 个槽位给前台任务；在线图库固定读取第一个未移除备份目录，其他目录只作并行备份镜像。本机真实积压数据上验证到冷启动后从约 **1.85 MiB/s → 234 MiB/s**、`/health` p50 **约 520 ms → 14 ms**，详情见[验证记录第 11 节](docs/VERIFICATION.md)。
>
> **2026-12-23 晚再修复“补齐时在线图库很慢/像是断连”：** 旧在线目录每页都对首选目录的整库文件逐个 `open/fstat/realpath/read`，同时复制 Worker 在预留槽位空等时每 100 ms 重跑高成本优先级查询，主线程 CPU 接近满载。现在目录只枚举真实目录项（普通文件/非链接、增删立即反映），只有真正取缩略图或原件才对单个文件做完整打开与流校验；复制队列用覆盖索引和事件唤醒，失败提示只在失败集合变化时聚合。本机同一补齐积压下在线目录/相册读取由约 **600/425 ms → 50/39 ms**，补齐期间 `/health` 平均约 **116 ms → 22 ms**，补齐速率也由约 **13 MiB/s → 200+ MiB/s**；实测证据与安全边界见[验证记录第 13 节](docs/VERIFICATION.md)。

核心链路为：

```text
Android App ──一次原文件（4 MiB 顺序分片）──▶ staging
                                             │ 整文件 SHA-256 + 大小核对
                                             ▼
                          SQLite 事务：媒体 + 任务项 + 各目录副本意图
                                             │
                         复制 Worker（全局/单媒体并发有界）
                           ├─ 启用目录 A：独立暂存 → fsync → SHA-256 → 无覆盖原子转正 → 校验记录
                           ├─ 启用目录 B：…
                           └─ 启用目录 C：失败只影响 C，其他成功保留
                                             │
                         全部任务项终态 ↔ 同一事务生成永久用户日志
```

## 1. 快速开始

运行要求：**Node.js 24 或更高**。本机验证版本为 Node.js 24.19.0（Windows 10 x64）。

```powershell
cd C:\Apps\DeepSeek\workspace\image_back\backEnd
npm install
npm run build
npm start
```

默认首次启动只监听 `127.0.0.1:8787`，数据在 `backEnd/data/`。控制台会打印只显示一次的管理员设置码：

```text
ImageBack backend 1.0.0 (API v1) is listening on http://127.0.0.1:8787
=== ADMIN SETUP CODE (one-time; shown only on console) ===
    XXXX-XXXX-XXXX
==========================================================
```

1. 本机浏览器地址栏**输入** <http://127.0.0.1:8787/admin>（端口按控制台上方实际输出）。**不要直接双击 `admin.html`**：`file://` 本地文件无法调用后端 API，会显示“无法连接后端服务”。同时要一直保留运行 `npm start` 的 CMD 窗口。
2. 输入控制台一次性设置码，并设置至少 10 个字符的管理员口令。
3. 在“备份目录”添加至少一个**已存在、可写、支持同卷硬链接原子提交**的服务器绝对路径。后端会实际写入探针、回读、验证不覆盖能力；目标根目录不能重复、互相包含，也不能包含后端的 `data/` 或位于其中。
4. 在“客户端令牌”生成/轮换令牌。明文只显示一次，数据库只存 SHA-256。
5. 如手机要连接，在“服务器与存储”把**监听地址**改为 `0.0.0.0`（或服务器的局域网 IPv4），端口默认 `8787`（可改），保存后**重启后端**。首次从局域网访问时操作系统防火墙需允许对应端口的入站连接。
6. App 设置里填写服务器的**局域网 IPv4/域名和端口**，不要填 `0.0.0.0`；粘贴刚生成的访问令牌，点“测试连接”再“验证并保存”。

临时覆盖监听地址/端口（不改数据库，适合排障）：

```powershell
npm start -- --host 0.0.0.0 --port 8787
# 或
npm start -- --data-dir D:\ImageBackData --host 192.168.1.20 --port 8787
```

完整 CLI：`--data-dir`、`--host`、`--port`、`--setup-code`、`--help`。临时覆盖后，管理页里的“已保存”和“当前监听”可能不同，会提示重启；要继续使用保存值，正常重启且不要再传覆盖参数。

环境变量：`IMAGEBACK_DATA_DIR`、`IMAGEBACK_HOST`、`IMAGEBACK_PORT`、`IMAGEBACK_SETUP_CODE`（仅未配置管理员时有效）、`IMAGEBACK_DIAG_LEVEL`（`info` 默认）、`IMAGEBACK_TRACE_REQUESTS=1`（可选 HTTP 方法/路由/状态/远端地址访问摘要，不记录请求头、令牌或正文）。正常生产建议不开启 trace。

在线缩略图可选配置：`IMAGEBACK_THUMBNAIL_CACHE_MB`（默认 256，范围 1～16384）、`IMAGEBACK_THUMBNAIL_CONCURRENCY`（生成并发，默认 2，范围 1～8）、`IMAGEBACK_THUMBNAIL_READ_CONCURRENCY`（缓存读取并发，默认 8，范围 1～32）、`IMAGEBACK_THUMBNAIL_TIMEOUT_MS`（单次生成/排队超时，默认 15000）、`IMAGEBACK_FFMPEG_PATH`（可指定较新的 FFmpeg 可执行文件覆盖 npm 自带版本）。管理员页面目前不暴露这些环境选项。

## 2. 交付内容

| 路径 | 说明 |
|---|---|
| `src/` | TypeScript 源码：协议校验、业务服务、Worker、管理员、HTTP |
| `dist/` | `npm run build` 编译产物；`npm start` 直接运行 |
| `admin.html` | 唯一样式/脚本全部内联的管理员 HTML（约 68 KB，无 CDN、无前端构建链） |
| `scripts/live-api-smoke.mjs` | 可重复的真实 TCP/HTTP 联调脚本：真实分片上传、复制、校验、复核、日志 |
| `scripts/admin-ui-smoke.mjs` | 可选的真实浏览器管理页冒烟（使用本机 Chrome/Edge + `playwright-core`，无浏览器下载） |
| `scripts/reset-admin.mjs` | 本机管理员口令遗忘重置工具 |
| `test/` | 46 个 Vitest 自动化用例（真实 SQLite、真实临时目标目录、真实字节；含在线图库 12 项、后台补齐不得饿死前台上传 1 项、异常收尾、删除补齐疑惑及重新上传恢复） |
| `docs/VERIFICATION.md` | 本阶段验证记录、修复和边界 |
| `docs/REAL_DEVICE_VERIFICATION.md` | realme RMX3888 真机记录：50 张照片实测、staging 清理修复、在线 HEIC 缩略图与保存日志修复 |
| `docs/OPERATIONS.md` | 部署、运维、故障排查、重置与升级 |
| `docs/ADMIN_API.md` | 管理员 HTTP 接口与错误约定 |
| `docs/screenshots/` | 真实浏览器管理页截图 |

后端新增依赖 `sharp 0.35.6`（图片 WebP 缩略图，按 EXIF 自动摆正、不放大、默认剥离元数据）、`@ffmpeg-installer/ffmpeg 1.1.0`（npm 分平台捆绑 FFmpeg 可执行文件，抽取早期视频帧为 JPEG）和 `heic-decode 2.1.0`（ISC，内部 `libheif-js` 为 LGPL-3.0 的 libheif WASM；补足 Sharp 预构建在 Windows 上缺失的 HEVC HEIF 解码）；`npm install` 后在 `backEnd/node_modules` 内自包含，不需要另装系统解码器。

## 3. 数据与目录

```text
backEnd/
├── admin.html
├── data/                         # 默认运行数据；可用 --data-dir 改到别处
│   ├── app.db (+ -wal, -shm)    # SQLite 权威状态和永久用户日志
│   ├── staging/<uploadId>.part  # 未完成/待复制的原始字节暂存
│   └── diagnostics/service.log* # 开发者 JSON 诊断，按大小轮转，独立于用户日志
└── dist/                         # 编译后的服务

<备份目标根目录>/
├── .imageback/tmp/<hash>.part    # 同卷暂存；正式文件名下永远没有半成品
└── <图集名>/<原始文件名>          # 正式副本：原字节、原名、无哈希后缀
```

`data/` 不属于任何备份目标，目标根目录与 `data/`（或其祖先/子目录）重叠会被拒绝。`.imageback` 是保留目录，不能作为图集名；正常不带点的用户图集不会和它混在一起。

正式提交使用**同一目标卷上的硬链接**：临时文件和正式名指向同一个已经 `fsync`、大小和完整 SHA-256 都匹配的 inode。目标已存在时链接失败（`EEXIST`），绝不替换。不支持硬链接的文件系统（如部分 FAT/exFAT、某些网络共享）无法添加为有效目标，这是技术设计的明确能力要求，不静默降级到有覆盖风险的 rename。

## 4. 核心行为口径

### 4.1 无损、成功与两色

- App 上传的原始字节直接写入 staging；后端不改名、不压缩、不转码、不删 EXIF/元数据、不追加哈希。
- 分片长度/`X-Chunk-SHA256`/连续序号/Fastify `application/octet-stream` 原始请求体均校验。每片先写入暂存并 `fsync`，再在一个 SQLite 事务里推进分片账本和 `received_bytes/next_chunk`。
- 同一片同摘要重发幂等返回；同序号不同摘要拒绝且不覆盖已确认片。序号、长度、摘要任一错误都返回 `CHUNK_REJECTED`，不推进进度。
- `complete` 流式重算**整文件** SHA-256 并核对大小；失败返回 `422 HASH_MISMATCH`，会话 `FAILED`，操作项 `DOUBTFUL`，**不创建 media/replicas/正式文件**。成功提交前不会把会话置为 `COMPLETED`；`complete` 重试幂等。
- 每个启用目标独立副本行（`PENDING/COPYING/VERIFIED/FAILED`）。只有正式文件存在、复制字节数/整文件摘要等于媒体声明、且数据库提交 `VERIFIED` 后才计入 k/n。
- 状态聚合只按**当前启用且未移除**的目标：`n≥1 && k=n` → `green`；`k<n` → `blue`；`n=0` → `unavailable`。从未上传的已知本地指纹返回 `blue, k=0, mediaId=null`，不会因为“服务器没记录”而当作成功或未知占位。
- **图集按身份合并**：名称经 Unicode 规范化和大小写折叠后相同的图集（例如 `Pictures`、`pictures`、`PICTURES`，以及常见的 Unicode 大小写/组合等价形式）属于同一个图集。首次登记时的拼写是持久化规范名；后续别名任务的操作、项和上传会话统一归到该规范名，复用同一 `media` 命名空间和同一个目标文件夹。目标端若已存在近似大小写的实际目录，直接复用其现有名称和内容，不改名、不删除，也不创建第二个副本夹。原文件名和原字节仍不改名、不压缩。
- 合并后的同一图集内，同名但不同大小/摘要是 `NAME_CONTENT_CONFLICT`：不覆盖、不改名、不创建 success 副本；状态查询对该新指纹返回 `conflict=true, blue, k=0`，日志有疑惑列原名和原因。任意图集别名查询状态都解析到同一个规范媒体记录。
- 日志 `successCount` 只计本次操作里**所有启用目标均 `VERIFIED`、且至少一个副本由本次操作实际校验完成**的媒体。部分完成/失败/冲突不计成功；全为 `noop` 的重复提交成功数为 0，只提示“无需重复写入”。有疑惑仅含 `{name, reason}`，其他提示仅在 `notes`；不返回哈希、大小矩阵、目录矩阵、内部错误码、宿主路径或令牌。

### 4.2 操作与重试

- `POST /api/v1/operations` 按 `Idempotency-Key` 事务内去重。同 key 重放（包括并发 8 个相同请求）返回同一个 operation；新 key 才重新解析。
- `mode=manual|by_count|retry`；后端只处理 App 已确认的当前图集快照，不跨图集重新选 n、不新增项。`ordinal` 必须等于输入顺序；输出永远按 ordinal 齐全。
- `action=upload`：新对象或没有可用已校验源/原 staging 的既有媒体；必有 `uploadSessionId`。`reuse` 只对缺失/失败启用目录登记或重试，不重写已 `VERIFIED` 的目录。`noop` 已全部校验。`conflict` 不写目标。
- 普通副本可重试的目录错误默认最多 3 次尝试（2 s 基础指数退避 + ≤25% 抖动，普通上限 30 s）；权限/空间/源缺失/IO 耗尽次数后操作终态 `PARTIAL/FAILED` 并写日志。非重试冲突立即终态。手动重试是 App 发的新 key/新操作/新日志，只重试未完成目录。
- Worker 运行在副本行租约上（数据库 `COPYING` + lease），复制/哈希不在数据库事务里。全局并发默认 4、单媒体多目录并发默认 2，可调。
- 上传完成同一张后立即提交 `media`/副本需求并唤醒 Worker；该张的所有启用目标完成复制与整文件摘要验证后，操作快照中的该项即变为 `DONE`、`verifiedCount` 增加，不等待同任务其他项上传完。App 每传完一张立即读取快照并等该项 `DONE/DOUBTFUL` 后才发下一张。
- 源优先是刚完整校验的 staging；否则按“启用目标优先、其他仍配置的已校验目标”选取实际文件。源缺失/读出错/内容不一致会撤销该源 `VERIFIED`，找下一个源；没有源时记为可重试 `NO_SOURCE`。
- 上传完成后 staging 只有在至少一个 `VERIFIED` 副本存在且操作已终态时才清理；暂停、重启、失败不会丢可恢复断点。已 `VERIFIED` 的目录不重写（重启用目录另行的复核除外，见下）。
- 既有媒体但所有已校验目录都没了且 staging 也丢失时，App 再创建操作会得到 `action=upload`，允许用新上传恢复；不会创建第二个 media 行。

### 4.3 目标启停、复核与补齐

- **停用/移除配置**只置 `enabled=0`/`removed_at`；文件、副本、历史日志都保留，只退出新任务与分母。不自动补旧文件。
- **重新启用**已有 `VERIFIED` 记录先变为 `PENDING + recheck_required`，不计数；Worker 重新读正式文件核对大小和完整摘要。相同才重新 `VERIFIED` 且不重写文件；缺失/变化则 `FAILED`（需手动重试或补齐，且不覆盖外部变动过的同名文件）。没有缺失副本的自动创建，除非正在运行旧文件补齐。
- **复核** `POST /media/{id}/verify` 是异步任务，GET 可返回 `QUEUED/RUNNING/COMPLETED`。它实际读每个启用目标的正式文件，不信缓存。缺失、内容变化或不可读会撤销该目录 `VERIFIED`；当存在未通过项时写一条 `kind=verify` 日志（`successCount=0`，有疑惑原名+可读汇总），无异常不写日志。复核不会自动用另一份覆盖被篡改的文件。
- **旧文件补齐**只从后端已有媒体/已校验副本复制，不扫描手机。`PUT /settings/backfill` 开启必须带 `startAt`；等于 `invalidatedStartAt` 返回 `409 BACKFILL_TIME_UNCHANGED`。计划 `SCHEDULED→RUNNING→COMPLETED/CANCELLED` 持久化在数据库，App 离线也按 UTC 起点执行；服务器错过起点后重启会立即继续。运行中新增/重新启用目标会在下一次扫描纳入同一计划。
- **补齐调度是增量而非全量轮询**：复制完成/失败只重算刚变化媒体的一个任务项，再用索引计数判断是否全部完成；操作项和副本缺口的维护改为 SQL 集合对账，只在启动恢复、计划开始、目录集合变化、新上传提交或验证撤销等需要重建状态的节点运行。稳态 250 ms tick 不再载入整库，也不对每个（媒体 × 目录）发一条 SELECT；持久化状态和重启恢复口径不变。
- **前台复制优先**：新上传、普通复用/重试、重新启用目录的复核优先于 `backfill` 领取；全局并发大于 1 时后台补齐最多占 `globalCopyConcurrency - 1`，至少保留 1 个空闲槽给前台。正在执行的补齐副本不抢占，达到上限的后续补齐暂缓领取。默认全局 4 时补齐最多 3 个并发，新上传可用剩余槽位继续写入备份盘1/备份盘2，不必等大视频补齐完成。
- 补齐失败在**本轮尚未收尾时**按指数退避继续尝试（上限默认 5 分钟），但不再无限保持计划生效：当所有普通待复制/正在复制的副本都已处理完，剩余缺失副本全部是已尝试且 `FAILED` 的异常项时，本轮在同一事务收尾——把每个异常项的具体图集/文件名、未完成备份目录和原因写入 `kind=backfill` 日志的“有疑惑”，停止这些项的补齐重试计划，计划置 `COMPLETED`、`enabled=0`、`invalidated_start_at=start_at`。操作状态诚实保留为 `PARTIAL`（部分成功）或 `FAILED`，异常任务项为 `DOUBTFUL`，绝不计入成功数。排查异常目录或重新上传缺失原文件后，必须选择**新的起点**再开启新一轮；修好目录不会复活已结束的旧计划。若还有 PENDING/COPYING 或从未尝试的普通文件，则不会提前结束。没有启用目录时仍保持运行并提示配置；手动关闭/管理员取消仍为 `CANCELLED`。
- 每轮运行中如出现失败，`attentionMessage` 不再只说“有 N 个副本”：它按 `图集/原始文件名` 分组，列出具体受影响文件、备份目录（`displayName`）和最近的可读失败原因。重试期间副本在 PENDING/COPYING/FAILED 间切换，只要 `attempts > 0` 且未 VERIFIED 就继续列入，数量不会因某个重试恰好正在执行而突然变小；恢复 VERIFIED 后自动移出。一次最多逐项列出 8 个文件，更多时明确显示剩余文件数，避免整盘离线时把 API/界面提示撑到数 MB。若最终只剩异常，结束日志仍逐项写入全部异常，不套用 8 项提示上限。该聚合查询较贵，现只在失败集合变化（失败、重试成功、状态对账）时刷新；首次成功不重算，因此不会在每个文件完成时扫描整份补齐任务。
- **补齐疑惑可删除且跨轮生效**：`GET /settings/backfill` 额外返回当前 `doubtful:[{mediaId, albumName, originalName, reason}]`，来自最新计划的当前 `DOUBTFUL` 项而不是永久日志。`DELETE /settings/backfill/doubtful/{mediaId}`（管理员页也可在“旧文件补齐”逐项确认删除）会写入 `backfill_exclusions` 持久排除：后续计划不再为这个媒体登记补齐项、不复用/重试其缺失副本、不计入缺口/失败数，因此不会反复生成同一个疑惑。它**只删除旧文件补齐待办**，不删除正式文件、已校验副本或历史日志；历史 `lastResult.doubtful` 保留原文，页面把当前可删除项与“历史记录”分开显示。若计划仍活动，会同时移除该任务项，防止最终日志再次写入。只有手机显式重新上传（`complete` 校验提交成功）或重新备份/重试该媒体，才把排除标记为失效并允许未来补齐；旧计划已确认删除的条目也不会因后来新增目标而重新出现在当前疑惑里。再次失败属于新计划的新疑惑，可再次删除。
- 关闭开关或管理员取消会把运行中计划 `CANCELLED`，停止后续领取任务，未完成项写有疑惑日志，已完成副本保留；取消不把本轮起点写为失效值。修改开启时间会先取消旧计划再建新计划。

### 4.4 日志永久性和删除

- `backup_logs` 是单独表，无 TTL、无自动清理、无数量滚动删除。日志由操作/补齐/复核终态与状态变化尽量同事务提交。
- `DELETE /logs/{id}`、`POST /logs/batch-delete` **只删除 `backup_logs` 行**。不更新 `operations`、`backfill_plans`、`replicas`、`media`，不动文件，不改变 `log_generated_at`。因此重启对账不会补回已删除日志。
- 唯一例外是真正的崩溃修复：`finalized_at IS NOT NULL && log_generated_at IS NULL` 时启动补生成一次日志并写标记；之后正常删除不再复活。
- 列表按 `(created_at DESC, id DESC)` keyset cursor（不透明 base64url JSON 边界）。删除/新增不会让后续页跳过或重复旧记录；无效游标 `422 INVALID_INPUT`。单次批量最多 500 个 ID，返回 `deletedIds/notFoundIds`；重复 ID 去重；不存在的单条 DELETE 返回 `404 NOT_FOUND`，App 按已不存在处理。
- 管理员 HTML 用独立会话 Cookie 也能走同一日志接口（写操作必须 `X-CSRF-Token`），不会暴露客户端令牌。

### 4.5 重启恢复

每次启动在 Worker 之前运行幂等对账：

0. 先应用 SQLite 迁移（当前 schema v5）。v2 新增 `albums(album_key, display_name, created_at, updated_at)`，把旧库中大小写近似的图集名、操作/项/上传会话归并到最早出现的拼写并登记稳定身份；若两个别名下存在相同原文件名（无论字节是否相同）则拒绝升级并完整回滚，避免在未获管理员确认时覆盖。v3 只新增 `operation_items(media_id, action, operation_id)` 覆盖索引，v4 只新增 `replicas(media_id, target_id, state)` 来源查找索引。v5 新增 `backfill_exclusions`（按媒体记录用户已删除的补齐待办、是否仍生效及确认来源计划）和 `operation_items(operation_id, state, media_id)` 当前疑惑查询索引；只增表和索引，不改旧表/旧行/文件或副本事实；旧库重开幂等，旧 `VERIFIED` 状态和文件不重写。
1. 旧 `COPYING` 租约转回可重试（重启用目录的复核回 `PENDING` 重新复核）；若有正式文件已链接但 DB 未标 `VERIFIED`，Worker 预检发现相同摘要后直接采用，不再写第二个文件。
2. 清理目标 `.imageback/tmp` 的未完成临时文件；正式文件绝不删。
3. 对每个未完成上传按分片账本对账：staging 末尾超出已提交字节的部分截断（模拟“追加了分片但未提交账本”的崩溃）；若已提交字节实际缺失/账本不连续，则会话 `FAILED`、项 `DOUBTFUL`，不会拿损坏安装成功。App 重连后从 `GET uploads/{id}` 的确认断点续传。
4. 将中断的复核 `RUNNING` 重排为 `QUEUED`；刷新未终态普通操作；补齐计划由调度继续。
5. 仅对真正缺日志的终态操作补日志；不复活已删除日志。

`scripts/reset-admin.mjs` 只删除 `admin_password` 与 `admin_sessions`；不动客户端令牌、备份状态/文件和用户日志。重启后控制台会显示新的一次性设置码。

### 4.6 在线图库只读视图、缩略图与原文件流

- 新增路由只有 `GET /api/v1/library/albums`、`GET /api/v1/library/albums/{albumId}/media`、`GET /api/v1/library/media/{mediaId}/thumbnail`、`GET/HEAD /api/v1/library/media/{mediaId}/content`。全部逐次验证现有 Client Bearer；管理员 Cookie 不能代替，错误响应沿用标准包络。在线浏览/下载不调用状态写入，不创建 operation、upload、replica 或 backup log；唯一允许的写入是私有派生缩略图缓存。
- `LibraryService` 不另建业务表或新数据库：读取 `albums` 的规范 `album_key/display_name`、`media` 的已校验元数据，以及**第一个未移除目标**上 `VERIFIED`、`verified_at` 非空、`verified_size/verified_sha256` 与媒体记录相等的副本。第一个目标按 `created_at, rowid` 升序固定；停用但未移除的目标仍是读取来源，移除后才轮到下一个。SQL 查询在数据库层就按该 `target_id` 过滤，目录、缩略图、原文件和 Range 都不会尝试第二个备份镜像，避免补齐写入造成争用或混合同一媒体不同时刻的副本。
- 在线目录（图集列表、相册媒体列表）的资格检查以**目录项**为粒度：每次请求重新 `realpath/stat` 首选目标根并核对规范路径，按规范图集身份 `lstat` 真实目录且拒绝符号链接/非目录，再 `readdir(withFileTypes)`；只有命中该目录当前确实存在、类型为普通文件且非符号链接的 `media.original_name` 才算可查看。Windows 目录项按不区分大小写匹配。缺失、被替换成目录/链接或恢复会立即反映在列表中；目标根或目录级的权限/I/O 错误按基础设施不可用处理。该快速视图不逐文件 `open`，不检查单文件权限/大小/内容；它只用于目录与计数，不把缩略图、原文件字节或备份成功作为已确认。
- 真正取缩略图或原文件时仍对那一个文件做严格检查：`lstat` 非符号链接普通文件且大小等于校验大小；实际只读打开、`fstat` 核对身份和大小、读取 1 字节探针，并在打开后再次 `realpath`/`lstat` 确认文件仍位于该目标根和正式图集目录内。某文件刚被目录项列出但随后权限丢失、大小变化或在打开窗口被替换时，缩略图/内容请求返回 `404 LIBRARY_MEDIA_UNAVAILABLE`，不切换镜像、不伪造字节。首选目录副本不合格时内容/缩略图返回该 404，无可用媒体的图集返回 `404 LIBRARY_ALBUM_UNAVAILABLE`；不回退到其他目标。这是把“每次列目录就全库逐文件读探针”的 O(整库) 成本移到真正读取单文件时支付的有意取舍。
- 若没有任何可查看项且检查过程出现权限、I/O、文件描述符耗尽、卷失效等非“消失/普通文件不合格”错误，返回 `503 TARGET_UNAVAILABLE`（`retryable=true`），不会以成功的空数组或不可恢复 404 冒充“没有照片”。只要其他来源仍可读，仍可显示其余可查看项。
- 在线图集按 `albums.album_key` 归并，名称只返回持久化的规范拼写；每个媒体只返回一次，计数来自当前首选目录仍有对应普通目录项的 VERIFIED 正式副本。封面取最新可查看图片，没有图片时取最新可查看视频。图集按稳定规范键排序；媒体按 `media.created_at`（服务端登记时间）倒序、ID 倒序稳定排序；`dateAdded` 返回该登记时间，`durationMs` 暂为 `null`，不伪造拍摄时长。分页是 keyset 不透明游标，包含图集/媒体边界且绑定图集；删除边界项后旧游标仍不重不漏，非法/错类型游标为 `422 INVALID_INPUT`，`limit` 为 1～100。`albumId` 是规范键的 SHA-256 派生不透明 URL-safe ID；`mediaId` 是已有随机 UUID，都不含文件路径。
- 原文件完整 `GET` 为 200；`Range` 支持 `bytes=start-end`、`bytes=start-`、`bytes=-suffix`（单段）。满足时 206、`Content-Range: bytes start-end/size`、准确 `Content-Length`；起始超出大小、反向、多段、后缀 0 等字节范围错误返回 416 `RANGE_NOT_SATISFIABLE` 和 `Content-Range: bytes */size`；未知 range unit 按 HTTP 规范忽略并回完整 200。`If-Range` 只对强 ETag `"<sha256>-<size>"` 精确匹配时继续范围，不匹配回完整 200。`HEAD` 返回与 GET 相同的长度/ETag/范围状态头但无响应体。原件头含 `Accept-Ranges: bytes`、`Cache-Control: private, no-store`、准确 MIME、`X-Content-Type-Options: nosniff`、`Content-Disposition` 原名（ASCII 回退 + RFC 5987）；不压缩、不转码。
- 响应使用已经打开且校验过的文件句柄流式发送，带 backpressure、64 KiB 高水位和 64 KiB 暂扣尾部。最后一个块在 `flush` 通过“实际字节数、前后身份/大小/时间、完整响应 SHA-256”检查前不交出；任一失败会中止 HTTP 连接，客户端收到的字节数小于已声明的 `Content-Length`，不会把已篡改内容当作完整 200/206。完整响应在流式发送时顺带复算整文件 SHA-256；部分 Range 只做身份/长度检查（不为此重读整文件）。响应开始后不改选其他副本；读取异常只写不含路径/令牌的诊断事件 `library.content_stream_aborted`。源文件在打开前消失或大小不符只判首选目录副本不合格，不切换到第二个备份目录；任何分支都不调用 staging 或未校验文件。
- 缩略图仅从同一已打开、已校验的正式文件句柄派生：普通图片用 Sharp/libvips 从该句柄读流解码，按 EXIF 摆正、长边最多 512 px、不放大、输出无元数据 WebP。实际文件头 `ftyp` 的 HEIC/HEIF 品牌（包括评论图片里名为 `.png`、声明 `image/png` 但内容是 HEIC 的情况）改走 `heic-decode` 的 HEVC 解码：从同一已校验句柄读取字节，Sharp 先只读容器元数据并检查压缩/像素上限，再由每次一用的 Node Worker 调 libheif-js/WASM 解出 RGBA，回到主进程仍用 Sharp 限到 512 px 无元数据 WebP。Worker 隔离了该包以同步 CPU 为主的工作，避免阻塞 HTTP 事件循环；每次成功/失败/超时都终止 Worker 释放 WASM 内存。HEIC 输入最多 64 MiB、50 MP；Worker 超时沿用缩略图超时。解码不按用户路径重开文件、不在派生目录留下 HEIC 临时快照；主线程在完成后仍用原句柄 fstat 复核身份。libvips 能直接处理的 JPEG/PNG/WebP/AVIF 等继续走 Sharp 流式路径。视频先把该句柄的原始字节流式复制到 `<dataDir>/derived/thumbnail-work/` 下的随机私有临时快照，关闭后把这份**可寻址**快照交给受控 FFmpeg 子进程并输出早期一帧 JPEG；成功后/失败/超时都立即删除快照，启动时清理超过 `max(2×timeout, 60s)` 的崩溃遗留。该临时快照不是缓存、不作为任何在线来源、不进目标/数据库，生命周期只覆盖本次派生；生成并发有界（默认2），因此临时磁盘/IO 上界约为并发数×单个视频大小。这样既不必按用户路径重开文件，也支持普通手机把 `moov` 索引放在文件尾部的非 faststart MP4/MOV。FFmpeg 参数固定、`spawn` 不经 shell、协议白名单仅 `file`，设置 64 KiB stderr/4 MiB 输出/15 s 超时上限；生成完成后再核对原句柄身份。Sharp 的输入流由“无输入的 pipeline”接收后 pipe。
- 缩略图缓存位于 `<dataDir>/derived/thumbnails/`，不进入任何备份目标、图集目录或数据库。键含 `mediaId + 媒体 SHA-256 + sizeBytes + mediaKind + 缩略图版本 + 512 规格`，文件名是 SHA-256；先写同目录随机临时文件再原子 rename。默认总容量 256 MiB，超限按 mtime LRU 淘汰到 90%，进程内首个生成前测量现有目录；只影响派生缓存，清空目录可重建。生成并发默认 2、缓存读取并发默认 8，均有最多 64 个等待者及超时；同键 in-flight 合并、失败负缓存 30 秒（最多 256 项）。图片/视频解码失败只返回 `404 THUMBNAIL_UNAVAILABLE`，不会隐藏目录项、改变副本或让原件 GET 失败；缩略图端点仍先检查当前可读性，不使用旧缓存冒充仍可看。

## 5. API 概览

Android App 的完整契约是 [phoneApp/docs/API_CONTRACT.md](../phoneApp/docs/API_CONTRACT.md)。本后端按该文档和 `ApiModels.kt` 的字段/可空性逐项实现；未要求 App 改动协议。

公共：`GET /health`（只返回 `version,apiVersion,ready`）。

客户端 Bearer：

| 方法 | 路径 | 作用 |
|---|---|---|
| POST | `/api/v1/media/status` | 最多 500 项批量状态/冲突/逐目标结果 |
| POST | `/api/v1/operations` | 幂等创建手动/按数量/重试快照 |
| GET | `/api/v1/operations/{id}` | 持久化完整快照、k/n、logId |
| GET | `/api/v1/uploads/{id}` | 断点 `chunkSize/receivedBytes/nextChunk/state` |
| PUT | `/api/v1/uploads/{id}/chunks/{seq}` | 原始字节分片 + `X-Chunk-SHA256`；同片幂等 |
| POST | `/api/v1/uploads/{id}/complete` | 整文件复核并事务提交；可重试幂等 |
| POST | `/api/v1/media/{id}/verify` | 异步复核 |
| GET | `/api/v1/verifications/{id}` | 复核状态/可读 findings |
| GET | `/api/v1/logs`、`GET /logs/{id}` | keyset 分页/单条永久日志 |
| DELETE | `/api/v1/logs/{id}`、`POST /logs/batch-delete` | 只删日志 |
| GET/PUT | `/api/v1/settings/backfill` | 补齐控制/计划/最近结果/当前可删除疑惑 |
| DELETE | `/api/v1/settings/backfill/doubtful/{mediaId}` | 删除当前补齐疑惑，持久排除后续补齐（不删文件/日志） |
| GET | `/api/v1/library/albums`、`GET /library/albums/{albumId}/media` | 认证的规范在线图集/媒体 keyset 分页 |
| GET | `/api/v1/library/media/{mediaId}/thumbnail` | 从实时可读 VERIFIED 正式副本派生 WebP/JPEG 缩略图 |
| GET/HEAD | `/api/v1/library/media/{mediaId}/content` | 原文件只读流、强 ETag、单段 Range/If-Range、416 |

所有非 2xx 为 `{ "error": { "code", "message", "retryable" } }`；稳定错误码及 HTTP 状态符合契约表。管理员 API 独立在 `/api/v1/admin/*`（见 [docs/ADMIN_API.md](docs/ADMIN_API.md)），Bearer 客户端令牌不能调用；管理 Cookie 也不能调用 App 的写接口/读状态接口。日志读取/删除是唯一允许管理员 Cookie 的 `/api/v1/logs*` 路由。

## 6. 配置默认值与范围

管理页“服务器与存储”保存到 SQLite `server_settings`：

| 键 | 默认 | 校验/生效 |
|---|---|---|
| `host` | `127.0.0.1` | IPv4/IPv6 监听地址；改动需重启。手机连接请保存 `0.0.0.0` 或局域网 IPv4 |
| `port` | `8787` | 1–65535 整数；改动需重启 |
| `chunkSizeBytes` | `4194304` (4 MiB) | 64 KiB–16 MiB、4096 的倍数；每个会话创建时固定，新会话生效 |
| `maxFileSizeBytes` | `21474836480` (20 GiB) | 1 MiB–1 TiB；新任务/新上传校验 |
| `globalCopyConcurrency` | `4` | 1–32；下一轮领取生效 |
| `perMediaCopyConcurrency` | `2` | 1–16 且不大于全局 |
| `normalRetries` | `3` | 0–20；普通可重试目录错误的总尝试次数（含首次） |
| `retryBaseMs` | `2000` | 10–60000；指数退避基础 |
| `retryMaxMs` | `30000` | 不大于 600000 且不小于基础 |
| `backfillRetryMaxMs` | `300000` | 10–3600000 且不小于基础；单轮补齐收尾前退避上限，普通文件处理完且仅剩失败项后本轮结束并记录异常 |
| `verificationConcurrency` | `1` | 1–8 |
| `workerPollMs` | `250` | 调度轮询间隔（内部/测试配置，不在此页面暴露） |
| `diagnosticsDir` | `<dataDir>/diagnostics` | 绝对路径、写入探针可写；改动需重启；按大小轮转 8 MiB×保留 3 份（当前在 1 个日志文件 + 3 个轮转文件） |

`admin.html` 也支持：目录健康探测/启用停用/移除配置/恢复配置（恢复后默认停用）、当前补齐状态与取消、用户日志单条/多选批量删除、修改管理员口令、轮换客户端令牌、重启提示。管理员会话 12 小时，`HttpOnly; SameSite=Strict`，写请求全部要求 CSRF 令牌；登录失败 5 次限速 30 秒，并延迟响应。

安全边界：令牌/管理员口令只存哈希（客户端令牌 SHA-256；管理员 scrypt N=16384,r=8,p=1）；管理员原始口令、客户端令牌、Cookie、setup code 不写诊断或用户日志。当前只允许局域网明文 HTTP，**未实现 TLS**；跨公网必须放在 HTTPS 反向代理/防火墙之后并重新评审。没有多用户/多设备/远程删文件/云存储连接器/端到端加密；多实例共写同一 SQLite 不支持（单进程拥有数据库）。

## 7. 验证与开发

```powershell
npm run typecheck    # 含 src + test 严格 TypeScript 类型检查
npm run build        # tsc → dist
npm test             # 46 个 Vitest 集成用例（截至 2026-12-23 增加删除补齐疑惑/重新上传恢复/旧疑惑确认回归）
npm run verify       # 上述类型检查 + 构建 + 测试
```

真实联网提交后，对正在运行的后端可以运行：

```powershell
$env:IMAGEBACK_LIVE_URL='http://127.0.0.1:8799'
$env:IMAGEBACK_LIVE_ADMIN_PASSWORD='<你的管理员口令>'
node scripts/live-api-smoke.mjs
```

脚本会轮换一个新的客户端令牌（要求至少一个启用目标），用真实 TCP/HTTP 完成两个对象（含 9 MiB+ 视频分片 4+4+1 MiB 左右）上传、重放分片、整文件校验、三目标落盘且逐字节比对、绿态状态、单媒体复核、日志成功数检查，并打印一次新令牌供 App 后续联调；不把口令/新令牌写入磁盘。

浏览器管理页冒烟见 `scripts/admin-ui-smoke.mjs` 顶部环境变量说明；它需要全新的未配置后端和一个本机 Chrome/Edge。它不是 `npm test` 的依赖。

## 8. 已知边界与实现取舍

- **真实后端已完成，并分别在 Android 37 模拟器和 realme RMX3888（Android 16）真机验收过主链路**：真机此前完成 50 张照片上传、逐字节核验与日志读取；2026-12-21 又在真机实际生产配置上核对 comment 的 29 张 HEIC（文件名为 `.png`）与 Camera 的 2 张 HEIC 缩略图修复，以及 App 侧保存记录进入日志页。该轮只读缩略图/原始库并写派生缓存，没有再执行一次上传或新的手机保存，也未覆盖全部机型、Android 6–9 保存路径、厂商后台回收或用户生产库的整本保存。
- 上传/复制校验路径没有调用媒体解码器来确认内容格式；类型检查是 `image|video` 白名单 + MIME 类别 + 扩展名类别，落盘后核对完整摘要和字节数。在线缩略图是单独的派生解码路径，只读 VERIFIED 正式文件，输出仅进入私有 `derived/thumbnails`，不作为原文件、备份资格、日志或用户文件展示的证据，也不会写回原媒体或目标。
- 在线目录每次请求实时枚举目标根、图集目录和普通目录项，不逐文件打开、不重算摘要；缺失/改名/替换成非普通文件会很快消失，但“列出”不等于已再次证明文件字节可读。缩略图或原文件请求仍对当个文件做严格打开和身份检查，失败返回该文件不可用而非空库。目标根/目录级权限、I/O、描述符耗尽等基础设施失败以可重试 `TARGET_UNAVAILABLE` 返回而不是成功空库；真实权限拒绝/EMFILE 场景由错误分类及目标根故障注入覆盖，未在所有文件系统上物理注入。
- 缩略图默认限容 256 MiB、生成并发 2/读取并发 8、队列 64、15 s 超时；但未对上万项缓存同时命中、持续恶意图片/视频解码、FFmpeg/libheif 漏洞面或吞吐做压力/安全测试。视频抽帧期间会在 `derived/thumbnail-work` 短暂保存一份经同一已校验句柄复制出的完整可寻址快照（最多约 2×单个视频大小的临时盘占用），正常/失败立即删除，进程崩溃则可能遗留到下次启动且 mtime 超过 `max(2×timeout, 60s)` 时清理；它不是缓存或在线来源，服务端临时盘仍需按最大并发视频规模留空间。HEIC 解码会在生成并发许可内额外占用内存：每张最多约 64 MiB 压缩输入 + 50 MP RGBA 原始像素（约 200 MiB）及 Worker/WASM 工作空间，默认两路并发时短暂 RSS 约数百 MiB，Worker 结束即释放；应用进程需要为手机 HEIC 查询预留此内存上界，50 MP/64 MiB 以上会回退为 `THUMBNAIL_UNAVAILABLE`，不影响原件。`@ffmpeg-installer/ffmpeg 1.1.0` 捆绑的是较旧的 FFmpeg 构建（约 4.1 世代，LGPL-2.1），不能解 HEIC；本项目把它作为可替换的视频帧解码器，生产部署对不可信上传者应通过 `IMAGEBACK_FFMPEG_PATH` 换用当前受维护的 FFmpeg 并保持进程权限隔离。Sharp 0.35.6 继续处理其他受支持格式；其 AVIF/非 HEVC HEIF 等取决于 libvips 构建，不能解码时只是 `THUMBNAIL_UNAVAILABLE`，原文件查看/保存仍不受影响。
- SQLite/Node 单进程、单实例；高并发吞吐/十万项大目录/数十 GB 真实文件未做压测。磁盘满、权限损失/挂载断开路径有处理与故障注入测试（靠目标离线/外部篡改/清理 staging），未用真实写满整块磁盘做物理压力验收。
- 重启用目录的复核是逐目录重新读取摘要；极大媒体量时首次启用可能需要时间，期间该目录不计绿色。复核/补齐/复制读取同一磁盘会共享 IO，不承诺所有机器固定达到某个吞吐；2026-12-23 在用户本机现有媒体积压上实测的优化前后数字及注意事项见验证记录第 11、13 节。三个备份目录在实测机器上实际都位于同一块 C: 盘，因此目录并发会增加寻道/队列竞争；本轮降低的是进程同步调度和在线逐文件检查造成的额外开销。
- 真机补充验收（realme RMX3888/Android 16）：实际通过局域网连接本后端，按数量备份 50 张图片成功，50/50 文件在手机与服务端 SHA-256 一致，详见 [docs/REAL_DEVICE_VERIFICATION.md](docs/REAL_DEVICE_VERIFICATION.md)。本轮发现并修复了 Worker 直接终结操作时 staging 延迟清理的问题，回归用例已加入。
- 若管理员从系统外改动了正式文件，后端不会在普通状态查询时每轮重算所有文件；绿色表示“上次确认”，只有复核/重新启用目录/复制预检才会重新核对。被同名异内容篡改的文件不会被自动覆盖恢复。
- 在线图集/原件列表只做大小/身份等轻量文件检查，不把“本次可读”说成“实时重算了摘要”；完整原文件 GET 在发送最后一块前会顺带重算并核对完整 SHA-256，不符会中止响应；单段 Range 只校验实际字节数与句柄/文件身份，由保存端最终全文件摘要校验兜底。源文件被外部等长改写的普通状态/颜色不会因浏览而自动改写。
- 升级 v1 数据时若两个仅大小写不同的图集下存在同名原始文件，迁移会回滚并拒绝启动，不猜测应保留哪一份；需先备份并由管理员处理该冲突。Windows 磁盘本来无法同时存在仅大小写不同的两个实体文件夹，因此此边界主要针对从大小写敏感文件系统迁来的数据库。
- 日志只存在单个 SQLite 库；删除是物理删除、无回收站。数据库备份/迁移需管理员在服务停止时自行复制 `data/`，不是云备份产品。
- 管理页的诊断目录配置会做可写探针，但技术日志文件本身若后来被删除/权限变更，需修复目录并重启；不会回退写在目标备份目录里。
