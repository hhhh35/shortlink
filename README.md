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
- **限流**：拦截器 + Redis 滑动窗口，按 IP 每分钟限制，阈值可配置
- **统一异常**：`@RestControllerAdvice` 统一 JSON 响应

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

## 文档与证据

| 内容 | 位置 |
|---|---|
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
