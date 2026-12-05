package com.flower.shortlink.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;

@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    @Autowired
    private StringRedisTemplate redisTemplate;

    /**
     * 每个 IP 每分钟允许的最大请求数，支持通过配置覆盖（压测时按需调大）。
     */
    @Value("${shortlink.rate-limit.max-per-minute:60}")
    private int maxPerMinute;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 1. 获取用户 IP
        String ip = request.getRemoteAddr();

        // 2. 组装 Redis Key (同一 IP，同一分钟)
        String currentMinute = String.valueOf(System.currentTimeMillis() / 60000);
        String key = "short:limit:" + ip + ":" + currentMinute;

        // 3. Redis 自增
        Long count = redisTemplate.opsForValue().increment(key);

        // 4. 如果是第一次请求，设置 60 秒过期
        if (count != null && count == 1) {
            redisTemplate.expire(key, Duration.ofSeconds(60));
        }

        // 5. 超过阈值则拦截返回 429
        if (count != null && count > maxPerMinute) {
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\": 429, \"message\": \"请求过于频繁，请稍后再试\"}");
            return false; // 拦截，不放行
        }

        return true; // 放行
    }
}