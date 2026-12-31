package com.forgeflow.mes.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class PlatingRequestService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;

    public PlatingRequestService(JdbcTemplate jdbc, ObjectMapper mapper, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.transaction = new TransactionTemplate(manager);
        // Capacity checks run after taking the dispatch lock and must see the previous holder's writes.
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Map<String, Object> execute(String header, String operationId, String route, Object payload,
                                       Supplier<Map<String, Object>> action) {
        return execute(header, operationId, route, payload, () -> {}, action);
    }

    public Map<String, Object> execute(String header, String operationId, String route, Object payload,
                                       Runnable authorizeReplay, Supplier<Map<String, Object>> action) {
        return execute(header, operationId, route, payload, authorizeReplay, action, false);
    }

    Map<String, Object> execute(String header, String operationId, String route, Object payload,
                                Runnable authorizeReplay, Supplier<Map<String, Object>> action, boolean markReplay) {
        String key = canonicalUuid(operationId);
        if (header != null && !key.equals(canonicalUuid(header))) {
            throw new ServiceException("请求编号与操作编号不一致", 400);
        }
        long actor = SecurityUtils.getUserId();
        String hash = payloadHash(payload);
        return transaction.execute(status -> {
            // The unique-key lock serializes retries even when the first response was lost.
            jdbc.update("INSERT INTO mes_plating_request(request_id,actor_id,request_route,payload_hash) VALUES (?,?,?,?) "
                    + "ON DUPLICATE KEY UPDATE request_id=request_id", key, actor, route, hash);
            Map<String, Object> saved = jdbc.queryForMap("SELECT actor_id,request_route,payload_hash,receipt_json "
                    + "FROM mes_plating_request WHERE request_id=? FOR UPDATE", key);
            if (((Number) saved.get("actor_id")).longValue() != actor) {
                throw new ServiceException("该操作编号属于其他账号", 403);
            }
            if (!route.equals(saved.get("request_route")) || !hash.equals(saved.get("payload_hash"))) {
                throw new ServiceException("操作编号已绑定其他内容", 409);
            }
            if (saved.get("receipt_json") != null) {
                authorizeReplay.run();
                Map<String, Object> receipt = readReceipt((String) saved.get("receipt_json"));
                if (markReplay) receipt.put("replayed", true);
                return receipt;
            }
            Map<String, Object> receipt = action.get();
            jdbc.update("UPDATE mes_plating_request SET receipt_json=? WHERE request_id=?", writeReceipt(receipt), key);
            return receipt;
        });
    }

    private String canonicalUuid(String value) {
        try {
            String normalized = UUID.fromString(value).toString();
            if (normalized.equalsIgnoreCase(value)) {
                return normalized;
            }
        } catch (IllegalArgumentException | NullPointerException invalid) {
            // Invalid client input is reported uniformly.
        }
        throw new ServiceException("操作编号必须是 UUID", 400);
    }

    private String payloadHash(Object payload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(payload));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value & 0xF0) >>> 4, 16));
                hex.append(Character.forDigit(value & 0x0F, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException | JsonProcessingException ex) {
            throw new IllegalStateException("Unable to encode the plating request", ex);
        }
    }

    private String writeReceipt(Map<String, Object> receipt) {
        try {
            return mapper.writeValueAsString(receipt);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Unable to encode the plating receipt", ex);
        }
    }

    private Map<String, Object> readReceipt(String data) {
        try {
            return mapper.readValue(data, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (JsonProcessingException ex) {
            throw new ServiceException("操作回执暂不可读，请使用原操作编号重试", 503);
        }
    }
}
