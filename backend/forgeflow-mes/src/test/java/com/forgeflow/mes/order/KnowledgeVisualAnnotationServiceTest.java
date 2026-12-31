package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.Assert.*;

public class KnowledgeVisualAnnotationServiceTest {
    private static class Access extends OrderAccess {
        final List<Long> reads=new ArrayList<>();
        boolean reject;
        Access(){super(null,null);}
        @Override public void permission(String permission){if(reject)throw new ServiceException("forbidden",403);}
        @Override public void read(Long id){reads.add(id);}
    }
    private static class Db extends JdbcTemplate {
        String sql; Object[] args; boolean failure;
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args){
            this.sql=sql;this.args=args;if(failure)throw new DataAccessResourceFailureException("offline");
            return Collections.singletonList(Collections.<String,Object>singletonMap("workorderId",123L));
        }
    }
    @Test public void exactImageAndCandidateIntersectionOnly(){
        Db db=new Db();Access access=new Access();KnowledgeVisualAnnotationService service=new KnowledgeVisualAnnotationService(db,access);
        String hash=String.join("",Collections.nCopies(64,"a"));
        assertEquals(1,service.findConfirmed(hash,Arrays.asList(123L,124L)).size());
        assertTrue(db.sql.contains("a.source_sha256=?"));assertTrue(db.sql.contains("a.serial_no IN (?,?)"));
        assertTrue(db.sql.contains("a.review_status='CONFIRMED'"));assertTrue(db.sql.contains("newer.annotation_id>a.annotation_id"));
        assertArrayEquals(new Object[]{hash,123L,124L},db.args);assertEquals(Collections.singletonList(123L),access.reads);
    }
    @Test public void invalidInputsAndPermissionCannotReachData(){
        Db db=new Db();Access access=new Access();KnowledgeVisualAnnotationService service=new KnowledgeVisualAnnotationService(db,access);
        try{service.findConfirmed(null,Collections.<Long>emptyList());fail();}catch(ServiceException expected){}
        assertNull(db.sql);access.reject=true;
        try{service.findConfirmed(String.join("",Collections.nCopies(64,"a")),Collections.<Long>emptyList());fail();}catch(ServiceException expected){}
        assertNull(db.sql);
    }
    @Test public void unavailableStoreFailsClosed(){
        Db db=new Db();db.failure=true;KnowledgeVisualAnnotationService service=new KnowledgeVisualAnnotationService(db,new Access());
        assertTrue(service.findConfirmed(String.join("",Collections.nCopies(64,"b")),Collections.<Long>emptyList()).isEmpty());
    }
}
