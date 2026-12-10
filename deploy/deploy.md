# 短链接服务 · 部署手册

> 环境：Ubuntu Server 22.04 LTS（VMware 虚拟机，2 核 / 4 G / 25 G，桥接网络）
> 主机名：shortlink　IP：192.168.1.10　运行用户：czl
> 应用：Spring Boot 3.2.5 + JdbcTemplate + Redis，JDK 17

---

## 1. 环境清单

| 组件 | 版本 | 安装方式 |
|---|---|---|
| JDK | OpenJDK 17.0.21 | apt |
| Maven | 3.6.3 | apt |
| MySQL | 8.0.46 | apt |
| Redis | 6.0.16 | apt |
| open-vm-tools | — | apt（虚拟机时间同步，必须装） |

```bash
sudo apt update && sudo apt install -y openjdk-17-jdk maven mysql-server redis-server open-vm-tools
sudo systemctl enable --now mysql redis-server
```

## 2. 换国内源

apt（若从官方源安装，先换源再装组件）：

```bash
sudo sed -i 's|http://cn.archive.ubuntu.com/ubuntu|https://mirrors.ustc.edu.cn/ubuntu|g; s|http://archive.ubuntu.com/ubuntu|https://mirrors.ustc.edu.cn/ubuntu|g' /etc/apt/sources.list
sudo apt update
```

Maven（`~/.m2/settings.xml`）：

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors>
    <mirror>
      <id>aliyunmaven</id>
      <mirrorOf>*</mirrorOf>
      <name>aliyun public</name>
      <url>https://maven.aliyun.com/repository/public</url>
    </mirror>
  </mirrors>
</settings>
```

## 3. 数据库初始化

Ubuntu 的 MySQL 8 默认使用 `auth_socket` 认证，需先设置密码以匹配应用配置：

```bash
sudo mysql -e "ALTER USER 'root'@'localhost' IDENTIFIED WITH mysql_native_password BY '123456';"
```

> 使用 `mysql_native_password` 而非默认的 `caching_sha2_password`，避免客户端报
> `Public Key Retrieval is not allowed`。

建库建表（项目内无 schema 文件，以下 DDL 依据 Repository 中的 SQL 语句反推）：

```sql
CREATE DATABASE IF NOT EXISTS shortlink DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE shortlink;

CREATE TABLE IF NOT EXISTS t_short_link (
  id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  short_code   VARCHAR(16)  NOT NULL COMMENT '短码',
  long_url     VARCHAR(2048) NOT NULL COMMENT '原始长链接',
  title        VARCHAR(255) DEFAULT NULL,
  expire_time  DATETIME     DEFAULT NULL,
  status       TINYINT      NOT NULL DEFAULT 1 COMMENT '1正常 0禁用',
  create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_short_code (short_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='短链表';

CREATE TABLE IF NOT EXISTS t_link_access_log (
  id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  short_code  VARCHAR(16)  NOT NULL,
  ip          VARCHAR(45)  DEFAULT NULL,
  user_agent  VARCHAR(512) DEFAULT NULL,
  referer     VARCHAR(512) DEFAULT NULL,
  create_time DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_code_time (short_code, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='访问明细日志';

CREATE TABLE IF NOT EXISTS t_link_stats_daily (
  id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  short_code VARCHAR(16) NOT NULL,
  stat_date  DATE        NOT NULL,
  pv         BIGINT      NOT NULL DEFAULT 0,
  uv         BIGINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_code_date (short_code, stat_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='按天统计';
```

应用不使用 root 连接，建最小权限账号（与 `application.yml` 保持一致）：

```sql
CREATE USER IF NOT EXISTS 'appuser'@'localhost' IDENTIFIED WITH mysql_native_password BY 'ShortLink@2026';
GRANT SELECT, INSERT, UPDATE, DELETE ON shortlink.* TO 'appuser'@'localhost';
FLUSH PRIVILEGES;
```

> Windows 本机调试时同样需要执行以上 DDL 与授权，否则启动后报
> `Access denied for user 'appuser'@'localhost'`。

设计要点：

- `uk_short_code` 唯一索引是短码防重的唯一依据
- `uk_code_date` 联合唯一索引配合 `ON DUPLICATE KEY UPDATE` 实现统计幂等写入，定时任务重跑不重复累加
- 时间字段均设默认值，因为 `saveAccessLog` 只插入 4 列

## 4. 构建

```bash
mkdir -p /tmp/shortlink
# Windows 侧：scp -r src pom.xml czl@192.168.1.10:/tmp/shortlink/
cd /tmp/shortlink
mvn clean package -DskipTests
```

## 5. 部署目录规范

```bash
sudo mkdir -p /opt/shortlink/{app,logs,backup}
sudo cp /tmp/shortlink/target/shortlink-0.0.1-SNAPSHOT.jar /opt/shortlink/app/app.jar
sudo chown -R czl:czl /opt/shortlink
```

```
/opt/shortlink/
├── app/app.jar      应用包（固定名，脚本不随版本变更）
├── logs/            运行日志
└── backup/          预留备份目录
```

## 6. 服务托管

```bash
sudo cp deploy/shortlink.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now shortlink
systemctl status shortlink --no-pager
```

unit 关键参数：

| 参数 | 作用 |
|---|---|
| `Restart=always` | 任何原因退出都重启，包括 `kill -9` |
| `RestartSec=5` | 重启间隔 5 秒，避免抖动式频繁重启 |
| `SuccessExitStatus=143` | 143 = 128+15（SIGTERM），把正常停止视为成功，防止 `systemctl stop` 后被拉起 |
| `After/Wants` | 保证 MySQL、Redis 先启动，避免应用启动时连不上库 |

## 7. 验证

```bash
# 端口与进程
ss -lntp | grep 8080

# 生成短链
curl -s -X POST http://127.0.0.1:8080/api/links -H 'Content-Type: application/json' -d '{"longUrl":"https://www.baidu.com"}'

# 跳转
curl -i http://127.0.0.1:8080/1

# 缓存与计数
redis-cli keys 'short:*'
redis-cli get short:pv:1:$(date +%F)

# 落库结果
mysql -uroot -p123456 -e "USE shortlink; SELECT * FROM t_link_stats_daily; SELECT COUNT(*) FROM t_link_access_log;"
```

期望：跳转返回 `302`，Redis PV 与 MySQL `pv` 一致，访问日志条数吻合。

## 8. 日常运维命令

```bash
sudo systemctl start|stop|restart|status shortlink
sudo journalctl -u shortlink -f              # 实时日志
sudo journalctl -u shortlink -n 100 --no-pager
sudo ss -lntp | grep 8080                    # 端口占用
sudo lsof -i:8080                            # 定位进程
df -h /                                      # 磁盘
du -sh /opt/shortlink/logs                   # 日志体积
redis-cli info memory | head -20
```

## 9. 已知问题

| 问题 | 影响 | 处理建议 |
|---|---|---|
| `ShortLinkController` 中 `shortUrl` 硬编码 `http://localhost:8080/` | 部署后返回的短链地址在他人机器不可用 | 域名抽到 `application.yml`，用 `@Value` 注入 |
| 日志以 `append:` 单文件写入 | 长期运行磁盘持续增长 | 配置 logback 按天/大小滚动，保留 7 天 |
| 访问日志同步 `INSERT` | 每请求一次 DB 写，抬高 syscall 与 IO | 改 `@Async` 异步或批量落库 |
| 限流阈值原为硬编码 60 | 压测时被误伤 | 已改为 `@Value` 注入，支持启动参数覆盖 |
