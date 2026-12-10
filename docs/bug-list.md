# 短链接服务 · 缺陷清单

- 被测版本：`shortlink-0.0.1-SNAPSHOT`（master）
- 环境：Ubuntu 22.04 / OpenJDK 17 / MySQL 8.0 / Redis 6.0，`http://<host>:8080`
- 等级定义：P1 功能不可用 / P2 数据或安全受影响 / P3 体验或健壮性 / P4 建议
- 状态定义：待修 → 修复中 → 已修复（待回归）→ 关闭 / 遗留（有明确不修理由）

## 汇总

| 编号 | 等级 | 标题 | 状态 |
|---|---|---|---|
| SL-01 | P2 | 限流为固定窗口，跨分钟边界放行量达阈值 2 倍 | 遗留（已给方案） |
| SL-02 | P3 | 访问明细在请求线程内同步 INSERT，并发下响应线性劣化 | 遗留（已给方案） |
| SL-03 | P3 | 全局异常处理未设 HTTP 状态码，业务错误一律返回 200 | 遗留（已给方案） |
| SL-04 | P3 | 空值缓存 60s 导致新建短码短时不可见 | 遗留（已给方案） |
| SL-05 | P2 | 详情查询接口调用跳转逻辑，会写访问明细并累加 PV | 待修 |
| SL-06 | P2 | 自定义别名无字符集校验，可生成无法访问的死链 | 待修 |
| SL-07 | P3 | 不存在的短码在 stats 与 info 两接口口径不一致 | 待修 |
| SL-08 | P2 | longUrl 无长度校验，超长时数据库异常原文回传客户端 | 待修 |

---

## SL-01 限流固定窗口，跨分钟边界放行 2 倍阈值（P2）

**前置**：限流阈值 `shortlink.rate-limit.max-per-minute=60`，同一 IP。

**复现步骤**
```bash
# 第 59 秒发起 60 次请求
for i in $(seq 1 60); do curl -s -o /dev/null -w "%{http_code} " http://<host>:8080/1; done
# 等过分钟边界（第 61 秒）再发起 60 次
sleep 2
for i in $(seq 1 60); do curl -s -o /dev/null -w "%{http_code} " http://<host>:8080/1; done
```

**期望**：任意连续 60 秒内放行不超过 60 次，第 61 次返回 429。
**实际**：两个 1 分钟窗口各放行 60 次，跨越边界时实际放行 120 次，等于阈值 2 倍。
**根因**：`RateLimitInterceptor.java:31-39`，key 为 `short:limit:{ip}:{当前分钟}`，`INCR` + 首次请求设 `expire 60s`，属固定窗口计数；窗口切换瞬间旧窗口额度未使用完即清零。
**建议**：改滑动窗口（`ZSET` 存时间戳，`ZREMRANGEBYSCORE` 清窗口外、`ZCARD` 判阈值）或令牌桶；不改则需把「每分钟」语义在接口文档中明确为固定窗口。
**为什么未修**：滑动窗口每次请求多 2 次 Redis 往返，当前压测已受 CPU 排队约束（见压测报告），列入重构排期。

---

## SL-02 访问明细同步写库，并发下响应时间线性增长（P3）

**前置**：`ab -n 5000 -c 100`。

**复现步骤**
```bash
ab -n 5000 -c 100 http://<host>:8080/1
```

**期望**：响应时间随并发上升为亚线性，P99 平稳。
**实际**：每次跳转都在请求线程内同步 `INSERT t_link_access_log`，并发升高后响应时间随写入量线性增长；压测期间 CPU `us+sy≈98%`、运行队列峰值 5（2 核），瓶颈为单机混部下的系统调用开销。
**根因**：`ShortLinkService.java:67-69`，`recordStatistics()` 中同步 `repository.saveAccessLog(...)`，未异步、未批量。
**建议**：明细改 `@Async` 线程池写入或先入 Redis List 再批量落库；统计口径保留 Redis `INCR` 实时值。
**佐证**：把 HikariCP 连接池 10→20 后 QPS 反而下降，连接池不是瓶颈，该假设被证伪（见 `docs/pressure-test-report.md`）。

---

## SL-03 业务错误一律 HTTP 200，状态码与 body 不一致（P3）

**复现步骤**
```bash
curl -i -X POST http://<host>:8080/api/links -H "Content-Type: application/json" -d '{"longUrl":""}'
curl -i http://<host>:8080/api/links/zzzzNotExist/info
```

**期望**：参数错误 400、资源不存在 404、别名冲突 409，HTTP 状态码与业务码一致。
**实际**：HTTP 200，body 为 `{"code":400,...}` / `{"code":404,...}` / `{"code":500,"message":"别名已被占用，请换一个"}`。
**根因**：`GlobalExceptionHandler.java` 用 `@RestControllerAdvice` 返回 `Map`，未加 `@ResponseStatus` 或 `ResponseEntity`；controller 内业务失败也直接 `put("code", ...)` 返回。
**影响**：网关、监控、告警无法按状态码归类，失败请求被统计为成功。
**建议**：返回 `ResponseEntity.status(...)`，或异常类上标 `@ResponseStatus`；body 保留业务码供前端区分。

---

## SL-04 空值缓存 60s 导致新建短码短时不可见（P3）

**复现步骤**
```bash
curl -s http://<host>:8080/zzz999            # 1) 查询不存在的短码 → 写入空值缓存
curl -s -X POST http://<host>:8080/api/links -H "Content-Type: application/json" \
     -d '{"longUrl":"https://example.com/x","customAlias":"zzz999"}'
curl -s -o /dev/null -w "%{http_code}\n" http://<host>:8080/zzz999   # 2) 60 秒内仍 404
```

**期望**：新短码创建后立即可访问。
**实际**：60 秒内持续返回 404，空值缓存过期后才正常跳转。
**根因**：`ShortLinkService.java:60` 对不存在的短码写 `set(redisKey, "", 60s)` 防穿透；`createShortLink()` 成功后未删除该 key。
**判定**：本期按「防穿透的已知代价」处理，不阻塞上线；但属于可低成本修复项。
**建议**：`createShortLink()` 成功后 `redisTemplate.delete("short:link:" + shortCode)`；同时把空值 TTL 降到 10-30 秒。

---

## SL-05 详情查询接口会累加 PV、写访问明细（P2）

**复现步骤**
```bash
# 1) 生成或选一个已有短码，读取当前 PV
curl -s http://<host>:8080/api/links/1/stats          # 记 totalPv = N
# 2) 连续调用详情接口 3 次（不是跳转）
for i in 1 2 3; do curl -s http://<host>:8080/api/links/1/info > /dev/null; done
# 3) 等 10 秒后再查
sleep 10; curl -s http://<host>:8080/api/links/1/stats   # 期望仍为 N
```

**期望**：查询类接口幂等，不改变任何统计数据。
**实际**：`totalPv` 增加 3，`t_link_access_log` 多 3 条记录（IP 固定 127.0.0.1，UA 为 `Query-Tool`）。
**根因**：`ShortLinkController.java:79` 详情接口复用了 `getLongUrlByShortCode(shortCode, "127.0.0.1", "Query-Tool", null)`，该方法的缓存命中与回源分支都会调用 `recordStatistics()`（`ShortLinkService.java:49,58`）。
**影响**：运营查询会把 PV 越查越高，统计数据不可信；与「PV 仅统计真实跳转」的口径冲突。
**建议**：拆出只读方法 `getLongUrlForQuery()` 不复用跳转逻辑；或给 `getLongUrlByShortCode` 增加 `boolean record` 参数。

---

## SL-06 自定义别名无字符集校验，生成死链（P2）

**复现步骤**
```bash
curl -s -X POST http://<host>:8080/api/links -H "Content-Type: application/json" \
     -d '{"longUrl":"https://example.com/cn","customAlias":"中文别名"}'
curl -s -i http://<host>:8080/中文别名      # 实测：HTTP 200 + code 999
```

**期望**：生成阶段即拒绝不符合路由规则的别名（`[a-zA-Z0-9]`），返回明确提示。
**实际**：生成返回 `code=200`、`shortCode=中文别名` 并写入数据库；但访问时路由 `@GetMapping("/{shortCode:[a-zA-Z0-9]+}")` 无法匹配，请求落入全局异常处理，返回 **HTTP 200 + `{"code":999,"message":"系统繁忙，请稍后再试"}`**——既不是 404，也没有任何指向「别名非法」的提示，短链实质不可用。
**根因**：`ShortLinkService.java:20` 仅判空与是否已占用，无格式校验；路由正则与入库规则两处约束不一致，且路由未匹配的异常被 `GlobalExceptionHandler` 的 `Exception` 分支吞成 999。
**影响**：用户拿到「生成成功」的提示却永远打不开；错误信息误导为系统故障，难以自助排查。
**建议**：别名加 `^[a-zA-Z0-9]{1,32}$` 校验并做保留字过滤（`api`、`actuator` 等），与路由正则抽成同一常量。

---

## SL-07 同一不存在的短码，stats 与 info 口径不一致（P3）

**复现步骤**
```bash
curl -s -i http://<host>:8080/api/links/999/stats
curl -s -i http://<host>:8080/api/links/999/info
```

**期望**：两个接口对「资源不存在」给出同一口径，要么都 404，要么都返回明确空值并在文档说明。
**实际**：
- `/stats` → `HTTP 200` + `{"code":200,"totalPv":0,"shortCode":"999"}`，表现像「短码存在且没被访问过」
- `/info` → `HTTP 200` + `{"code":404,"message":"短链接不存在"}`

同一资源、同一时刻，一个说正常、一个说不存在。
**根因**：`ShortLinkController.java:66-73`，`getStats()` 不校验短码存在性，直接返回 `getStats(shortCode)` 的结果；`ShortLinkRepository.getTotalPvByShortCode()` 对无记录返回 0，业务码固定写死 200。而 `getLinkInfo()`（`:76-88`）做了 `null` 判断并返回 404。
**影响**：调用方无法区分「短码不存在」与「短码存在但从未被访问」，前端只能把两种完全不同的情况都渲染成「0 次访问」，用户拿一个错别字短码永远不知道自己错了。
**建议**：`getStats()` 前置存在性校验，不存在返回 404；并把「查询接口对不存在资源的响应」写进接口规范，避免每个接口各写一套。

---

## SL-08 longUrl 无长度校验，超长时数据库异常原文回传（P2）

**前置**：`long_url` 字段为 `VARCHAR(2048)`，生成接口只校验非空。

**复现步骤**
```bash
# 构造 3000 字符以上的链接（实际提交 3020 字符）
curl -s -X POST http://<host>:8080/api/links -H "Content-Type: application/json" \
     -d '{"longUrl":"https://example.com/aaaaaaaa...（补足 3000 个 a）"}'
```

**期望**：入口校验长度，返回 400 + `链接长度超过 2048 字符`，不触达数据库。
**实际**：返回 `{"code":500,"message":"PreparedStatementCallback; Data truncation: Data too long for column 'long_url' at row 1"}`。
**根因**：两处叠加——
1. `ShortLinkController.java:29-34` 只判 `null` 与 `isEmpty()`，无长度约束，非法数据直达 DAO；
2. `GlobalExceptionHandler.java` 的 `handleRuntimeException` 把 `e.getMessage()` 原样塞进响应，`DataIntegrityViolationException` 是 `RuntimeException` 子类，于是 JDBC 异常文本整段外泄。

**影响**：
- 暴露表结构（字段名 `long_url`）、持久层实现（`PreparedStatementCallback`、`Data truncation`），可被用于探测数据库类型与字段长度，属信息泄漏；
- 客户端拿到 500 无从判断是自己参数非法还是服务端故障，无法自助纠正；
- 异常路径比正常路径贵得多（走到了 DB 才失败），可被用于低成本放大异常日志。

**同类表现**：`customAlias` 未限长（字段 `short_code VARCHAR(16)`），实测提交 18 字符别名（`smoke1796891490970`）同样返回 500，响应体含 `Data too long for column 'short_code'`。同一处缺失校验导致两个字段都存在该问题。

**建议**：入口层加 `longUrl.length() <= 2048` 校验并返回 400；`GlobalExceptionHandler` 对未预期异常统一返回固定文案（如 `系统繁忙`），异常详情只进日志不进响应体。

---

## 缺陷分布

| 等级 | 数量 | 已修复 | 遗留 | 待修 |
|---|---|---|---|---|
| P2 | 4 | 0 | 1（SL-01） | 3（SL-05、SL-06、SL-08） |
| P3 | 4 | 0 | 3（SL-02、SL-03、SL-04） | 1（SL-07） |
| 合计 | 8 | 0 | 4 | 4 |

> 说明：本项目为个人测试实践，缺陷以「定位 + 根因 + 修复建议」交付，未提交代码修复；
> 遗留项均在 README「已知问题」与缺陷单中同步登记，避免「测完就不管」。
