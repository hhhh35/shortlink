package com.flower.shortlink.job;

import com.flower.shortlink.repository.ShortLinkRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class StatsSyncJob {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ShortLinkRepository repository;

    // 为了让你马上看到效果，我设置了每 10 秒执行一次（cron = "0/10 * * * * ?"）
    // 真实生产环境通常是每天凌晨执行，或者每 5 分钟执行
    @Scheduled(cron = "0/10 * * * * ?")
    public void syncPvToDatabase() {
        // 1. 扫描 Redis 中所有符合格式的 PV key
        // 注意：生产环境 key 很多时，keys 命令会阻塞 Redis，应该用 scan 命令，这里为了简单先用 keys
        Set<String> keys = redisTemplate.keys("short:pv:*");
        if (keys == null || keys.isEmpty()) {
            return;
        }

        for (String key : keys) {
            // key 的格式是：short:pv:{shortCode}:{date}，例如 short:pv:1:2026-10-22
            String[] parts = key.split(":");
            if (parts.length == 4) {
                String shortCode = parts[2];
                String date = parts[3];

                // 获取当前的 PV 值
                String pvStr = redisTemplate.opsForValue().get(key);
                if (pvStr != null) {
                    long pv = Long.parseLong(pvStr);
                    // 2. 写入数据库
                    repository.saveOrUpdateDailyStats(shortCode, date, pv);
                }
            }
        }
        System.out.println("====== 定时任务执行完毕，已同步 " + keys.size() + " 条统计数据到 MySQL ======");
    }
}