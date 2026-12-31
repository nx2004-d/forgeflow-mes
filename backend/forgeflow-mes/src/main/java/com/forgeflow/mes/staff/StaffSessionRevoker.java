package com.forgeflow.mes.staff;

import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.framework.web.service.TokenService;
import com.forgeflow.system.mapper.SysUserMapper;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Change the authorization version in the staff transaction. Redis cleanup runs only after commit. */
@Component
class StaffSessionRevoker {
    private static final Logger log=LoggerFactory.getLogger(StaffSessionRevoker.class);
    private final RedisCache cache;
    private final TokenService tokens;
    private final SysUserMapper users;
    StaffSessionRevoker(RedisCache cache,TokenService tokens,SysUserMapper users) {
        this.cache=cache; this.tokens=tokens; this.users=users;
    }

    void invalidate(Collection<Long> userIds) {
        if(userIds.isEmpty()) return;
        Set<Long> affected=new HashSet<>(userIds);
        if(users.invalidateUserSessions(affected.toArray(new Long[0]))!=affected.size())
            throw StaffInput.conflict("员工账号已变化，请刷新后重试");
        revokeAfterCommit(affected);
    }

    void revokeAfterCommit(Set<Long> affected) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    for(String key:cache.keys(Constants.LOGIN_TOKEN_KEY+"*")) {
                        LoginUser active=cache.getCacheObject(key);
                        if(active==null||!affected.contains(active.getUserId())) continue;
                        // A new login can finish between the database commit and this scan.
                        Long version=active.getUser()==null?null:active.getUser().getAuthVersion();
                        if(version!=null&&version.equals(users.selectActiveAuthVersion(active.getUserId()))) continue;
                        tokens.revokeStaffToken(key.substring(Constants.LOGIN_TOKEN_KEY.length()));
                    }
                } catch(RuntimeException ex) {
                    // Redis decoding and mapper failures can also occur after the durable change.
                    log.warn("员工旧会话已通过权限版本失效，缓存清理失败 ({})",ex.getClass().getSimpleName());
                }
            }
        });
    }
}
