package com.flower.shortlink.exception;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.HashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    // 捕获我们自己抛出的 RuntimeException
    @ExceptionHandler(RuntimeException.class)
    public Map<String, Object> handleRuntimeException(RuntimeException e) {
        Map<String, Object> response = new HashMap<>();
        response.put("code", 500);
        response.put("message", e.getMessage()); // 把错误信息返回给前端
        return response;
    }

    // 捕获所有其他未知异常
    @ExceptionHandler(Exception.class)
    public Map<String, Object> handleException(Exception e) {
        Map<String, Object> response = new HashMap<>();
        response.put("code", 999);
        response.put("message", "系统繁忙，请稍后再试");
        // 真实环境这里要打日志 e.printStackTrace();
        return response;
    }
}