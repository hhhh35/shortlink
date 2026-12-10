# 短链接服务 · 接口测试报告

| 项目 | 内容 |
|---|---|
| 被测系统 | ShortLink 短链接服务（Spring Boot 3.2.5 + MySQL 8.0 + Redis 6.0） |
| 被测版本 | `shortlink-0.0.1-SNAPSHOT`，commit `<填 commit>` |
| 测试类型 | 接口功能测试、异常与误用测试、缓存与数据一致性验证、容量与故障注入验证 |
| 测试周期 | 2026-06 ~ 2026-09 |
| 测试环境 | VMware 虚拟机 2 核 4G，Ubuntu 22.04 Server，OpenJDK 17，MySQL 8.0，Redis 6.0，systemd 托管，JVM `-Xms256m -Xmx512m` |
| 测试工具 | Postman（集合 + 断言）、curl、ab、vmstat、mysql-client、redis-cli、DevTools |
| 测试范围 | 4 个接口：`POST /api/links`、`GET /{shortCode}`、`GET /api/links/{code}/info`、`GET /api/links/{code}/stats`；覆盖缓存、统计落库、IP 限流三条链路 |

## 一、测试策略

1. **接口功能**：按等价类划分出正常 / 边界 / 异常 / 误用四类，用 Postman 集合固化为可回归用例，断言覆盖状态码、业务码、字段结构与关键取值。
2. **逻辑正确性**：不只验证「能返回」，重点验证副作用——跳转是否产生明细、PV 是否只由真实跳转产生、缓存命中是否影响计数。
3. **数据一致性**：以 MySQL 中 `t_link_access_log` 明细条数为基准，与 `t_link_stats_daily.pv` 交叉核对，验证 Redis 计数 → 定时落库链路。
4. **容量与故障**：`ab` 压测确定容量边界，`vmstat` 定位瓶颈资源；停依赖（Redis / MySQL）做故障注入，观察失败形态是否可运维。

## 二、用例执行情况

| 类型 | 设计 | 执行 | 通过 | 失败 | 阻塞 |
|---|---|---|---|---|---|
| 自动化回归（Postman 集合 01+02） | 9 | 9 | 9 | 0 | 0 |
| 手工缺陷验证（限流跨窗、超长入参、别名字符集） | 6 | 6 | 0 | 6 | 0 |
| 一致性复测（4 万次压测后核对） | 1 | 1 | 1 | 0 | 0 |
| **已执行合计** | — | **16** | **10** | **6** | 0 |
| 设计集总数 | **46** | — | — | — | — |

> 自动化回归 22 条断言全部通过（`Assertions 22/22`，执行方式见 README）。
> 「手工缺陷验证」6 条失败即缺陷复现成功，其失败在预期之内，计入缺陷不计为用例设计缺陷。

## 三、缺陷情况

| 编号 | 等级 | 标题 | 状态 |
|---|---|---|---|
| SL-01 | P2 | 限流固定窗口，跨分钟边界放行 2 倍阈值 | 遗留（已给方案） |
| SL-02 | P3 | 访问明细同步写库，并发响应线性劣化 | 遗留（已给方案） |
| SL-03 | P3 | 业务错误一律 HTTP 200 | 遗留（已给方案） |
| SL-04 | P3 | 空值缓存 60s 致新建短码短时不可见 | 遗留（已给方案） |
| SL-05 | P2 | 详情查询污染 PV 与访问明细 | 待修 |
| SL-06 | P2 | 别名无字符集校验，生成死链 | 待修 |
| SL-07 | P3 | 不存在的短码在 stats 与 info 口径不一致 | 待修 |
| SL-08 | P2 | longUrl 无长度校验，超长时 JDBC 异常原文外泄 | 待修 |

明细与复现步骤见 [bug-list.md](bug-list.md)。

## 四、关键结论

1. **功能链路可用**：生成 → 302 跳转 → 统计查询主流程在正常与边界输入下均正确，302 的 `Location` 与原始长链完全一致，无编码丢失。
2. **统计数据可信度受接口设计影响**：PV 的写入点有两处（跳转、详情查询），SL-05 未修复前，查询行为会污染统计口径，报表数据需按「跳转次数」而非「详情查询次数」解读。
3. **限流不具备严格语义**：固定窗口实现在窗口边界可放行 2 倍阈值，对防刷场景的保护是「粗糙有效」，不能作为精确配额使用。
4. **容量边界明确**：三轮 `ab -n 5000 -c 100` 中位数 **1327 QPS / 平均 75.3 ms / P99 136 ms / Failed 0**，瓶颈为 2 核 CPU 排队（`us+sy≈98%`，队列峰值 5），非连接池；连接池 10→20 后 QPS 反降，假设被证伪。
5. **故障形态不可运维**：停 Redis 请求挂起 60 秒后返回 `code=500` 而 HTTP 仍 200；停 MySQL 挂起 30 秒后返回 404「短链不存在」，异常被吞后伪装成业务结果——监控无法据此告警，属上线前必须整改项。
6. **数据一致性通过**：压测累计 4 万次跳转后，`t_link_access_log` 40202 行与 `t_link_stats_daily.pv=40202` 完全相等，无丢失、无重复累加，联合唯一索引幂等生效。

## 五、遗留风险与建议

| 风险 | 影响 | 建议 | 优先级 |
|---|---|---|---|
| 依赖故障时慢失败（Redis 超时沿用默认 60s） | 线程池被拖垮，级联超时 | 超时缩至 2s + 降级回源 | 高 |
| 业务错误全 200 | 监控与告警失效 | 对齐 HTTP 状态码 | 高 |
| 详情接口污染 PV | 统计口径错误 | 拆分只读方法 | 高 |
| 别名无校验 | 死链、脏数据 | 字符集 + 保留字校验 | 高 |
| 查询接口口径不一致 | 调用方无法区分「不存在」与「未访问」 | 统一 404 语义并写入接口规范 | 中 |
| 同步写库 | CPU 与 IO 随 QPS 线性增长 | `@Async` 或批量落库 | 中 |
| 日志单文件 append | 长期运行打满磁盘 | logback 按天滚动 | 中 |
| 未实现 UV | 无法区分独立访客 | HyperLogLog | 低 |

## 六、附件

| 内容 | 位置 |
|---|---|
| 用例集（46 条） | [test-cases.md](test-cases.md) |
| 缺陷单（6 条） | [bug-list.md](bug-list.md) |
| Postman 集合 | [../postman/shortlink.postman_collection.json](../postman/shortlink.postman_collection.json) |
| 压测报告与原始输出 | [pressure-test-report.md](pressure-test-report.md)、[ab-raw-output.txt](ab-raw-output.txt) |
| 故障与排障记录（8 条） | [incident-log.md](incident-log.md) |
| 运行截图 | [screenshots/](screenshots/) |

### 缺陷复现实证截图

| 编号 | 截图 | 关键证据 |
|---|---|---|
| 冒烟 | [10-smoke.png](screenshots/10-smoke.png) | 生成 `shortCode=8` → 302 → stats/info 的 PV 均为 1 |
| SL-03 | [11-sli03.png](screenshots/11-sli03.png) | `HTTP/1.1 200` 但 body 为 `code:400` |
| SL-05 | [12-sli05.png](screenshots/12-sli05.png) | 基线 PV=2；3 次 `/info` 后 PV=5，且 info 自身返回的 PV 依次 2→3→4 |
| SL-06 | [13-sli06.png](screenshots/13-sli06.png) | 生成 `code:200`，访问返回 `HTTP 200` + `code:999` |
| SL-07 | [14-sli07-api-consistency.png](screenshots/14-sli07-api-consistency.png) | 同短码 `999`：stats=200/PV 0，info=404 |
| SL-01 | [15-sli01.png](screenshots/15-sli01.png) | 阈值探针 `302 302 302 429`；59 秒与跨分钟后各 `302 302 302`；两个相邻分桶 key |
| SL-08 | [18-long-url.png](screenshots/18-long-url.png) | 3020 字符链接返回 500，响应体含 `Data too long for column 'long_url'` |
| 回归 | [16-postman-run.png](screenshots/16-postman-run.png) | Postman 集合 01+02：9 请求 / 22 断言全通过 |
