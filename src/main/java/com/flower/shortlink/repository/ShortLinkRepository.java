package com.flower.shortlink.repository;

import com.flower.shortlink.entity.ShortLink;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;

@Repository
public class ShortLinkRepository {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 插入长链接，并返回生成的自增ID
     */
    public Long saveLongUrl(String longUrl) {
        String sql = "INSERT INTO t_short_link (long_url, short_code, status) VALUES (?, ?, 1)";
        KeyHolder keyHolder = new GeneratedKeyHolder();

        // 生成一个不超过 16 位的临时唯一码，防止超出 varchar(16) 长度
        String tempCode = "t" + java.util.UUID.randomUUID().toString().substring(0, 8);

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, longUrl);
            ps.setString(2, tempCode);
            return ps;
        }, keyHolder);

        return keyHolder.getKey() != null ? keyHolder.getKey().longValue() : null;
    }

    /**
     * 根据生成的ID，更新真正的短码
     */
    public void updateShortCode(Long id, String shortCode) {
        String sql = "UPDATE t_short_link SET short_code = ? WHERE id = ?";
        jdbcTemplate.update(sql, shortCode, id);
    }
    /**
     * 根据短码查询长链接
     */
    public String findLongUrlByShortCode(String shortCode) {
        String sql = "SELECT long_url FROM t_short_link WHERE short_code = ? AND status = 1";
        try {
            return jdbcTemplate.queryForObject(sql, String.class, shortCode);
        } catch (Exception e) {
            return null; // 查不到返回 null
        }
    }
    /**
     * 记录访问日志
     */
    public void saveAccessLog(String shortCode, String ip, String userAgent, String referer) {
        String sql = "INSERT INTO t_link_access_log (short_code, ip, user_agent, referer) VALUES (?, ?, ?, ?)";
        jdbcTemplate.update(sql, shortCode, ip, userAgent, referer);
    }
    /**
     * 将 Redis 统计数据落库到 MySQL
     * 利用 (short_code, stat_date) 的联合唯一索引进行幂等更新
     */
    public void saveOrUpdateDailyStats(String shortCode, String date, long pv) {
        String sql = "INSERT INTO t_link_stats_daily (short_code, stat_date, pv, uv) " +
                "VALUES (?, ?, ?, 0) " +
                "ON DUPLICATE KEY UPDATE pv = ?";
        jdbcTemplate.update(sql, shortCode, date, pv, pv);
    }
    public Long getTotalPvByShortCode(String shortCode) {
        String sql = "SELECT SUM(pv) FROM t_link_stats_daily WHERE short_code = ?";
        Long total = jdbcTemplate.queryForObject(sql, Long.class, shortCode);
        return total == null ? 0L : total;
    }
    /**
     * 插入带有自定义别名的短链
     */
    public void saveCustomAlias(String shortCode, String longUrl) {
        String sql = "INSERT INTO t_short_link (short_code, long_url, status) VALUES (?, ?, 1)";
        jdbcTemplate.update(sql, shortCode, longUrl);
    }
}