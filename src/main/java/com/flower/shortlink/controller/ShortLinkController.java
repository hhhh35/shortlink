package com.flower.shortlink.controller;

import com.flower.shortlink.service.ShortLinkService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController // 注意这里不再有 @RequestMapping("/api/links") 了
public class ShortLinkController {

    @Autowired
    private ShortLinkService shortLinkService;

    /** 对外访问基地址，部署时通过配置覆盖，避免硬编码 localhost */
    @Value("${shortlink.base-url:http://localhost:8080}")
    private String baseUrl;

    // 生成短链接的接口，路径改为 /api/links
    @PostMapping("/api/links")
    public Map<String, Object> create(@RequestBody Map<String, String> request) {
        String longUrl = request.get("longUrl");
        String customAlias = request.get("customAlias"); // 获取自定义别名

        Map<String, Object> response = new HashMap<>();
        if (longUrl == null || longUrl.isEmpty()) {
            response.put("code", 400);
            response.put("message", "长链接不能为空");
            return response;
        }

        String shortCode = shortLinkService.createShortLink(longUrl, customAlias);

        response.put("code", 200);
        response.put("message", "success");
        response.put("shortCode", shortCode);
        response.put("shortUrl", baseUrl + "/" + shortCode); // 基地址由配置注入

        return response;
    }

    // 跳转接口，直接根路径匹配短码
    // 加上 :[a-zA-Z0-9]+，限制只匹配字母和数字
    @GetMapping("/{shortCode:[a-zA-Z0-9]+}")
    public void redirect(@PathVariable String shortCode,
                         jakarta.servlet.http.HttpServletRequest request,
                         jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        // 1. 获取用户的 IP、浏览器标识、来源
        String ip = request.getRemoteAddr();
        String userAgent = request.getHeader("User-Agent");
        String referer = request.getHeader("Referer");

        // 2. 传给 Service，这里必须传 4 个参数，才能和 Service 匹配上
        String longUrl = shortLinkService.getLongUrlByShortCode(shortCode, ip, userAgent, referer);

        if (longUrl == null) {
            response.sendError(404, "短链接不存在或已过期");
            return;
        }

        // 3. 302 重定向
        response.sendRedirect(longUrl);
    }
    @GetMapping("/api/links/{shortCode}/stats")
    public Map<String, Object> getStats(@PathVariable String shortCode) {
        Map<String, Object> response = new HashMap<>();
        Long totalPv = shortLinkService.getStats(shortCode);
        response.put("code", 200);
        response.put("shortCode", shortCode);
        response.put("totalPv", totalPv);
        return response;
    }
    // 提供前端查询短链信息的接口
    @GetMapping("/api/links/{shortCode}/info")
    public Map<String, Object> getLinkInfo(@PathVariable String shortCode) {
        Map<String, Object> response = new HashMap<>();
        String longUrl = shortLinkService.getLongUrlByShortCode(shortCode, "127.0.0.1", "Query-Tool", null);

        if (longUrl == null) {
            response.put("code", 404);
            response.put("message", "短链接不存在");
        } else {
            response.put("code", 200);
            response.put("shortCode", shortCode);
            response.put("longUrl", longUrl);
            response.put("shortUrl", baseUrl + "/" + shortCode);
            response.put("totalPv", shortLinkService.getStats(shortCode));
        }
        return response;
    }
}