高并发短链接服务 (Short Link Service)
这是一个基于 Spring Boot 3 和 Redis 开发的短链接生成与跳转系统。支持长链接生成短码、302 重定向、自定义别名、实时访问统计与防刷限流。
 技术栈
后端：Java 17, Spring Boot 3.2, JdbcTemplate, Spring Data Redis
数据库：MySQL 8.0, Redis 6.0
前端：原生 HTML + CSS + JavaScript (Fetch API)

核心功能与亮点
1. 高效短码生成：基于 MySQL 自增 ID 与 Base62 算法生成无冲突短码，利用唯一索引保证自定义别名不重复。
2. 高并发读取优化：引入 Redis 缓存热点短链并设置随机 TTL 防雪崩；针对无效请求加入 60s 空值缓存，有效防止缓存穿透。
3. 实时统计与异步落库：用户跳转时采用 Redis `INCR` 实现 PV 实时计数，由 Spring `@Scheduled` 定时任务批量将数据同步至 MySQL 日统计表，大幅降低数据库高频写压力。
4. 接口安全与防刷：基于 Spring 拦截器与 Redis 实现 IP 滑动窗口限流，防止恶意刷接口。

 项目展示
 1. 前端交互页面
![前端交互页面]<img width="511" height="487" alt="image" src="https://github.com/user-attachments/assets/b58f3b74-f613-4fe8-8834-dbed8933b7dd" />
 2. 架构设计图
![架构设计图]<img width="620" height="299" alt="image" src="https://github.com/user-attachments/assets/32e96f98-ec4d-45e0-a14e-49f2651c46f1" />

本地运行指南：
启动 MySQL 和 Redis。
运行项目后，在浏览器访问 http://localhost:8080/index.html 即可体验完整的前端交互。
