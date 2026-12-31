package com.forgeflow.framework.manager.factory;

import com.forgeflow.system.domain.SysOperLog;
import com.forgeflow.system.mapper.SysOperLogMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimerTask;
import org.junit.Assume;
import org.junit.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.Assert.*;

public class OperLogBatcherMysqlTest
{
    @Test
    public void rejectedInsertKeepsValidNeighborsExactlyOnce() throws Exception
    {
        String url = System.getenv("FORGEFLOW_FLOW_TEST_URL");
        String uuid = System.getenv("FORGEFLOW_TEST_SERVER_UUID");
        Assume.assumeTrue("Requires the isolated CI database", url != null);
        assertTrue("Loopback forgeflow_test required", url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]{1,5}/forgeflow_test[?][^#\\s]+"));
        assertTrue("Missing test server identity", uuid != null && uuid.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"));
        SingleConnectionDataSource source = new SingleConnectionDataSource(url, "forgeflow_local",
                System.getenv("FORGEFLOW_FLOW_TEST_PASSWORD"), true);
        try
        {
            JdbcTemplate db = new JdbcTemplate(source);
            assertEquals(Boolean.TRUE, db.queryForObject("SELECT DATABASE()='forgeflow_test' AND @@server_uuid=?", Boolean.class, uuid));
            // Shadow the real table only on this connection. Both JDBC and MyBatis use the same session.
            db.execute("CREATE TEMPORARY TABLE audit_shape LIKE sys_oper_log");
            db.execute("CREATE TEMPORARY TABLE sys_oper_log LIKE audit_shape");
            db.execute("SET SESSION sql_mode='STRICT_TRANS_TABLES'");

            SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setTypeAliases(SysOperLog.class);
            factory.setMapperLocations(new ClassPathResource("mapper/system/SysOperLogMapper.xml"));
            SysOperLogMapper mapper = new SqlSessionTemplate(factory.getObject()).getMapper(SysOperLogMapper.class);
            List<TimerTask> tasks = new ArrayList<>();
            List<Integer> attempts = new ArrayList<>();
            OperLogBatcher batcher = new OperLogBatcher(tasks::add, logs -> {
                attempts.add(logs.size());
                mapper.insertOperlogs(logs);
            });
            batcher.add(entry("one", 0));
            batcher.add(entry("two", 1));
            tasks.remove(0).run();
            batcher.add(entry("before", 1));
            batcher.add(entry(String.join("", Collections.nCopies(51, "x")), 0));
            batcher.add(entry("after", 0));
            tasks.remove(0).run();

            assertTrue(tasks.isEmpty());
            assertEquals(Arrays.asList(2, 3, 1, 1, 1), attempts);
            assertEquals(Arrays.asList("one:0", "two:1", "before:1", "after:0"),
                db.query("SELECT title,status,oper_url,oper_time FROM sys_oper_log ORDER BY oper_id", (rs, index) -> {
                    String title = rs.getString("title");
                    assertEquals("/synthetic/" + title, rs.getString("oper_url"));
                    assertNotNull(rs.getTimestamp("oper_time"));
                    return title + ":" + rs.getInt("status");
                }));
        }
        finally
        {
            source.destroy();
        }
    }

    private SysOperLog entry(String title, int status)
    {
        SysOperLog entry = new SysOperLog();
        entry.setTitle(title);
        entry.setStatus(status);
        entry.setOperUrl("/synthetic/" + title);
        return entry;
    }
}
