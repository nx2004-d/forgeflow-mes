package com.forgeflow.mes;

/**
 * MySQL JSON columns can arrive as UTF-8 bytes in JdbcTemplate row maps
 * when using MariaDB Connector/J. Only call this for known JSON fields.
 */
public final class JdbcJson {
    private JdbcJson() {}

    public static String text(Object value) {
        return value instanceof byte[]
                ? new String((byte[]) value, java.nio.charset.StandardCharsets.UTF_8)
                : value.toString();
    }
}
