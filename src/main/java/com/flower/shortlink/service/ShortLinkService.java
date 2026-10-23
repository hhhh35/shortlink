package com.flower.shortlink.service;

import com.flower.shortlink.repository.ShortLinkRepository;
import com.flower.shortlink.util.Base62Util;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ShortLinkService {

    @Autowired
    private ShortLinkRepository repository;
    @Autowired
    private org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    @Transactional(rollbackFor = Exception.class)
    public String createShortLink(String longUrl, String customAlias) {
        // 如果用户传了自定义别名
        if (customAlias != null && !customAlias.trim().isEmpty()) {
            // 检查别名是否已经存在
            String existLongUrl = repository.findLongUrlByShortCode(customAlias);
            if (existLongUrl != null) {
                throw new RuntimeException("别名已被占用，请换一个"); // 这个异常待会我们会全局处理
            }
            repository.saveCustomAlias(customAlias, longUrl);
            return customAlias;
        }

        // 如果没传，走原有的自增 ID + Base62 逻辑
        Long id = repository.saveLongUrl(longUrl);
        if (id == null) {
            throw new RuntimeException("生成短链失败");
        }
        String shortCode = Base62Util.encode(id);
        repository.updateShortCode(id, shortCode);
        return shortCode;
    }
    public String getLongUrlByShortCode(String shortCode, String ip, String userAgent, String referer) {
        String redisKey = "short:link:" + shortCode;

        String longUrl = redisTemplate.opsForValue().get(redisKey);

        if (longUrl != null) {
            if (longUrl.isEmpty()) {
                return null;
            }
            // 命中缓存后，记录日志和统计
            recordStatistics(shortCode, ip, userAgent, referer);
            return longUrl;
        }

        longUrl = repository.findLongUrlByShortCode(shortCode);

        if (longUrl != null) {
            redisTemplate.opsForValue().set(redisKey, longUrl, java.time.Duration.ofHours(1));
            // 查库后，记录日志和统计
            recordStatistics(shortCode, ip, userAgent, referer);
        } else {
            redisTemplate.opsForValue().set(redisKey, "", java.time.Duration.ofSeconds(60));
        }

        return longUrl;
    }

    // 新增一个私有方法，统一处理统计逻辑
    private void recordStatistics(String shortCode, String ip, String userAgent, String referer) {
        // 1. 记录明细日志入库 (这里为了演示直接调用，真实环境应加 @Async 异步执行)
        repository.saveAccessLog(shortCode, ip, userAgent, referer);

        // 2. Redis 统计 PV (Page View，即访问次数)
        // 生成 key，格式如：short:pv:1:2026-10-22
        String today = java.time.LocalDate.now().toString();
        String pvKey = "short:pv:" + shortCode + ":" + today;
        redisTemplate.opsForValue().increment(pvKey);
    }
    public Long getStats(String shortCode) {
        return repository.getTotalPvByShortCode(shortCode);
    }
}