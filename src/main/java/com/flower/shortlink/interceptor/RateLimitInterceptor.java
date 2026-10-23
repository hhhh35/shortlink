package com.flower.shortlink.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Duration;

@Component
public class RateLimitInterceptor implements HandlerInterceptor {

    @Autowired
    private StringRedisTemplate redisTemplate;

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

        // 5. 限制每分钟最多访问 60 次（你可以自己调整这个数字）
        if (count != null && count > 60) {
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\": 429, \"message\": \"请求过于频繁，请稍后再试\"}");
            return false; // 拦截，不放行
        }

        return true; // 放行
    }
}