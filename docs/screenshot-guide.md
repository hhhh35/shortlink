# 截图拍摄脚本 · 短链接服务运维材料

> 目标：产出 13 张可信证据截图，用于简历附件 / 技术面答疑 / GitHub README 自证
> 原则：**每张必须带提示符 `czl@shortlink:/opt/shortlink$`，命令与输出同屏，不拼接不 P 图**

---

## 阶段 0 · 准备：改用最小权限账号（先做，后续所有截图才干净）

当前所有命令都是 `mysql -uroot -p123456`，直接截图不专业。先改掉。

**① 建专用账号**

```bash
mysql -uroot -p123456 <<'SQL'
CREATE USER IF NOT EXISTS 'appuser'@'localhost' IDENTIFIED WITH mysql_native_password BY 'ShortLink@2026';
GRANT ALL PRIVILEGES ON shortlink.* TO 'appuser'@'localhost';
FLUSH PRIVILEGES;
SQL
```

**② 验证新账号可用**

```bash
mysql -uappuser -p'ShortLink@2026' -e "USE shortlink; SELECT COUNT(*) FROM t_short_link;"
```

**③ 改配置（Windows 侧）**

`src/main/resources/application.yml`：

```yaml
  datasource:
    username: appuser
    password: ShortLink@2026
```

**④ 重新打包部署**

```powershell
scp "D:\毕业设计\shortlink\src\main\resources\application.yml" czl@192.168.1.10:/tmp/shortlink/src/main/resources/
```

```bash
cd /tmp/shortlink && mvn clean package -DskipTests -q
sudo cp target/shortlink-0.0.1-SNAPSHOT.jar /opt/shortlink/app/app.jar
sudo systemctl restart shortlink
sleep 10
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:8080/1
```

**⑤ 建截图目录**

```bash
mkdir -p /opt/shortlink/docs/screenshots
```

> 之后所有命令统一用 `-uappuser -p'ShortLink@2026'`。为少打字可设别名：
> `alias my='mysql -uappuser -pShortLink@2026'`（仅当前会话有效）

---

## 01 · 系统与硬件信息

**目的**：证明「Ubuntu Server 22.04 / 2 核 4 G」不是编的

```bash
lsb_release -a; echo; uname -r; echo; nproc; echo; free -h; echo; hostname; hostname -I
```

**期望**

```
Distributor ID: Ubuntu
Description:    Ubuntu 22.04.x LTS
Release:        22.04
...
2
               total   used   free
Mem:           3.8Gi  ...
shortlink
192.168.1.10
```

**拍摄要点**：一屏放下全部；`nproc` 的 `2` 和 `free -h` 的 `3.8Gi` 是「2 核 4 G」的出处

---

## 02 · 组件版本与服务状态

**目的**：证明四件套真的装了且在运行

```bash
java -version 2>&1 | head -1; mvn -v | head -1; mysql --version; redis-server --version; echo; systemctl is-active mysql redis-server shortlink
```

**期望**

```
openjdk version "17.0.21" ...
Apache Maven 3.6.3 ...
mysql  Ver 8.0.46 ...
Redis server v=6.0.16 ...
active
active
active
```

**拍摄要点**：三行 `active` 必须和图里一起出现

---

## 03 · 数据库结构

**目的**：证明表是自己按代码建的，且唯一索引真实存在

```bash
mysql -uappuser -p'ShortLink@2026' -e "USE shortlink; SHOW TABLES; DESC t_short_link; SHOW INDEX FROM t_link_stats_daily WHERE Key_name='uk_code_date';"
```

**期望**：三张表 + `t_short_link` 字段清单 + `uk_code_date` 唯一索引一行

**拍摄要点**：`Non_unique = 0` 那列要清晰可见，这是「唯一索引幂等」的证据

---

## 04 · 部署目录结构

**目的**：证明按 app / logs / backup 规范部署

```bash
ls -lh /opt/shortlink /opt/shortlink/app /opt/shortlink/logs; echo; du -sh /opt/shortlink/logs
```

**期望**：`app.jar` 大小约 32 M，`app.log`/`perf.log` 存在

**拍摄要点**：`app.jar` 固定名 + 三个子目录同屏

---

## 05 · systemd 托管状态

**目的**：证明服务由 systemd 管理，而非手工 nohup

```bash
systemctl status shortlink --no-pager
```

**期望**

```
● shortlink.service - ShortLink Service
     Loaded: loaded (/etc/systemd/system/shortlink.service; enabled; ...)
     Active: active (running) since ...
   Main PID: xxxx (java)
```

**拍摄要点**：`Loaded` 行的 `enabled`、`Active: active (running)`、`Main PID` 三项必须同屏

---

## 06 · 自愈实测（关键）

**目的**：证明 `kill -9` 后自动拉起，且 PID 变化

```bash
echo "=== 恢复前 PID ==="; systemctl show shortlink -p MainPID
kill -9 $(pgrep -f app.jar)
echo "已 kill -9，等待 8 秒..."; sleep 8
echo "=== 恢复后 PID ==="; systemctl show shortlink -p MainPID
systemctl status shortlink --no-pager | head -6
```

**期望**

```
=== 恢复前 PID ===
MainPID=1234
已 kill -9，等待 8 秒...
=== 恢复后 PID ===
MainPID=1298
     Active: active (running) since ...
```

**拍摄要点**：**两个 PID 必须同屏**，这是整张图的核心；最好再截一张 `journalctl -u shortlink -n 5` 显示 restart 记录

---

## 07 · 数据链路一致性（关键）

**目的**：证明「Redis 计数 → 批量落库」无丢失无重复

**前置**：确保已有压测累计数据（若已清库，先跑 `ab -n 2000 -c 50` 造数据，等 15 秒）

```bash
mysql -uappuser -p'ShortLink@2026' -e "USE shortlink; SELECT COUNT(*) AS log_rows FROM t_link_access_log; SELECT short_code, stat_date, pv FROM t_link_stats_daily;"; echo; redis-cli keys 'short:*'; redis-cli get short:pv:1:$(date +%F)
```

**期望**

```
log_rows
40198
short_code  stat_date   pv
1           2026-12-05  40198
```

**拍摄要点**：`log_rows` 与 `pv` 两个数字一致是同屏重点；Redis 侧 key 一并出现更完整

---

## 08 · 三轮压测结果（关键）

**目的**：证明 QPS 中位数 1345 / P99 117 的来源

**前置**：停 systemd 托管，起高阈值实例（避免被限流）

```bash
sudo systemctl stop shortlink
cd /opt/shortlink
nohup java -Xms256m -Xmx512m -jar app/app.jar --shortlink.rate-limit.max-per-minute=1000000 > logs/perf.log 2>&1 &
sleep 12
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:8080/1
```

**拍摄命令**

```bash
for r in 1 2 3; do echo "===== ROUND $r ====="; ab -n 5000 -c 100 http://127.0.0.1:8080/1 2>/dev/null | grep -E "Requests per second|^Time per request|99%|Failed requests"; sleep 20; done | tee /tmp/bench.txt
```

**期望**：三轮各 4 行，QPS 约 895 / 1345 / 1555，P99 约 422 / 103 / 117

**拍摄要点**：三块结果同屏（用小字号 + 拉宽窗口）；图里要能看到 `5000` 和 `100` 这两个参数

---

## 09 · vmstat 瓶颈判读

**目的**：证明「CPU 打满 + 运行队列溢出」

**前置**：仍处于高阈值实例状态

```bash
vmstat 1 12 > /tmp/vm.log &
ab -n 5000 -c 100 http://127.0.0.1:8080/1 > /dev/null
cat /tmp/vm.log
```

**拍摄要点**：`r` 列（4~6）、`us`+`sy`（合计≈99）、`id`（≈0）三列清晰；可加一行说明

**拍完恢复**

```bash
pkill -f "max-per-minute"; sleep 3
redis-cli --scan --pattern 'short:limit:*' | xargs -r redis-cli del
sudo systemctl start shortlink
sleep 8
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:8080/1
```

---

## 10 · Redis 故障演练

**目的**：证明「无降级 + 60 秒慢失败 + HTTP 200」

```bash
echo "=== 停 Redis ==="; sudo systemctl stop redis-server
echo "=== 发起请求并计时 ==="
time curl -i http://127.0.0.1:8080/1 | head -8
echo "=== 恢复 ==="; sudo systemctl start redis-server; sleep 3
curl -s -o /dev/null -w "恢复后: %{http_code}\n" http://127.0.0.1:8080/1
```

**期望**

```
HTTP/1.1 200
Content-Type: application/json
{"code":500,"message":"Redis command timed out"}
real    1m0.xxx s
恢复后: 302
```

**拍摄要点**：`real 1m0s` 这行必须同屏——这是「慢失败」的唯一证据；`HTTP/1.1 200` 配 `code:500` 是「状态码不对齐」的证据

---

## 11 · MySQL 故障演练

**目的**：证明「故障被伪装成 404」

```bash
echo "=== 停 MySQL ==="; sudo systemctl stop mysql
echo "=== 请求不存在的短码 ==="
time curl -i -m 35 http://127.0.0.1:8080/zzz999 | head -8
echo "=== 日志证据 ==="
grep -iE "Connection is not available|Communications link failure" /opt/shortlink/logs/app.log | tail -3
echo "=== 恢复 ==="; sudo systemctl start mysql; sleep 3
curl -s -o /dev/null -w "恢复后: %{http_code}\n" http://127.0.0.1:8080/1
```

**期望**

```
real    0m30.xxx s
HTTP/1.1 404
{"timestamp":"...","status":404,"error":"Not Found","path":"/zzz999"}
HikariPool - Connection is not available, request timed out after 30000ms
Caused by: com.mysql.cj.exceptions.CJCommunicationsException: Communications link failure
恢复后: 302
```

**拍摄要点**：`30s` + `404` + `Communications link failure` 三者同屏，构成完整因果链

---

## 12 · 端口占用定位

**目的**：证明排障基本功

```bash
echo "=== 尝试再启动一个实例 ==="
java -jar /opt/shortlink/app/app.jar 2>&1 | tail -12
echo "=== ss 定位 ==="; sudo ss -lntp | grep 8080
echo "=== lsof 定位 ==="; sudo lsof -i:8080
```

**期望**

```
Web server failed to start. Port 8080 was already in use.
LISTEN 0 100 *:8080 *:* users:(("java",pid=xxxx,fd=9))
java xxxx czl 9u IPv6 ... TCP *:http-alt (LISTEN)
```

**拍摄要点**：报错 + 两条定位命令结果同屏；`http-alt` 那行不要裁掉

---

## 13 · 全链路端到端

**目的**：一张图证明整条链路通

```bash
echo "=== 1. 生成短链 ==="
curl -s -X POST http://127.0.0.1:8080/api/links -H 'Content-Type: application/json' -d '{"longUrl":"https://www.ubuntu.com"}'; echo
echo "=== 2. 跳转 ==="
curl -i -s http://127.0.0.1:8080/2 | head -4
echo "=== 3. Redis 缓存与计数 ==="
redis-cli keys 'short:*'; redis-cli get short:pv:2:$(date +%F)
echo "=== 4. 落库确认（等 15 秒）==="
sleep 15
mysql -uappuser -p'ShortLink@2026' -e "USE shortlink; SELECT * FROM t_link_stats_daily WHERE short_code='2';"
```

**拍摄要点**：四段输出同屏（可能需要拉宽窗口或分两张：1-2 一张、3-4 一张，但**不要裁剪拼接**）

---

## 收尾 · 检查清单

拍完逐项核对：

- [ ] 13 张齐全，命名 `01-env-os.png` … `13-e2e-chain.png`
- [ ] 每张都有提示符 `czl@shortlink`
- [ ] 图里没有 `-p123456`、没有公网 IP、没有无关窗口
- [ ] 06 两个 PID 不同
- [ ] 07 `log_rows` 与 `pv` 数值一致
- [ ] 08 三轮结果在同一张图
- [ ] 10 有 `real 1m0s`
- [ ] 11 有 `30s` + `404` + `Communications link failure`
- [ ] 服务已恢复：`systemctl is-active shortlink mysql redis-server` 三个 active

## 服务恢复兜底

```bash
pkill -f "max-per-minute"
sudo systemctl restart mysql redis-server
sleep 3
sudo systemctl start shortlink
sleep 8
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:8080/1
sudo systemctl is-active shortlink mysql redis-server
```

## 后续可选（若做 Docker Compose）

补 3 张：`docker compose ps`、`docker compose up -d` 日志、容器化后 `curl` 验证 → 对应简历「容器化编排」一句。
