package com.flower.shortlink.entity;

import lombok.Data;
import java.time.LocalDateTime;

@Data
public class ShortLink {
    private Long id;
    private String shortCode; // 短码
    private String longUrl;   // 长链接
    private String title;     // 标题（非必填）
    private LocalDateTime expireTime; // 过期时间（非必填）
    private Integer status;   // 状态：1正常，0禁用
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}