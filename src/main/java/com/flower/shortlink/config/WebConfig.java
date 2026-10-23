package com.flower.shortlink.config;

import com.flower.shortlink.interceptor.RateLimitInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Autowired
    private RateLimitInterceptor rateLimitInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 只拦截根路径下的跳转请求，不拦截 /api/links 生成短链的接口
        registry.addInterceptor(rateLimitInterceptor).addPathPatterns("/*");
    }
}