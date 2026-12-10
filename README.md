# ShortLink · 短链接服务

基于 Spring Boot 3 的短链接服务，支持长链转短链、302 跳转、访问统计与 IP 维度限流。

本仓库除业务代码外，还包含**完整的部署、压测与故障演练记录**，用于验证服务在生产形态下的可用性与容量边界。

## 技术栈

| 层 | 选型 |
|---|---|
| 运行时 | Linux（Ubuntu Server 22.04）、OpenJDK 17 |
| 框架 | Spring Boot 3.2.5、Spring MVC、JdbcTemplate |
| 存储 | MySQL 8.0（持久化）、Redis 6.0（缓存 + 计数 + 限流） |
| 构建 | Maven |
| 部署 | Jar 包 + systemd 托管 |

## 功能

- **短码生成**：自增 ID + Base62，`short_code` 唯一索引兜底，支持自定义别名
- **跳转**：`302` 重定向，缓存未命中回源并写缓存，空值缓存防穿透
- **统计**：Redis `INCR` 实时计数，`@Scheduled` 定时批量落库，`ON DUPLICATE KEY UPDATE` 保证幂等
- **限流**：拦截器 + Redis 固定窗口计数（key 按 IP + 分钟分桶，阈值可配置）；已知缺陷 SL-01：窗口边界可放行 2 倍阈值
- **统一异常**：`@RestControllerAdvice` 统一 JSON 响应；已知缺陷 SL-03：未设置 HTTP 状态码，业务错误一律返回 200

## 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/links` | 生成短链，body: `{"longUrl":"...","customAlias":"..."}` |
| GET | `/{shortCode}` | 跳转（302） |
| GET | `/api/links/{shortCode}/stats` | 查询总 PV |
| GET | `/api/links/{shortCode}/info` | 查询短链详情 |

## 部署形态

```
/opt/shortlink/
├── app/app.jar      应用包（固定命名）
├── logs/            运行日志
└── backup/          预留备份目录
```

由 systemd 托管，关键参数：

| 参数 | 作用 |
|---|---|
| `Restart=always` | 任何原因退出都重启 |
| `RestartSec=5` | 重启间隔，避免抖动式重启 |
| `SuccessExitStatus=143` | 正常停止不误判为失败 |
| `After/Wants` | 保证 MySQL、Redis 先就绪 |

## 压力测试结果

环境：VMware 虚拟机 **2 核 / 4 G**，JVM `-Xms256m -Xmx512m`，应用与 MySQL、Redis 同机部署。

测试命令：`ab -n 5000 -c 100 http://127.0.0.1:8080/1`

| 轮次 | QPS | 平均响应 | P99 | Failed |
|---|---|---|---|---|
| 1 | 979.64 | 100.3 ms | 342 ms | 0 |
| 2 | 1327.79 | 75.3 ms | 136 ms | 0 |
| 3 | 1492.74 | 66.9 ms | 111 ms | 0 |
| **中位数** | **1327.79** | **75.3 ms** | **136 ms** | **0** |

**瓶颈定位**：`vmstat` 显示压测期间 CPU 接近满载（us+sy ≈ 98–100%，idle ≈ 0–5%），运行队列峰值 5，超过 2 核 CPU 数，请求处于排队状态。瓶颈为单机混部下每请求 3 次 Redis 往返 + 1 次 MySQL 写入的系统调用开销。

> 尝试过将 HikariCP 连接池由默认 10 调至 20，QPS 反而下降，该假设被证伪并记录在压测报告中。

## 故障演练结论

| 场景 | 现象 | 暴露的问题 |
|---|---|---|
| 停 Redis | 请求挂起 **60 秒**后返回 `{"code":500}`，HTTP 状态码为 200 | 无降级、慢失败；状态码与 body 不一致 |
| 停 MySQL | 挂起 **30 秒**后返回 **404「短链不存在」** | 异常被 `catch (Exception e) { return null; }` 吞掉，故障伪装成业务结果 |
| 端口占用 | `Port 8080 was already in use` | 已用 `ss -lntp` + `lsof -i:8080` 完成定位 |

完整记录见 [docs/incident-log.md](docs/incident-log.md)。

## 数据一致性验证

压测累计 4 万次跳转后核对：

```
t_link_access_log  : 40202 行
t_link_stats_daily : short_code=1, stat_date=2026-12-05, pv=40202
```

明细条数与统计 PV 完全相等，验证 Redis 计数 → 定时批量落库链路无丢失、无重复累加（联合唯一索引幂等生效）。

## 接口测试

以接口测试为主线，覆盖 4 个接口的功能、异常与误用场景，并对缓存、统计落库、限流三条链路做一致性验证。

| 项目 | 结果 |
|---|---|
| 用例设计 | 46 条（正常 18 / 边界 12 / 异常 10 / 误用 6），Postman 集合可一键回归 |
| 缺陷 | 8 条（P2 四条、P3 四条），含根因定位与修复建议，见 [docs/bug-list.md](docs/bug-list.md) |
| 数据一致性 | 压测 4 万次跳转后，访问明细 40202 行 = 统计 PV 40202，无丢失无重复 |
| 容量边界 | 三轮 `ab` 中位数 1327 QPS / P99 136ms / Failed 0，瓶颈为 2 核 CPU 排队 |
| 故障注入 | 停 Redis 挂起 60s 返回 500 但 HTTP 200；停 MySQL 挂起 30s 返回 404「短链不存在」 |

回归命令：

```bash
# Postman 集合回归：只跑冒烟与异常两组（9 请求 / 22 断言），03 组为缺陷复现留着单独执行
newman run postman/shortlink.postman_collection.json -f 01-Smoke -f 02-Exception
```

### 缺陷复现实证

| 编号 | 证据 | 结论 |
|---|---|---|
| SL-03 | ![sli03](docs/screenshots/15-sli03.png) | HTTP 200 却返回 `code:400` |
| SL-05 | ![sli05](docs/screenshots/16-sli05.png) | 3 次详情查询把 PV 从 2 抬到 5 |
| SL-06 | ![sli06](docs/screenshots/17-sli06.png) | 中文别名生成成功，访问返回 `code:999` |
| SL-07 | ![sli07](docs/screenshots/18-sli07-api-consistency.png) | 同短码 stats=200，info=404 |
| SL-01 | ![sli01](docs/screenshots/19-sli01.png) | 59 秒与跨分钟后各放行 3 次，两个分桶 key |
| SL-08 | ![sli08](docs/screenshots/22-long-url.png) | 3020 字符链接返回 500，响应体含 `Data too long for column 'long_url'` |

## 文档与证据

| 内容 | 位置 |
|---|---|
| 接口测试用例集（46 条） | [docs/test-cases.md](docs/test-cases.md) |
| 缺陷清单（6 条，含复现步骤） | [docs/bug-list.md](docs/bug-list.md) |
| 接口测试报告 | [docs/test-report.md](docs/test-report.md) |
| Postman 集合 | [postman/shortlink.postman_collection.json](postman/shortlink.postman_collection.json) |
| 部署手册（环境、建表、构建、托管、日常运维命令） | [deploy/deploy.md](deploy/deploy.md) |
| systemd unit 文件 | [deploy/shortlink.service](deploy/shortlink.service) |
| 压力测试报告（含被证伪的假设） | [docs/pressure-test-report.md](docs/pressure-test-report.md) |
| 故障与排障记录（8 条） | [docs/incident-log.md](docs/incident-log.md) |
| ab / vmstat 原始输出 | [docs/ab-raw-output.txt](docs/ab-raw-output.txt) |
| 截图拍摄脚本 | [docs/screenshot-guide.md](docs/screenshot-guide.md) |
| 运行截图 | [docs/screenshots/](docs/screenshots/) |

### 关键截图

systemd 崩溃自愈（`kill -9` 后 5 秒自动拉起，PID 由 9867 变为 9924）：

![systemd 自愈](docs/screenshots/06-systemd-selfheal.png)

三轮压测结果：

![压测三轮](docs/screenshots/08-benchmark-3rounds.png)

数据一致性（访问明细与统计 PV 相等）：

![数据一致性](docs/screenshots/07-data-consistency.png)

CPU 瓶颈定位：

![vmstat](docs/screenshots/09-vmstat.png)

## 已知问题

| 问题 | 影响 | 计划 |
|---|---|---|
| SL-05 详情接口复用跳转逻辑 | `/info` 查询会写访问明细并累加 PV，统计口径被污染 | 拆只读方法，查询不计入 PV |
| SL-06 自定义别名无字符集校验 | 别名可含中文/特殊字符，生成后访问返回 200 + `code=999`，短链实质不可用 | 校验 `^[a-zA-Z0-9]{1,32}$` + 保留字过滤 |
| SL-07 查询接口口径不一致 | 不存在的短码，`/stats` 返回 200 + PV 0，`/info` 返回 404 | 统一 404 语义并写入接口规范 |
| SL-08 `longUrl` 无长度校验 | 超 2048 字符时返回 500，响应体含 `Data too long for column 'long_url'`，外泄表结构 | 入口限长 2048 + 异常信息脱敏 |
| SL-01 限流为固定窗口 | 跨分钟边界放行 2 倍阈值，不具备精确配额语义 | 改 `ZSET` 滑动窗口或令牌桶 |
| 访问日志同步 `INSERT` | 每请求一次 DB 写，抬高系统调用与 IO | 改 `@Async` 异步或批量落库 |
| 全局异常处理器未设 `@ResponseStatus` | HTTP 状态码恒为 200，监控无法按状态码告警 | 对齐状态码与 body 错误码 |
| Redis 客户端超时沿用默认 60 秒 | 依赖故障时慢失败，易耗尽线程池 | 缩短至 2 秒并做降级回源 |
| 日志以单文件 append 写入 | 无滚动策略，长期运行有打满磁盘风险 | 接入 logback 按天滚动 |
| `uv` 字段固定为 0 | 仅实现 PV，未实现 UV 去重 | 后续用 HyperLogLog 实现 |

## 本地运行

```bash
# 建库建表见 deploy/deploy.md
mvn clean package -DskipTests
java -jar target/shortlink-0.0.1-SNAPSHOT.jar
```

访问 <http://localhost:8080/>
