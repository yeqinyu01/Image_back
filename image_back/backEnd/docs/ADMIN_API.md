# ImageBack 管理员 HTTP 接口

这些接口只供 `admin.html` 使用，**不是** App 客户端 API 的一部分。客户端访问令牌 Bearer 不能调用管理员接口；管理员 Cookie 也不能调用 App 的 state/operations/uploads 等接口。唯一共用的是 `/api/v1/logs*`：它既接受 App Bearer，也接受管理员 Cookie（写操作需 CSRF）。

统一响应：成功为 JSON；错误为 `{ "error": { "code", "message", "retryable" } }`。`UNAUTHENTICATED`=401、`CSRF_FAILED`=403、`INVALID_INPUT`=422、`NOT_FOUND`=404、`RATE_LIMITED`=429。

## 1. 管理员会话

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/v1/admin/session` | 公开/只读 cookie | `{authenticated, setupRequired, csrfToken?, expiresAt?}`；不含口令/设置码；用于页面加载时判断是否已登录及是否首次设置 |
| POST | `/api/v1/admin/session` | 公开 | 未配置管理员时 body `{setupCode,password}`；已配置时 body `{password}`（setupCode 被忽略，不是凭据）。成功后 `Set-Cookie: ib_admin=<random>; Path=/; HttpOnly; SameSite=Strict; Max-Age=43200`，返回 `{authenticated:true, configuredNow, csrfToken, expiresAt}`，不返回 cookie token。scrypt 口令、5 次失败/30 秒限速并延迟 |
| DELETE | `/api/v1/admin/session` | Cookie+CSRF | 删除当前管理员会话并清 Cookie |
| POST | `/api/v1/admin/password` | Cookie+CSRF | `{currentPassword,newPassword}`；验证当前口令，新口令 10–128 字符；只保留当前管理员会话，其他管理员会话全部失效 |

管理员 Cookie 只用于 `/api/v1/admin/*` 和日志只读/删除。除 `GET` 外所有管理员写请求都必须在请求头带 `X-CSRF-Token: <登录返回的 csrfToken>`；缺失/错误返回 `CSRF_FAILED`，不执行写操作。

首次管理员设置码仅存在内存；设置成功后立即清空；重启已配置的管理员数据库不会再生成或接受设置码。忘记口令用本机 `npm run admin:reset -- --data-dir <dir>`（先停止后端），再重启取新的控制台设置码。

## 2. 总览与设置

### `GET /api/v1/admin/overview`

返回管理页面所用非敏感摘要：版本、当前/保存的监听地址、`restartRequired`、是否配置客户端令牌/管理员、目标、健康、副本/操作/日志/上传/复核计数、当前补齐状态、诊断目录说明。**绝不返回客户端令牌明文、管理员口令或哈希记录**。

### `GET /api/v1/admin/settings`

`{ settings, restartRequired, active }`。`settings` 是已保存的全部运行参数（见 README 默认值表）；`active` 是当前进程实际值（`host,port,diagnosticsDir`）。`restartRequired` 只比较影响监听的字段。

### `PUT /api/v1/admin/settings`

Body 是以下字段的任意非空子集（未知字段拒绝）：`host, port, chunkSizeBytes, maxFileSizeBytes, globalCopyConcurrency, perMediaCopyConcurrency, normalRetries, retryBaseMs, retryMaxMs, backfillRetryMaxMs, verificationConcurrency, diagnosticsDir`。类型/范围校验严格，不合法则 422 且不改任何设置；`diagnosticsDir` 更改时会建目录并实际写/删探针，不可写拒绝。响应同 GET。保存后新值持久化；并发、重试等读取即时采用，host/port/diagnostics 在下一次进程启动生效。

## 3. 备份目标目录

| 方法 | 路径 | Body | 结果 |
|---|---|---|---|
| GET | `/api/v1/admin/targets`（查询 `includeRemoved=1`、`probe=0`） | — | 默认只列未移除；默认对未移除目录执行真实健康探测并持久化 `last_*`；`probe=0` 只读上次结果；`includeRemoved=1` 同时显示已移除配置 |
| POST | `/api/v1/admin/targets` | `{displayName,path,enabled?=true}` | 201 + 目标 DTO；路径必须已存在绝对目录、非磁盘根、与 dataDir 及其他未移除目标不重叠、通过可写/回读/无覆盖原子提交探针 |
| PATCH | `/api/v1/admin/targets/{id}` | `{displayName?,enabled?}` | 修改显示名/启停；false→true 先探测，再把该目标既有 `VERIFIED` 副本置 `PENDING+recheck`（重新摘要核对，不自动补缺失）；true→false 保留文件/副本并刷新活动普通任务 |
| DELETE | `/api/v1/admin/targets/{id}` | — | 只设 `enabled=0, removed_at`；**不删文件/副本/历史**；目录路径以后可再次添加 |
| POST | `/api/v1/admin/targets/{id}/restore` | — | 清除 removed（路径必须仍存在、真实路径未变、不重叠、探测通过）；**保持停用**，需再 PATCH enabled=true 才会复核 |
| POST | `/api/v1/admin/targets/{id}/probe` | — | 重新探测并写健康缓存 |

目标 DTO：`{id, displayName, path, enabled, removedAt, createdAt, updatedAt, health:{ok,message,checkedAt,freeBytes}|null}`。`path` 是服务器规范化绝对/真实路径，只给管理员看。

健康探测在 `<root>/.imageback/tmp` 写小探针，执行 `fsync`、同卷硬链接、二次链接必须 `EEXIST`、回读相同，再清理；不创建用户图集/媒体名。

## 4. 令牌与补齐

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/v1/admin/client-token/rotate` | Cookie+CSRF | 生成 32 字节随机 base64url 客户端令牌，只此一次返回 `{token,rotatedAt}`；数据库只更新 `client_token_sha256`；旧令牌立即失效 |
| GET | `/api/v1/admin/backfill` | Cookie | 与 App `GET /settings/backfill` 同形（触发到期的持久计划检查） |
| POST | `/api/v1/admin/backfill/cancel` | Cookie+CSRF | 等价 App 关闭开关：取消活动计划，运行中写 `kind=backfill` 终态日志；控制 `enabled=0`；不自动将本轮起点置失效，保留已校验副本 |
| DELETE | `/api/v1/admin/backfill/doubtful/{mediaId}` | Cookie+CSRF | 与 App 删除补齐疑惑同义：只删除该媒体的后续旧文件补齐待办，持久排除；不删除备份文件、已校验副本或历史日志。重复删除已排除项幂等返回补齐 DTO |

管理员页面没有客户端令牌明文回显；轮换后只在本页 DOM 显示一次，切换标签/刷新即清除。`GET logs` 的列表/删除可继续用 Cookie 调用，写删除需 CSRF（与 App 的 Bearer 方式并存）。

## 5. 错误码增补

App 契约中的错误码保持不变。管理员额外可能看到：`CSRF_FAILED`(403)、`RATE_LIMITED`(429，retryable=true)、`INTERNAL_ERROR`(500，retryable=true，响应不泄露堆栈)。所有错误为统一 error envelope；Fastify 解析/Content-Type/体积错误也映射为 `INVALID_INPUT` 或分片路由 `CHUNK_REJECTED`。
