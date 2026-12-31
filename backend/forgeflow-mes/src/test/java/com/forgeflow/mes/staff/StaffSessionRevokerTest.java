package com.forgeflow.mes.staff;

import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.framework.config.FastJson2JsonRedisSerializer;
import com.forgeflow.framework.web.service.TokenService;
import com.forgeflow.system.mapper.SysUserMapper;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.Assert.*;

public class StaffSessionRevokerTest {
    private final Map<String,LoginUser> sessions=new LinkedHashMap<>();
    private final List<String> removed=new ArrayList<>();
    private boolean committed;
    private RuntimeException cacheFailure;
    private final StaffSessionRevoker revoker=new StaffSessionRevoker(new RedisCache() {
        @Override public Collection<String> keys(String pattern) {
            assertTrue(committed);
            if(cacheFailure!=null) throw cacheFailure;
            return sessions.keySet();
        }
        @Override @SuppressWarnings("unchecked")
        public <T> T getCacheObject(String key) { return (T)sessions.get(key); }
    }, new TokenService() {
        @Override public void revokeStaffToken(String token) { removed.add(token); }
    }, (SysUserMapper)Proxy.newProxyInstance(SysUserMapper.class.getClassLoader(),new Class<?>[]{SysUserMapper.class},
        (proxy,method,args)->{
            if("invalidateUserSessions".equals(method.getName())) {
                assertFalse(committed);
                assertArrayEquals(new Long[]{7L},(Long[])args[0]);
                return 1;
            }
            assertEquals("selectActiveAuthVersion",method.getName());
            assertEquals(Long.valueOf(7L),args[0]);
            return 2L;
        }));

    private void session(String key,Long id,Long version) {
        SysUser user=new SysUser(id);
        user.setAuthVersion(version);
        LoginUser login=new LoginUser(id,null,user,Collections.emptySet());
        FastJson2JsonRedisSerializer<Object> serializer=new FastJson2JsonRedisSerializer<>(Object.class);
        sessions.put(Constants.LOGIN_TOKEN_KEY+key,(LoginUser)serializer.deserialize(serializer.serialize(login)));
    }

    @Test public void cleanupSkipsNewLoginsAndOtherEmployees() {
        session("old",7L,1L);
        session("legacy",7L,null);
        session("colleague",8L,1L);
        TransactionSynchronizationManager.initSynchronization();
        try {
            revoker.invalidate(Arrays.asList(7L,7L));
            committed=true;
            session("new",7L,2L);
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertEquals(Arrays.asList("old","legacy"),removed);
        } finally { TransactionSynchronizationManager.clearSynchronization(); }
    }

    @Test public void cacheOutageDoesNotReportAnAlreadyCommittedChangeAsFailed() {
        verifyCommittedChange(new DataAccessResourceFailureException("offline"));
    }

    @Test public void cacheDecodingFailureDoesNotUndoAnAlreadyCommittedChange() {
        verifyCommittedChange(new IllegalArgumentException("unreadable cached value"));
    }

    private void verifyCommittedChange(RuntimeException failure) {
        cacheFailure=failure;
        TransactionSynchronizationManager.initSynchronization();
        try {
            revoker.invalidate(Collections.singleton(7L));
            committed=true;
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertTrue(removed.isEmpty());
        } finally { TransactionSynchronizationManager.clearSynchronization(); }
    }
}
