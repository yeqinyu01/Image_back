# ImageBack 后端（第四阶段）

这是 `phoneApp` 已编码 v1 接口的**真实后端实现**：Node.js 24、TypeScript、Fastify、Node 内置 SQLite（WAL）、本机文件系统。它不是验收桩，也不在仓库里依赖任何模拟后端。

> **在线图库：Android App 已编码，后端待实现（2026-12-21）：** 已更新[需求分析报告 v1.1](../document/照片备份需求分析报告.html)与[技术设计说明书 v0.2](../document/照片备份技术设计说明书.html)，App v1.2 (3) 也已按 [App 侧契约第 10 节](../phoneApp/docs/API_CONTRACT.md)编码调用只读在线图库。**本节描述的后端仍未编码这些能力，当前没有 `/api/v1/library` 路由，也未修改数据库或备份文件**；下面描述的是现有已实现服务，不能把模拟器临时契约服务验收当作正式后端联调。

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

## 2. 交付内容

| 路径 | 说明 |
|---|---|
| `src/` | TypeScript 源码：协议校验、业务服务、Worker、管理员、HTTP |
| `dist/` | `npm run build` 编译产物；`npm start` 直接运行 |
| `admin.html` | 唯一样式/脚本全部内联的管理员 HTML（约 68 KB，无 CDN、无前端构建链） |
| `scripts/live-api-smoke.mjs` | 可重复的真实 TCP/HTTP 联调脚本：真实分片上传、复制、校验、复核、日志 |
| `scripts/admin-ui-smoke.mjs` | 可选的真实浏览器管理页冒烟（使用本机 Chrome/Edge + `playwright-core`，无浏览器下载） |
| `scripts/reset-admin.mjs` | 本机管理员口令遗忘重置工具 |
| `test/` | 29 个 Vitest 自动化用例（真实 SQLite、真实临时目标目录、真实字节） |
| `docs/VERIFICATION.md` | 本阶段验证记录、修复和边界 |
| `docs/REAL_DEVICE_VERIFICATION.md` | 后续 realme RMX3888 真机 50 张照片实测、逐字节核验与 staging 清理回归修复 |
| `docs/OPERATIONS.md` | 部署、运维、故障排查、重置与升级 |
| `docs/ADMIN_API.md` | 管理员 HTTP 接口与错误约定 |
| `docs/screenshots/` | 真实浏览器管理页截图 |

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
- 补齐失败持续指数退避（上限默认 5 分钟），不自动放弃；`attentionMessage` 显示受阻数量与可读原因，直到修复。全部当前启用目录校验成功后在同一事务：计划 `COMPLETED`、控制 `enabled=0`、`invalidated_start_at=start_at`，并生成 `kind=backfill` 的终态日志。没有可补项时也会完成、失效并写一条说明日志；没有启用目录时保持运行并提示处理。
- 关闭开关或管理员取消会把运行中计划 `CANCELLED`，停止后续领取任务，未完成项写有疑惑日志，已完成副本保留；取消不把本轮起点写为失效值。修改开启时间会先取消旧计划再建新计划。

### 4.4 日志永久性和删除

- `backup_logs` 是单独表，无 TTL、无自动清理、无数量滚动删除。日志由操作/补齐/复核终态与状态变化尽量同事务提交。
- `DELETE /logs/{id}`、`POST /logs/batch-delete` **只删除 `backup_logs` 行**。不更新 `operations`、`backfill_plans`、`replicas`、`media`，不动文件，不改变 `log_generated_at`。因此重启对账不会补回已删除日志。
- 唯一例外是真正的崩溃修复：`finalized_at IS NOT NULL && log_generated_at IS NULL` 时启动补生成一次日志并写标记；之后正常删除不再复活。
- 列表按 `(created_at DESC, id DESC)` keyset cursor（不透明 base64url JSON 边界）。删除/新增不会让后续页跳过或重复旧记录；无效游标 `422 INVALID_INPUT`。单次批量最多 500 个 ID，返回 `deletedIds/notFoundIds`；重复 ID 去重；不存在的单条 DELETE 返回 `404 NOT_FOUND`，App 按已不存在处理。
- 管理员 HTML 用独立会话 Cookie 也能走同一日志接口（写操作必须 `X-CSRF-Token`），不会暴露客户端令牌。

### 4.5 重启恢复

每次启动在 Worker 之前运行幂等对账：

0. 先应用 SQLite 迁移（当前 schema v2）。v2 新增 `albums(album_key, display_name, created_at, updated_at)`，把旧库中大小写近似的图集名、操作/项/上传会话归并到最早出现的拼写并登记稳定身份；若两个别名下存在相同原文件名（无论字节是否相同）则拒绝升级并完整回滚，避免在未获管理员确认时覆盖。已升级库重开不会重复变更，旧 `VERIFIED` 状态和文件不重写。
1. 旧 `COPYING` 租约转回可重试（重启用目录的复核回 `PENDING` 重新复核）；若有正式文件已链接但 DB 未标 `VERIFIED`，Worker 预检发现相同摘要后直接采用，不再写第二个文件。
2. 清理目标 `.imageback/tmp` 的未完成临时文件；正式文件绝不删。
3. 对每个未完成上传按分片账本对账：staging 末尾超出已提交字节的部分截断（模拟“追加了分片但未提交账本”的崩溃）；若已提交字节实际缺失/账本不连续，则会话 `FAILED`、项 `DOUBTFUL`，不会拿损坏安装成功。App 重连后从 `GET uploads/{id}` 的确认断点续传。
4. 将中断的复核 `RUNNING` 重排为 `QUEUED`；刷新未终态普通操作；补齐计划由调度继续。
5. 仅对真正缺日志的终态操作补日志；不复活已删除日志。

`scripts/reset-admin.mjs` 只删除 `admin_password` 与 `admin_sessions`；不动客户端令牌、备份状态/文件和用户日志。重启后控制台会显示新的一次性设置码。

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
| GET/PUT | `/api/v1/settings/backfill` | 补齐控制/计划/最近结果 |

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
| `backfillRetryMaxMs` | `300000` | 10–3600000 且不小于基础；补齐不放弃 |
| `verificationConcurrency` | `1` | 1–8 |
| `workerPollMs` | `250` | 调度轮询间隔（内部/测试配置，不在此页面暴露） |
| `diagnosticsDir` | `<dataDir>/diagnostics` | 绝对路径、写入探针可写；改动需重启；按大小轮转 8 MiB×保留 3 份（当前在 1 个日志文件 + 3 个轮转文件） |

`admin.html` 也支持：目录健康探测/启用停用/移除配置/恢复配置（恢复后默认停用）、当前补齐状态与取消、用户日志单条/多选批量删除、修改管理员口令、轮换客户端令牌、重启提示。管理员会话 12 小时，`HttpOnly; SameSite=Strict`，写请求全部要求 CSRF 令牌；登录失败 5 次限速 30 秒，并延迟响应。

安全边界：令牌/管理员口令只存哈希（客户端令牌 SHA-256；管理员 scrypt N=16384,r=8,p=1）；管理员原始口令、客户端令牌、Cookie、setup code 不写诊断或用户日志。当前只允许局域网明文 HTTP，**未实现 TLS**；跨公网必须放在 HTTPS 反向代理/防火墙之后并重新评审。没有多用户/多设备/远程删文件/云存储连接器/端到端加密；多实例共写同一 SQLite 不支持（单进程拥有数据库）。

## 7. 验证与开发

```powershell
npm run typecheck    # 含 src + test 严格 TypeScript 类型检查
npm run build        # tsc → dist
npm test             # 29 个 Vitest 集成用例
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

- **真实后端已完成并真机口径兼容**，但本阶段真实联网验收在 Windows + Android 37 模拟器上完成；之前那台 realme Android 16 真机没有重新连线做第四阶段实测，因此真机后台上传/厂商回收策略仍沿用第三阶段的验收边界。
- 实现没有调用媒体解码器/缩略图库来确认内容格式；类型检查是 `image|video` 白名单 + MIME 类别 + 扩展名类别，落盘后核对完整摘要和字节数。不会执行/提供媒体字节，缓存/诊断/用户日志都不写文件内容。
- SQLite/Node 单进程、单实例；高并发吞吐/十万项大目录/数十 GB 真实文件未做压测。磁盘满、权限损失/挂载断开路径有处理与故障注入测试（靠目标离线/外部篡改/清理 staging），未用真实写满整块磁盘做物理压力验收。
- 重启用目录的复核是逐目录重新读取摘要；极大媒体量时首次启用可能需要时间，期间该目录不计绿色。复核/补齐/复制读取同一磁盘会共享 IO，不承诺吞吐数字。
- 真机补充验收（realme RMX3888/Android 16）：实际通过局域网连接本后端，按数量备份 50 张图片成功，50/50 文件在手机与服务端 SHA-256 一致，详见 [docs/REAL_DEVICE_VERIFICATION.md](docs/REAL_DEVICE_VERIFICATION.md)。本轮发现并修复了 Worker 直接终结操作时 staging 延迟清理的问题，回归用例已加入。
- 若管理员从系统外改动了正式文件，后端不会在普通状态查询时每轮重算所有文件；绿色表示“上次确认”，只有复核/重新启用目录/复制预检才会重新核对。被同名异内容篡改的文件不会被自动覆盖恢复。
- 升级 v1 数据时若两个仅大小写不同的图集下存在同名原始文件，迁移会回滚并拒绝启动，不猜测应保留哪一份；需先备份并由管理员处理该冲突。Windows 磁盘本来无法同时存在仅大小写不同的两个实体文件夹，因此此边界主要针对从大小写敏感文件系统迁来的数据库。
- 日志只存在单个 SQLite 库；删除是物理删除、无回收站。数据库备份/迁移需管理员在服务停止时自行复制 `data/`，不是云备份产品。
- 管理页的诊断目录配置会做可写探针，但技术日志文件本身若后来被删除/权限变更，需修复目录并重启；不会回退写在目标备份目录里。
