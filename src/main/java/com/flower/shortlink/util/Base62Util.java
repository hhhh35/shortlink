package com.flower.shortlink.util;

public class Base62Util {
    // 字符集：0-9a-zA-Z 共 62 个字符
    private static final String BASE62 = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /**
     * 将十进制数字转为 Base62 字符串
     */
    public static String encode(long num) {
        StringBuilder sb = new StringBuilder();
        while (num > 0) {
            // 取余数作为索引，找到对应的字符
            int remainder = (int) (num % 62);
            sb.append(BASE62.charAt(remainder));
            num /= 62;
        }
        // 反转字符串（因为计算是从后往前的）
        return sb.reverse().toString();
    }
}