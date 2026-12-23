# App ↔ 后端 v1 接口约定

> 本文件描述 `phoneApp` 与正式后端 [backEnd](../../backEnd/README.md) **当前共同实现的 v1 契约**。第 1～9 节是此前已完成的后端/App 基线；第 10 节在线图库由 App 1.2 (3) 首次编码、正式后端随后实现，并在 2026-12-21 用 App 1.3 (4) + 真实正式后端完成 Android 37 模拟器主链路联调。后续 App **1.4 (5)** 只修复服务端 HEIC 缩略图解码及 App 本机保存日志展示，不改变本节 HTTP DTO/字段/状态机；真机记录见 [App 验证第 12 节](VERIFICATION.md)和[后端验证第 10 节](../../backEnd/docs/VERIFICATION.md)。更早的临时验收桩不属于项目后端，其代码不在仓库内，仅作为 App 第 10 节历史验证记录。

## 1. 基础约定

- App 基址：`http://<IPv4 或域名>:<port>`。无硬编码地址、无路径前缀。
- App 设置只接受局域网 IPv4/域名和端口；拒绝 HTTPS、路径、查询、用户信息、IPv6、localhost / 127.* / 0.0.0.0。若未来跨公网，必须整体升级 TLS 后再扩展客户端。
- 除 `GET /health` 外，全部请求带：

```http
Authorization: Bearer <单客户端访问令牌>
```

- JSON 为 UTF-8；`Content-Type: application/json; charset=utf-8`。分片 PUT 为 `application/octet-stream`。
- 时间为 UTC 毫秒整数，ID 为字符串。**后端生成的 operation / upload / verification / log ID 请使用 URL 安全字符（推荐 UUID）**，App 直接拼入路径。
- App 的 `mediaKind` 取 `"image" | "video"`；`sha256` 为小写十六进制完整文件摘要。
- 请求/响应对象未知字段会被忽略；App 依赖的字段如下。列表为空即使为空数组，不要用 `null` 代替数组。
- App 不注册设备、不发送设备 ID、不传宿主机路径、不使用 Cookie。

### 1.1 健康检查

`GET /health`（无令牌）

```json
{ "version": "1.0.0", "apiVersion": 1, "ready": true }
```

- `apiVersion` 必须为数字 `1`；App 缺失/不等即显示“服务版本不兼容”。
- `ready=false` 显示“服务尚未就绪”。
- 保存设置时 App 先调用 `/health`，成功后带候选令牌调用 `GET /api/v1/settings/backfill` 验证认证与 v1 响应。
- 设置页的“地址不可达 / 认证失败 / 服务版本不兼容”分别由连接异常、`401 UNAUTHENTICATED`、健康检查字段不符或认证接口 `404 / INVALID_RESPONSE` 判定。

### 1.2 统一错误

非 2xx 响应应为：

```json
{ "error": { "code": "UNAUTHENTICATED", "message": "bad token", "retryable": false } }
```

| code | HTTP | App 处理 |
|---|---|---|
| `UNAUTHENTICATED` | 401 | 显示令牌失效；上传引擎在 FGS 存活时退避重试，重新保存令牌后下一轮读取新凭据 |
| `NOT_FOUND` | 404 | 操作/会话显示可读错误；删除单条日志视为已不存在；批量删除用 `notFoundIds` |
| `NO_ENABLED_TARGETS` | 409 | 创建/任务终态为可读失败；不显示成功 |
| `NAME_CONTENT_CONFLICT` | 409 | 不覆盖；作为有疑惑原因/任务提示，不计成功 |
| `INVALID_INPUT` | 422 | 不盲目重试；显示可读提示 |
| `CHUNK_REJECTED` | 409/422 | 不盲目重发：重新 GET 会话断点后继续，连续异常退避 |
| `HASH_MISMATCH` | 422 | 该项未完成；刷新操作状态；不进入成功 |
| `UPLOAD_STATE_INVALID` | 409 | 重新查询会话/操作；完成/失败不重复写 |
| `BACKFILL_TIME_UNCHANGED` | 409 | 提示先修改日期和时间 |
| `TARGET_UNAVAILABLE` / `TARGET_NO_SPACE` | 503 / 507 | `retryable=true` 时退避重试 |
| `TARGET_IO_ERROR` | 500 | `retryable=true` 时退避重试 |
| `BATCH_LIMIT_EXCEEDED` | 422 | App 正常会按 ≤500 自动分批；出现时提示错误 |
| `INVALID_RESPONSE` | 任意（客户端定义） | 响应 JSON 不符合约定或版本不兼容 |

App 的 `ApiException.retryable` 取服务端 `error.retryable` 或 HTTP ≥500；网络 `IOException` 视为瞬时失败。App 对以下语义错误不做通用自动重试：`CHUNK_REJECTED`、`UPLOAD_STATE_INVALID`、`HASH_MISMATCH`、`NOT_FOUND`、`INVALID_INPUT`、`INVALID_RESPONSE`、`NAME_CONTENT_CONFLICT`、`NO_ENABLED_TARGETS`、`BACKFILL_TIME_UNCHANGED`、`BATCH_LIMIT_EXCEEDED`。其中前两者在会话层单独恢复。

## 2. 媒体状态

### `POST /api/v1/media/status`

App 每次最多发送 500 项一批，完整指纹已经计算完成。

```json
{
  "items": [
    {
      "albumName": "Camera",
      "originalName": "IMG_20261201_090500.jpg",
      "mediaKind": "image",
      "mimeType": "image/jpeg",
      "sizeBytes": 55836,
      "sha256": "322b53d6…"
    }
  ]
}
```

响应：

```json
{
  "items": [
    {
      "albumName": "Camera",
      "originalName": "IMG_20261201_090500.jpg",
      "sizeBytes": 55836,
      "sha256": "322b53d6…",
      "state": "blue",
      "verifiedCount": 2,
      "enabledCount": 3,
      "lastConfirmedAt": 1797681700000,
      "conflict": false,
      "mediaId": "media-abc",
      "targets": [
        { "targetId": "a", "displayName": "归档盘 A", "state": "VERIFIED" },
        { "targetId": "b", "displayName": "相册盘 B", "state": "VERIFIED" },
        { "targetId": "c", "displayName": "离线盘 C", "state": "FAILED", "reason": "目录暂不可写" }
      ]
    }
  ]
}
```

- App 用 `albumName + originalName + sizeBytes + sha256` 与响应匹配；缺失项按 `unknown`，**不会当作蓝色**，也不会进入按数量选择。
- `state`：`green`（n≥1 且 k=n）、`blue`（k<n，含部分成功）、`unavailable`（无启用目标）、`unknown`。
- `targets` 是可选数组；建议返回每个当前启用目标的别名与最新状态，App 在详情页逐条显示。`target.state`：`PENDING / COPYING / VERIFIED / FAILED`；`reason` 是给用户看的一句原因。若后端只返回 k/n、不返回 targets，App 会如实显示“未返回逐目录别名”，不会伪造目录。
- `lastConfirmedAt` 是服务器确认时间（UTC ms），App 在离线/缓存时显示为“上次确认”。
- `mediaId` 用于 `POST /media/{id}/verify`；缺失时 App 隐藏复核入口。
- App 在本地维护缓存；网络失败时只显示 `lastConfirmedAt` 的缓存并标注“显示上次确认”，不会提升为绿色。缓存按服务器基址隔离。

## 3. 操作（备份任务）

### `POST /api/v1/operations`

请求头：`Idempotency-Key: <UUID>`。同一 key 重放必须返回同一操作。

```json
{
  "albumName": "Camera",
  "mode": "manual",
  "requestedCount": null,
  "items": [
    {
      "ordinal": 0,
      "albumName": "Camera",
      "originalName": "VID_20261202_120000.mp4",
      "mediaKind": "video",
      "mimeType": "video/mp4",
      "sizeBytes": 9437184,
      "sha256": "…",
      "dateAdded": 1797681915000,
      "dateModified": 1797681915000
    }
  ]
}
```

- `mode`：`manual`（逐项）、`by_count`（按当前图集数量）、`retry`（用户重试生成的新操作）。`requestedCount` 只在 `by_count` 时为用户输入的正整数；`retry` 时只含源操作未完成项。**快照在 App 用户确认后不可变**。
- `ordinal` 从 0 连续递增，等于 App 本地项顺序；后端必须按 ordinal 返回对应项。App 一次请求发送本次全部确认项（可能很多），请后端接受较大的数组。
- `dateAdded`、`dateModified` 可空，作参考；排序依据以 App 快照清单为准，后端不需要重新跨图集选 n。
- 后端按图集 + 原名 + SHA-256/大小解析对象，决定 `action = upload | reuse | conflict | noop`；同一操作的状态变化以后端为准。新文件、编辑产生的新文件名按普通新对象处理。
- 图集名按 Unicode 规范化+大小写折叠识别同一身份：`Camera`、`camera` 等别名共享规范 `albumName`、媒体命名空间和目标文件夹。创建请求可用任一别名，响应 `albumName` 是服务器持久化的首个规范拼写；App 本地任务标题保留用户来源图集名，不因响应别名改变。状态查询可用任一别名，响应仍回显查询项。合并图集内同名原文件不同字节继续返回冲突，不覆盖。

响应（也是 `GET operations/{id}` 的响应）：

```json
{
  "id": "op-uuid",
  "kind": "manual",
  "mode": "manual",
  "albumName": "Camera",
  "state": "RUNNING",
  "createdAt": 1797682000000,
  "updatedAt": 1797682000000,
  "finalizedAt": null,
  "logId": null,
  "hint": null,
  "items": [
    {
      "ordinal": 0,
      "mediaId": null,
      "action": "upload",
      "state": "WAITING_UPLOAD",
      "uploadSessionId": "up-uuid",
      "verifiedCount": 0,
      "enabledCount": 3,
      "hint": null,
      "errorCode": null,
      "targets": []
    }
  ]
}
```

- 操作 `state`：`OPEN / RUNNING / COMPLETED / PARTIAL / FAILED / CANCELLED`。`COMPLETED/PARTIAL/FAILED/CANCELLED` 是终态，App 切到 `TERMINAL`、停止 FGS，并显示日志入口（`logId` 非空时）或“日志已删除/尚未生成”。
- 操作项 `action`：`upload / reuse / conflict / noop`；`state`：`WAITING_UPLOAD / REPLICATING / DONE / DOUBTFUL / NOOP`。
  - `upload` 等待 App 上传时必须带非空 `uploadSessionId`；
  - `reuse` 表示已有合格对象，只补缺失/失败的启用目标；App **不会**为 reuse 上传；
  - `noop` 无新副本；`conflict` 不写目标文件，进入有疑惑，不计成功；
  - `DONE` 表示该媒体所有当前启用目标均已校验通过，App 才可在刷新状态后显示绿色；`DOUBTFUL` 表示未全部完成，带可读 `hint`（及可选 `errorCode`）。
- `kind`：`manual|backfill|verify` 等；App 的任务页只显示由 `/operations` 产生的操作。`mode` 可回显请求；缺失时 App 用 `kind` 默认值。
- `verifiedCount / enabledCount` 用于逐项 k/n；`targets` 建议返回逐目录 `targetId/displayName/state/reason`。
- 创建操作时即可返回终态（例如全部 noop/conflict）；App 会立即进入终态。
- `logId` 在终态且日志存在时返回；日志被删除后应为 null 或再次 GET 时为空。删除日志不能改变操作状态/时间戳。

### `GET /api/v1/operations/{id}`

返回同一形状的最新完整快照，**items 必须仍是创建时的 snapshot（至少 ordinal 对应齐全）**。每张 `complete` 被服务器接收后，App 立即调用本接口并在该项 `DONE/DOUBTFUL` 前约每 300 ms 轮询；该项未解决前不会上传下一张。服务端必须在该张的副本逐步 `VERIFIED` 时实时更新该项 `verifiedCount/targets/state`，不能等同任务全部上传后才计算。没有待上传项后 App 约每 500 ms 轮询直到终态；服务重启后后端需能恢复操作、副本与最终日志。

## 4. 上传会话

### `GET /api/v1/uploads/{uploadId}`

```json
{ "id": "up-uuid", "chunkSize": 4194304, "receivedBytes": 8388608, "nextChunk": 2, "state": "UPLOADING" }
```

- `chunkSize` 由服务器创建会话时固定；v1 设计为 4 MiB。App 在每次断点恢复后重新读取此接口，使用服务端确认的 `receivedBytes / nextChunk`。
- `state`：`OPEN / UPLOADING / COMPLETED / FAILED`。`receivedBytes` 不超过文件大小；`nextChunk` 为下一个应发送的 0 起始序号。
- App 恢复时若 `COMPLETED`，不会重复上传；若 `FAILED`，该项不再上传并等待/查询操作快照。

### `PUT /api/v1/uploads/{id}/chunks/{seq}`

```http
Content-Type: application/octet-stream
X-Chunk-SHA256: <该片原始字节的小写十六进制 SHA-256>
Authorization: Bearer <token>
```

请求体是该片原始字节。最后一片长度为剩余字节，其余片长为 `chunkSize`。响应为更新后的会话：

```json
{ "id": "up-uuid", "chunkSize": 4194304, "receivedBytes": 12582912, "nextChunk": 3, "state": "UPLOADING" }
```

- `seq` 从 0 开始且必须等于当前 `nextChunk`；长度/摘要/序号错误用 `CHUNK_REJECTED`（可重试时按语义决定，但 App 会先重新 GET）。
- **重复同一已提交序号且 X-Chunk-SHA256 一致必须幂等返回当前进度**（App 网络超时可能重发同一片）；同序号不同摘要拒绝，不覆盖已收字节。
- 收到最后一片后服务端可以在响应里继续返回 `UPLOADING`，由 App 调 `POST complete` 触发整文件校验与提交；不要在完整校验/事务提交之前把会话改成 `COMPLETED`。若后端确实已经在 PUT 内原子完成，返回 `COMPLETED` 时 App 不会再 POST complete。

### `POST /api/v1/uploads/{id}/complete`

- 请求体 `{}`，无额外字段。
- 响应任意 2xx JSON/空体都可（App 忽略响应体）；App 成功后会把该项本地上传标为已完成并立即 `GET operation`，持续读取最新副本进度直到该项 `DONE` 或 `DOUBTFUL`，随后才发下一项的上传请求。
- 整文件校验失败应返回 `422 HASH_MISMATCH`（或会话 `FAILED`），对应项 `DOUBTFUL`，不计成功、不创建成功副本、不把它显示绿。
- App 对网络超时/5xx 会重试 complete；必须幂等，不得创建重复副本或重复成功计数。

## 5. 日志

### `GET /api/v1/logs?limit=30&cursor=<opaque>`

`limit` 由 App 固定 30；`cursor` 为上一页 `nextCursor`，首页省略。

```json
{
  "logs": [
    {
      "id": "log-uuid",
      "kind": "manual",
      "createdAt": 1797681762589,
      "finalizedAt": 1797681765038,
      "successCount": 2,
      "doubtful": [
        { "name": "IMG_20261201_090600.jpg", "reason": "仅完成 2/3 个目录，建议稍后重试" }
      ],
      "notes": ["按数量 5 发起，本次实际处理 2 项。"]
    }
  ],
  "nextCursor": "opaque-next-or-null"
}
```

- 日志永久保存在后端，无 TTL/自动清理。`successCount` **只统计本次全部启用目录均校验通过的媒体**；部分目录、失败、冲突、暂停未完成不入成功数，只在 `doubtful` 列原名与一句可读原因；`notes` 为其它注意提示。
- `kind` 建议 `manual / backfill / verify`（App 也识别 `verification`、`by_count`、`retry` 作为显示标签）。
- 不向 App 返回哈希、大小矩阵、内部错误码、堆栈或令牌。
- 排序为时间倒序；`nextCursor` 为空/缺失表示没有更多。删除后 cursor 仍应稳定可用；App 每次进入日志页会重新读第一页。

### 删除

- `DELETE /api/v1/logs/{id}`：2xx 即成；`404 NOT_FOUND` 被 App 当作已不存在；其余错误显示并不移除本地列表。
- `POST /api/v1/logs/batch-delete`：

```json
["id1", "id2", "id3"]
```

响应：

```json
{ "deletedIds": ["id1", "id2"], "notFoundIds": ["id3"] }
```

- 单次 body 最多 500 个 ID；App 已自动按 500 分批。
- **删除只作用于 `backup_logs` 日志行**，不得删除/修改 media、replicas、operations、plans、verifications、校验状态、绿蓝状态或任何文件/目录。删除日志不能触发重传、重新计算成功数量或让 FGS 继续；重复删除幂等报告 notFound。
- 服务端应保留 `log_generated_at`，避免启动对账把被删日志补生成（技术设计 4.3 / 10.1）。

## 6. 旧文件补齐

### `GET /api/v1/settings/backfill`

```json
{
  "enabled": false,
  "startAt": 1797592800000,
  "invalidatedStartAt": 1797592800000,
  "updatedAt": 1797682360000,
  "plan": {
    "id": "plan-uuid",
    "state": "COMPLETED",
    "startAt": 1797592800000,
    "startedAt": 1797592800000,
    "finishedAt": 1797592860000,
    "attentionMessage": null
  },
  "lastResult": { "…": "形状同 LogDto，可空" },
  "doubtful": [
    {
      "mediaId": "media-uuid",
      "albumName": "Camera",
      "originalName": "IMG_001.heic",
      "reason": "图集「Camera」；已校验 0/3 个目录；未完成目录：…"
    }
  ]
}
```

- `enabled`：开关当前是否有效；`startAt`：本轮计划起点（UTC ms，可空）；`invalidatedStartAt`：最近一次完成后被置失效的起点。
- `doubtful` 是**最新计划的当前可删除疑惑**，不是永久日志。每个条目带稳定的 `mediaId`、图集名、原名和可读原因；已删除或已通过重新上传恢复且全部校验的旧项不再返回。`lastResult.doubtful` 仍是最近一条历史日志的不可变内容，不会因删除疑惑而改写；App 以顶层 `doubtful` 决定是否显示“有异常”和删除按钮，历史卡片另标“历史”。
- `plan.state`：`SCHEDULED / RUNNING / COMPLETED / CANCELLED`。App 展示：
  - `enabled=true`：`SCHEDULED`/空 → 待开始；`RUNNING` → 进行中；`attentionMessage` 非空 → 进行中/已暂停 · 需要处理；`PAUSED`（需求“失败或暂停”的状态）→ 已暂停 · 需要处理。
- `enabled=false`：`invalidatedStartAt` 非空或 `COMPLETED` → 已结束/已失效；若顶层 `doubtful` 非空，App 标为“已结束 · 有异常”，否则为“已完成（已失效）”；`CANCELLED` → 已停止；否则未开启。历史 `lastResult.doubtful` 非空但当前 `doubtful` 为空时，不重新标为异常。
- 完成后响应必须同时把 `enabled` 置 false、把 `invalidatedStartAt` 置为本轮 `startAt`、计划置 `COMPLETED`，并尽量带 `lastResult` 的 LogDto（成功数、有疑惑、notes）。
- `COMPLETED` 包含两种收尾：全部启用目录都已 VERIFIED；或普通 PENDING/COPYING 已处理完，剩余缺失副本全部是本轮已尝试且失败的异常项。后者必须为每个未完成媒体生成 `doubtful`：`name` 为原文件名，`reason` 至少包含所属图集、已校验目录数/启用目录数、失败目录名和最近错误原因；notes 说明异常项未完成、本轮已结束且不会继续自动重试、已校验副本保留。对应 operation 保持 `PARTIAL` 或 `FAILED`，异常项 `DOUBTFUL`，成功数不包含它们；这些补齐失败项的自动重试计划标注清空，不能后台继续。App 若发现目录已修复，仍须用户重新选择起点；旧 `startAt` 保持失效。
- App 在设置页可见时约每 4 秒 GET；App 不在线时后端也应独立执行。`plan.startedAt`、`finishedAt` 可空。
- 到 START 时若服务器离线，恢复后按原规则到期继续；不因 App 离线取消。

### `PUT /api/v1/settings/backfill`

```json
{ "enabled": true, "startAt": 1797696000000 }
```

- App 将用户在本机时区选择的“年-月-日 时:00”转成 UTC 毫秒后发送。
- 启用时必须带 `startAt`；若与 `invalidatedStartAt` 相同必须返回 `409 BACKFILL_TIME_UNCHANGED`（App 也会先本地提示并以服务端为准）。
- 有效启用会建立新计划；已有非终态计划取消并按新起点重建；到期立即由调度执行；关闭发送 `enabled=false`（`startAt` 可为当前选择值或 null），取消未完成计划、保留已校验副本，不自动把旧时间标记为失效，除非本轮完成。
- 响应同 GET。开关/时间自动失效后，单独再次打开开关不得复活旧计划；必须修改时间后开启。

### `DELETE /api/v1/settings/backfill/doubtful/{mediaId}`

- 删除一条当前旧文件补齐疑惑，成功返回同 GET 的 `BackfillDto`；该条立即从 `doubtful` 消失，历史 `lastResult`、旧日志、已校验副本和任何备份目录/文件保持不变。
- 后端必须持久记住此操作：该媒体不再登记到后续旧文件补齐计划，不会被补齐领取/计为缺口/重试，也不会在新日志中重复生成同一个疑惑。若最新计划仍有活动任务项，删除同时移除这个活动项，避免本轮收尾时又写回。不要通过删日志、删副本或删目标文件来实现。
- 重复删除同一已排除媒体返回 200（幂等）；不存在、已不是当前疑惑，或已被用户重新上传而排除已失效的 ID 返回 `404 NOT_FOUND`。
- 重新从手机上传并成功校验提交，或显式重新备份/重试该媒体，须取消原来的补齐排除，让它以后可为新增目标补齐；如果新计划再次失败，这是新的疑惑，可再次删除。删除确认仅覆盖当时那一项，不阻止同一媒体在后续计划中真实新发生的失败被列为新疑惑。

## 7. 复核

### `POST /api/v1/media/{mediaId}/verify`

请求体 `{}`，响应：

```json
{ "verificationId": "verify-uuid" }
```

### `GET /api/v1/verifications/{verificationId}`

```json
{ "id": "verify-uuid", "mediaId": "media-abc", "state": "COMPLETED", "findings": [] }
```

- App 最多轮询约 8 秒，然后刷新当前图集状态；之后由用户/日志查看最终结果。慢任务请尽快返回 `QUEUED/RUNNING`。
- 若复核撤销已校验，后端须同步更新聚合/副本并按设计写 verify 日志。`findings` 为可读字符串数组；可为空。
- 复核是异步且不依赖普通状态查询反复全量哈希；后端实现细节不在 App 约定内。

## 8. App 侧状态与字段对应

| App 位置 | 来源 |
|---|---|
| 绿色 = 全部启用目录校验 | 状态响应 `state=="green"` 且 `enabledCount>=1 && verifiedCount==enabledCount`（App 以服务端聚合为准） |
| 蓝色 = 未全部完成 | `state=="blue"`，含 `verifiedCount=0` 与 `0<k<n` |
| 未同步/不可备份 | `unknown` / 无启用目录 `unavailable`，均不进入蓝色候选 |
| 数量选择 | 仅 `blue`，按 `createdAt=DATE_ADDED` 升序；`n>U` 取全部 |
| 统一确认成功 | 只有刷新到 `green`；本地上传 100%/HTTP 成功都不是绿色条件 |
| 本机任务 `PREPARING/UPLOADING/WAITING_REMOTE/PAUSED_USER/PAUSED_SYSTEM/TERMINAL/FAILED` | 客户端本地状态；`FAILED` 是创建前/服务器操作丢失时的可重试本机记录。后端操作状态仍按第 3 节 |
| 日志成功数 | 服务端 `backup_logs.success_count`，App 不做加总/上调 |
| 设置已保存 | 地址非空且加密令牌成功解密；UI 不回显明文 |

## 9. 联调检查清单

1. `/health` 返回 `apiVersion=1, ready=true`；错误令牌 `401 UNAUTHENTICATED`。
2. 状态接口返回的 `sizeBytes/sha256` 与请求逐字匹配，缺项时 App 显示未同步。
3. 创建操作幂等；响应 items 覆盖所有 ordinal；上传项带 `uploadSessionId`。
4. 分片 PUT 的序号、长度、摘要、幂等重发；complete 重算完整 SHA-256，失败不创建副本。
5. 操作终态与日志在同一事务中；`logId` 同时存在；删除日志不影响状态/文件。
6. 真实日志成功数只计全绿；有疑惑列原名+可读原因；批量 500 上限。
7. 补齐 PUT 的失效时间拒绝、完成自动关闭并失效、离线到点续跑、关闭取消。
8. 复核能撤销副本并写日志；状态接口的 `targets` 可供详情页显示。

## 10. 在线图库只读/原文件契约（IB-REQ-001 v1.1）

> **实现状态：双端已实现并完成 Android 37 模拟器 + 真实正式后端联调（2026-12-21）；2026-12-23 起在线读取固定到第一个备份目录，晚间优化了补齐期间目录页的文件系统检查粒度。** App 用 1.3 (4) 修复单页整本保存对 `nextCursor=null` 的误判，再用 **1.4 (5)** 修复真机反馈的本机保存日志展示；正式后端 `backEnd/src/library-*.ts` 提供目录、认证缩略图和原文件流。模拟器验证使用隔离临时数据目录、两个真实临时目标和真实 JPG/MP4；后续真机增量在用户正式配置上只读验证真实 HEIC 缩略图与已有保存日志，不涉及新的保存/上传。真实副本、实际可读资格、源文件变更中止、缩略图解码、保存后 SHA-256 与恢复绿色均有记录，仍不等同于所有 Android 版本、OEM、媒体格式或性能场景全部验收。

### 10.1 共同约定

- 基址：当前保存的 `ApiProfile.baseUrl` + `/api/v1/library`。所有路由需要 `Authorization: Bearer <clientToken>`，包括缩略图、`HEAD`、`Range` 和错误响应；令牌只在请求头，不放在 URL、查询串或缓存键中。图片/视频客户端禁止跨主机重定向携带令牌。
- 只读：目录、元数据、缩略图与原文件均只接受 GET（原文件另接受 HEAD）。App 不调用上传、操作或日志写接口来保存本地文件，服务端不得因这些读取改状态、写目标、创建日志或生成备份任务。
- JSON 字段使用 camelCase；未知字段可忽略；时间用 UTC 毫秒整数。图集/媒体 ID 是不透明且 URL path segment 安全的字符串；App 用 `addPathSegment` 编码，不能把它们当文件路径。
- 统一错误包络沿用 `{"error":{"code","message","retryable"}}`；认证失败 401 `UNAUTHENTICATED`。本功能语义错误至少包括：
  - 404 `LIBRARY_ALBUM_UNAVAILABLE`：在线图集已没有可读取的已校验副本；
  - 404 `LIBRARY_MEDIA_UNAVAILABLE`：该媒体已没有可读取的已校验正式副本；
  - 404 `THUMBNAIL_UNAVAILABLE`：缩略图不能生成，非致命，不把原文件判不可查看；
  - 416 `RANGE_NOT_SATISFIABLE`：请求的字节范围无效/不可满足。
- “可在线查看”的必要条件见需求 B16/设计 14.3，并在 2026-12-23 收敛为：**当前第一个未移除备份目录**上的 `VERIFIED` 正式副本。第一个目录按 `created_at`、`rowid` 升序确定；停用但未移除的目录仍是同一读取来源，移除第一个目录后第二个才升为首选。其他目录是并行备份镜像，在线目录、缩略图和原件读取均不回退到其他目录，避免补齐写入影响浏览或把不同时刻的部分副本混成一个视图。App 无法代服务端检查文件，只展示服务端返回的目录。读取不得自动改副本/颜色/日志。
- 2026-12-23 晚性能修正：目录/相册页为了不再对整库每个文件 `open/fstat/realpath`，每次请求改为实时验证首选目标根、图集目录，并确认当前目录项仍是与 `originalName` 匹配的普通文件（非符号链接）；目录不存在/改名/变成非普通文件会从列表和计数中消失，恢复后立即可见。目录页不逐文件证明可读或核对大小/摘要；真正取缩略图、原文件或 Range 时仍对所选文件做严格打开、身份/大小/路径检查与内容校验，不合格返回 `404 LIBRARY_MEDIA_UNAVAILABLE`。因此极少数“目录项仍存在但单文件权限突然丢失/被替换”的情况可能先出现在目录响应，打开时再被明确拒绝；不会返回错误字节，也不会用缩略图缓存冒充当前可读。
- 在线图集不按目标重复媒体；名称仅大小写不同的历史图集归为一个规范 `name`，同一媒体只返回一项。列表和总数只计当前可查看媒体，空的不可查看图集不返回。请求失败不得返回空列表冒充“没有照片”。

### 10.2 `GET /api/v1/library/albums`

查询：`limit`（App 固定 50；服务端限制非零上限）与可选 `cursor`。成功响应：

```json
{
  "items": [
    { "albumId": "opaque-url-safe-id", "name": "Camera",
      "availableCount": 128, "imageCount": 120, "videoCount": 8,
      "totalBytes": 785432100, "coverMediaId": "opaque-media-id" }
  ],
  "nextCursor": "opaque-cursor-or-null"
}
```

- `albumId/name` 非空；`availableCount > 0` 且等于 `imageCount + videoCount`；`totalBytes > 0`；`coverMediaId` 可空。App 对不合法 DTO 返回 `INVALID_RESPONSE`，不信任为可保存对象。
- 仅分页/返回 data；不能返回备份根目录、目标绝对路径、内部副本路径、未校验条目计数或宿主用户名。封面为可查看媒体缩略图；封面不存在时用 null 由 App 占位。
- 稳定游标分页；当前页空且无 cursor 才是空图库。非法的分页结果/重复 `albumId` 被 App 视为不兼容响应。
- App 在根列表请求收到 404 时显示“当前后端尚未提供在线图库接口”；若 404 包络是可恢复的图集业务错误由具体路由约定回传。

### 10.3 `GET /api/v1/library/albums/{albumId}/media`

查询：`limit`（App 固定 60）与可选不透明 `cursor`。`albumId` 为上一响应里的不透明值，作为 path segment 编码。

```json
{
  "album": {
    "albumId": "opaque-url-safe-id", "name": "Camera",
    "availableCount": 128, "imageCount": 120, "videoCount": 8,
    "totalBytes": 785432100, "coverMediaId": "opaque-media-id"
  },
  "items": [
    { "mediaId": "opaque-media-id", "originalName": "IMG_001.jpg",
      "mediaKind": "image", "mimeType": "image/jpeg",
      "sizeBytes": 55836,
      "sha256": "64-lowercase-hex-from-verified-record",
      "dateAdded": 1796100000000, "durationMs": null }
  ],
  "nextCursor": null
}
```

- `album` 必须存在且 `album.albumId` 等于请求的 `albumId`；字段约束同 10.2。App 用其中的图集名作为“保存整个图集/保存单项”目标系统图集的规范名。
- 每项必须有稳定非空 `mediaId`、非空 `originalName/mimeType/mediaKind`、`sizeBytes > 0`、64 位小写十六进制 `sha256`。`mediaKind` 仅 App 可识别的 `image`/`video`；缺失/不合法字段为 `INVALID_RESPONSE`。
- `sha256` 与 `sizeBytes` 是 App 保存时必须对完整下载字节复算校验的期望值，源于服务端已校验记录；不出现在用户可见备份日志里。`dateAdded/durationMs` 是可选显示元数据，可省略或 null，不阻断查看/保存。
- 只列当前 onlineViewable 媒体，同一媒体仅一项；同一分页内重复 `mediaId` 是协议错误。空 items 表示该页没有更多（在 cursor 契约下可有合理游标）；不得用本地图集内容补足。

### 10.4 `GET /api/v1/library/media/{mediaId}/thumbnail`

- 成功为 200 的小型栅格图，`Content-Type` 为 `image/webp` 或 `image/jpeg`。App 通过认证的 Coil loader 读取，显示图集封面和网格缩略图，失败只显示类型占位，不把原文件隐藏或删除。
- 来源必须是第一个未移除备份目录上同 10.1 的合格 VERIFIED 正式副本；只能在服务端私有数据目录生成可丢弃、可重建的派生缓存，不进备份目标、不改变原图。缩略图生成失败、格式不支持用非致命错误；不能回退到其他备份目录、staging 或未校验内容。
- App 对缩略图使用单独的有界磁盘缓存（上限 64 MiB，按服务器基址哈希分区），不缓存完整原图。

### 10.5 `GET` / `HEAD /api/v1/library/media/{mediaId}/content`

成功头至少包含：

- `Content-Type`：已校验媒体的类型；`Content-Length`：本次响应体字节数；`Accept-Ranges: bytes`；强 `ETag`；原文件不压缩不转码，`Content-Disposition` 可带按标准编码的原名。
- 完整响应：200，长度 = 完整 `sizeBytes`。App 请求不带 Range 的预览照常使用 200；`Cache-Control: private, no-store` 或等价禁止原文件持久缓存，且不得返回历史缩略图充当原图。
- 范围响应：`Range: bytes=offset-` 或合法闭区间。服务端只需支持单段；若满足则 206 带 `Content-Range: bytes start-end/size`，`start` 必须等于请求 offset、`size` 必须等于 `sizeBytes`，终止偏移对 App 的分段/保存续传必须为 `sizeBytes - 1`（剩余全量）。`Content-Length` 必须等于本段字节数。App 的 RestoreEngine 只发出开放区间 `bytes=offset-`；播放器使用自己的标准范围请求。
- `If-Range` 带上次强 ETag：仍匹配才 206/续传；不匹配按完整 200 返回。App 收到 200 即丢弃旧部分字节从头写；收到不合法范围、起始不符、总数不符或 ETag 不一致会从头重试。空文件/超过声明范围被拒绝；416 在保存 offset>0 时触发清空旧部分并重试。完整下载必须最终复算大小与 `sha256` 等于 10.3。
- 文件以第一个未移除备份目录为唯一读取来源；该目录文件在发响应头前不可读时不切换到其他备份目录，也不能降级到 staging/未校验或目录外文件。响应开始后源文件变化则中止该响应，不能拼两段内容；所有失败都不得改备份状态/文件/日志。不存在可读的首选目录副本返回 404 `LIBRARY_MEDIA_UNAVAILABLE`，不能返回 200 空体。
- App 保存的 Range 续传依据实际已写连续字节、存下的 ETag 和最终 SHA；`restore_staging` 内的未完成字节不算离线缓存。视频播放不预读整段，不把完整原件写入磁盘缓存。

### 10.6 App 本地保存与联调检查

- “保存到手机”不是后端接口：App 在 `confirmSave` 前做容量预检，把固定清单写入 Room v2 `restore_tasks/restore_items`，启动独立 `RestoreForegroundService`；下载→校验→系统图集发布完全本地，服务器无需下载/保存端点。保存不新增 `operations`、上传会话或 `backup_logs`，也不自动调用状态写回。自 App 1.4 (5) 起，`RUNNING/PAUSED_SYSTEM` 活动任务仍显示在线页进度；终态任务由同一份现有 Room 行映射为本机“保存到手机”日志，与服务器 `backup_logs` 合并展示，不新增服务器 DTO/接口/表/数据库版本。删除本机保存日志只删除已终止的本地任务记录，不删已保存到手机的文件、不影响服务器日志/备份状态。
- 保存成功后 App 仅刷新本地 MediaStore 与既有 `POST /api/v1/media/status` 状态确认；若服务端仅部分目录已校验，该项继续按原规则显示蓝色 `k/n`。用户可重试的是本地失败项，不创建服务器重试操作，除非用户之后在本地图集主动发起原备份重试。
- 契约测试覆盖：Bearer 目录与视频 Range 头、路径/游标编码、无令牌 URL、DTO 严格性、416/404 错误映射、Range 决策、恢复进度和容量预检。正式后端已按本节完成真实联调；App 和真实后端的验证证据见 [App 验证第 11、12 节](VERIFICATION.md)、[后端验证第 9、10 节](../../backEnd/docs/VERIFICATION.md) 及 IB-REQ-001 AC-22～AC-32。正式接口已不再预期根路由 404；未知路由仍按统一错误包络返回 `NOT_FOUND`。真实保存端到端实测仅覆盖模拟器中的 2 图片（JPEG）+ 1 视频（H.264/MP4）；后续真机覆盖 HEIC 缩略图和已有保存日志显示，没有在真机重放新保存/取消/重试及其他格式/故障注入，仍是未验证边界。
