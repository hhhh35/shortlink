# 故障与排障记录

> 每条按「现象 → 排查 → 根因 → 处理 → 结论」记录，含真实报错原文。

---

## 记录 1 · 服务无法启动：VMware Authorization Service

**现象**
启动 VMware 报错：`VMware Workstation 无法连接到 VMware Authorization Service`。

**排查**

```powershell
Get-Service VMAuthdService          # Stopped / Automatic
Get-WinEvent -FilterHashtable @{LogName='System'; ProviderName='Service Control Manager'; Level=2}
# 事件 7000：由于下列错误，VMAuthdService 服务启动失败: 系统找不到指定的文件
Get-ItemProperty "HKLM:\SYSTEM\CurrentControlSet\Services\VMAuthdService" | Select ImagePath
# ImagePath = D:\1\vmware-authd.exe
```

`D:\1\` 目录不存在；实际文件在 `D:\VMware\vmware-authd.exe`。

**根因**
VMware 安装目录被从 `D:\1` 改名/移动到 `D:\VMware`，服务注册表 ImagePath 与注册表
`InstallPath` / `InstallPath64` 未随之更新。

**处理**

```powershell
Set-ItemProperty "HKLM:\SYSTEM\CurrentControlSet\Services\VMAuthdService" -Name ImagePath -Value '"D:\VMware\vmware-authd.exe"'
Set-ItemProperty "HKLM:\SYSTEM\CurrentControlSet\Services\VmwareAutostartService" -Name ImagePath -Value '"D:\VMware\vmware-autostart.exe"'
$k = "HKLM:\SOFTWARE\WOW6432Node\VMware, Inc.\VMware Workstation"
Set-ItemProperty $k -Name InstallPath   -Value "D:\VMware\"
Set-ItemProperty $k -Name InstallPath64 -Value "D:\VMware\x64\"
Start-Service VMAuthdService
```

随后又出现 `Unable to find the VMX binary`，同源，由上述 InstallPath 修正解决。

**结论**
安装目录改名会同时破坏服务路径与注册表安装路径，两处需一并修正；生产环境不应移动已安装软件的目录。

---

## 记录 2 · 命令行构建失败：IDEA 可编译、mvn 报错

**现象**

```
Failed to execute goal ... maven-compiler-plugin:3.11.0:compile
Resolution of annotationProcessorPath dependencies failed:
version can neither be null, empty nor part of a parent POM
```

**排查**
`pom.xml` 的 `annotationProcessorPaths` 中声明 lombok 时未指定 `<version>`。IDE 使用自身的注解处理逻辑，不校验该项，因此一直未暴露。

**根因**
`annotationProcessorPaths` 不继承父 POM 的 `dependencyManagement` 版本，必须显式声明版本。

**处理**

```xml
<path>
    <groupId>org.projectlombok</groupId>
    <artifactId>lombok</artifactId>
    <version>${lombok.version}</version>
</path>
```

**结论**
构建环境差异（IDE vs 命令行）必须在 CI/部署阶段暴露，不能只在 IDE 内验证。

---

## 记录 3 · 编译报错：不存在的 Servlet 常量

**现象**

```
找不到符号: 变量 SC_TOO_MANY_REQUESTS
位置: 类 HttpServletResponse
```

**根因**
Servlet 规范未定义 429 对应的常量，只有 4xx 中部分常见状态码提供常量。

**处理**

```java
response.setStatus(429);
```

**结论**
改代码前先确认 API 是否存在，不凭印象补全常量名。

---

## 记录 4 · 限流验证：请求被拦截但无 429 状态码

**现象**
限流触发时返回 JSON 体 `{"code": 429}`，但 HTTP 状态码为 200，客户端无法通过状态码识别。

**排查**

```bash
for i in $(seq 1 5); do printf "%s:%s " "$i" \
  "$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/1)"; done
# 修复前：全 200；修复后：1:302 2:302 3:302 4:429 5:429
```

**根因**
`preHandle` 中只写响应体，未调用 `setStatus`。

**处理**

```java
response.setStatus(429);
response.setContentType("application/json;charset=UTF-8");
response.getWriter().write("{\"code\": 429, \"message\": \"请求过于频繁，请稍后再试\"}");
return false;
```

**结论**
限流/熔断类拦截必须同时对齐「响应体错误码」与「HTTP 状态码」，否则监控无法按状态码统计。

---

## 记录 5 · 服务自愈验证（systemd）

**操作**

```bash
sudo kill -9 $(pgrep -f app.jar)
sleep 8
systemctl status shortlink --no-pager | head -5
```

**结果**
进程 PID 由 7529 变为 7585，5 秒内自动拉起，状态回到 `active (running)`。

**结论**
`Restart=always` + `RestartSec=5` 可覆盖进程被强杀场景；`SuccessExitStatus=143` 保证
`systemctl stop` 不会被误判为失败而重新拉起。

---

## 记录 6 · Redis 不可用：没有降级，且为慢失败

**现象**

```bash
sudo systemctl stop redis-server
curl -i http://127.0.0.1:8080/1
```

```
耗时 1 分 0 秒
HTTP/1.1 200
Content-Type: application/json
{"code":500,"message":"Redis command timed out"}
```

恢复 Redis 后无需重启应用，状态码自动回到 `302`（客户端连接自动重建）。

**根因**（三层）

1. `ShortLinkService.getLongUrlByShortCode` 直接调用 `redisTemplate`，未捕获异常、无降级回源逻辑
2. Lettuce 客户端默认 command timeout = 60 秒，故障时请求被挂住 60 秒才失败
3. `GlobalExceptionHandler` 只返回 Map 未设 `@ResponseStatus`，导致 HTTP 状态码为 200

**影响**

慢失败比快速失败更危险：60 秒的挂起时间，在 100 并发下两轮即可占满 Tomcat 200 线程池，故障由「缓存不可用」扩散为「服务整体不可用」。

**处理建议（未实施）**

```yaml
spring:
  data:
    redis:
      timeout: 2s
      connect-timeout: 2s
```

- 缓存读取 `try/catch` 后降级直连数据库，保证可用性
- 异常处理器加 `@ResponseStatus(500)`，与 body 错误码对齐，便于监控告警

**结论**

依赖故障必须"快速失败 + 可降级"，超时时间应与业务 SLA 匹配，不能沿用客户端默认值。

---

## 记录 7 · MySQL 不可用：故障被伪装成「短链不存在」

**现象**

```bash
sudo systemctl stop mysql
curl -i -m 35 http://127.0.0.1:8080/zzz999
```

```
耗时 30 秒
HTTP/1.1 404
{"timestamp":"...","status":404","error":"Not Found","path":"/zzz999"}
```

恢复 MySQL 后返回 302，服务自愈，无需重启。

**日志（16 条 WARN/ERROR）**

```
2026-12-05T18:39:46.089+08:00  WARN 10267 --- [nio-8080-exec-0] com.zaxxer.hikari.pool.PoolBase :
  HikariPool-1 - Failed to validate connection com.mysql.cj.jdbc.ConnectionImpl@48f2b149
  (No operations allowed after connection closed.). Possibly consider using a shorter maxLifetime value.

2026-12-05T18:39:46.089+08:00  WARN 10267 --- [nio-8080-exec-0] com.zaxxer.hikari.pool.PoolBase :
  HikariPool-1 - Failed to validate connection com.mysql.cj.jdbc.ConnectionImpl@4f23c47
  (No operations allowed after connection closed.). Possibly consider using a shorter maxLifetime value.

2026-12-05T18:39:40.004+08:00 ERROR 10267 --- [  scheduling-1] o.s.s.TaskUtils$LoggingErrorHandler :
  Unexpected error occurred in scheduled task
```

**关键：日志里没有业务层记录。** `Connection is not available, request timed out after 30000ms`
这条也未出现，实际只有连接池的连接校验失败与定时任务异常。

**根因**

1. HikariCP 默认 `connectionTimeout = 30000ms`，拿不到连接时等待 30 秒
2. `ShortLinkRepository.findLongUrlByShortCode` 使用 `catch (Exception e) { return null; }`，把数据库异常吞掉并转换成"查不到数据"
3. Controller 收到 `null` 后走 `sendError(404, "短链接不存在或已过期")`，绕过 `@RestControllerAdvice`

**影响**

- 数据库故障在业务侧表现为「链接不存在」，与真实语义完全不符
- 日志只有连接池层的连接校验失败（`Failed to validate connection ... No operations allowed after connection closed.`）与定时任务异常，业务侧无记录
- HTTP 404 与日志中的连接失效**无法建立关联**，故障现象与原因在日志层面断开
- HTTP 监控按 404 统计，成功率指标看不到故障

**处理建议（未实施）**

- Repository 区分「查无数据」与「访问异常」，后者上抛为 503
- 业务层记录 WARN 并携带 shortCode，便于检索
- 缩短 `connectionTimeout` 至 3~5 秒，避免长挂起

**结论**

「异常被静默吞掉」是监控盲区的根源；错误语义必须与实际故障一致。

---

## 记录 8 · 端口被占用：启动失败定位

**现象**

```bash
java -jar app/app.jar
```

```
***************************
APPLICATION FAILED TO START
***************************
Description:
Web server failed to start. Port 8080 was already in use.
```

报错发生在 `webServerStartStop` 阶段（Tomcat 绑定时），此前 Bean 已全部初始化完成，启动耗时约 2 秒才失败。

**排查**

```bash
ss -lntp | grep 8080
# LISTEN 0 100 *:8080 *:* users:(("java",pid=8975,fd=9))

sudo lsof -i:8080
# COMMAND  PID USER FD TYPE DEVICE SIZE/OFF NODE NAME
# java    8975 czl   9u IPv6 104355 0t0 TCP *:http-alt (LISTEN)
```

`http-alt` 是 lsof 对 8080 的服务名解析。

**根因**

前一轮压测用的高阈值实例仍在后台运行（`nohup ... &`），未清理。

**处理**

```bash
kill -9 8975          # 或 pkill -f "max-per-minute"
sudo systemctl start shortlink
```

**结论**

`ss -lntp` 看监听、`lsof -i:端口` 定位进程，是端口类故障的标准两步；压测后必须清理手工实例，避免与 systemd 托管的正式实例冲突。

---

## 验证记录 · 数据一致性（压测后）

压测累计 4 万余次跳转后核对：

```bash
mysql -uroot -p123456 -e "USE shortlink; SELECT COUNT(*) FROM t_link_access_log; SELECT * FROM t_link_stats_daily;"
```

```
t_link_access_log  : 40198 行
t_link_stats_daily : short_code=1, stat_date=2026-12-05, pv=40198, uv=0
```

明细条数与统计 PV **完全相等**，说明：

- Redis 计数 → 定时任务 → `ON DUPLICATE KEY UPDATE` 批量落库链路无丢失、无重复累加
- `uk_code_date` 联合唯一索引的幂等设计生效（压测期间定时任务执行上百次，未产生重复行）

资源占用：

```
/opt/shortlink/logs : 10 MB
根分区 /            : 12 G 总量，已用 6.7 G，可用 4.0 G（63%）
```

日志以单文件 append 写入，无滚动策略，长期运行存在打满磁盘风险（见部署手册「已知问题」）。

