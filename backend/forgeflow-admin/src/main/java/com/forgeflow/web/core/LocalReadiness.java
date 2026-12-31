package com.forgeflow.web.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 本机守护进程通过独立状态文件读取结果，不对外开放监控接口。 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "forgeflow.watch.status-file")
public class LocalReadiness {
    private static final Logger LOG = LoggerFactory.getLogger(LocalReadiness.class);
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final BadgeOrderFlowService flow;
    private final Path file;
    private final ObjectMapper json;

    public LocalReadiness(JdbcTemplate jdbc, StringRedisTemplate redis, BadgeOrderFlowService flow,
                          ObjectMapper json, Environment environment) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.flow = flow;
        this.json = json;
        this.file = Paths.get(environment.getRequiredProperty("forgeflow.watch.status-file")).toAbsolutePath();
    }

    private static boolean available(BooleanSupplier probe) {
        try { return probe.getAsBoolean(); }
        catch (RuntimeException failure) { return false; }
    }

    static Map<String,Object> check(BooleanSupplier sql, BooleanSupplier business, BooleanSupplier cache, Supplier<String> scan) {
        Map<String,Object> state = new LinkedHashMap<>();
        state.put("checkedAt", System.currentTimeMillis());
        boolean database = available(sql);
        state.put("database", database);
        state.put("orders", database && available(business));
        state.put("cache", available(cache));
        try { state.put("scanBase", scan.get()); }
        catch (RuntimeException unavailable) { state.put("scanBase", ""); }
        return state;
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 15000)
    public void refresh() {
        Map<String,Object> state = check(
            () -> Integer.valueOf(1).equals(jdbc.queryForObject("SELECT 1", Integer.class)),
            () -> jdbc.queryForList("SELECT w.workorder_id,f.flow_id,u.auth_version,l.quantity "
                + "FROM pro_workorder w JOIN badge_order_flow f ON w.workorder_id=f.workorder_id "
                + "JOIN mes_route_lot l ON l.workorder_id=w.workorder_id JOIN sys_user u ON u.user_id=l.actor WHERE 1=0").isEmpty(),
            () -> "PONG".equals(redis.execute((RedisCallback<String>) connection -> connection.ping())),
            flow::currentScanBase);
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "readiness-", ".tmp");
            try {
                Files.write(temp, json.writeValueAsBytes(state));
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temp); }
        } catch (IOException | SecurityException e) {
            LOG.warn("本机健康状态写入失败，请核对状态目录及服务账号权限");
        }
    }
}
