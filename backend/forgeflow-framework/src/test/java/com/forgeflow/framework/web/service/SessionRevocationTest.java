package com.forgeflow.framework.web.service;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.servlet.http.HttpServletRequest;
import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.system.mapper.SysUserMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.Assert.*;

public class SessionRevocationTest
{
    private final Map<Long, Long> activeVersions = new HashMap<>();
    private final Map<String, Object> cache = new HashMap<>();
    private final String signingKey = Base64.getEncoder().encodeToString(new byte[64]);
    private final TokenService tokens = new TokenService() {
        @Override public void setUserAgent(LoginUser login) {}
    };

    @Before
    public void prepare() throws Exception
    {
        inject("header", "Authorization");
        inject("secret", signingKey);
        inject("expireTime", 60);
        inject("jdbc", new JdbcTemplate() {
            @Override public List<Map<String, Object>> queryForList(String sql, Object... args) {
                assertTrue(sql.contains("auth_version") && sql.endsWith("FOR SHARE"));
                Long version = activeVersions.get(args[0]);
                if (version == null) return Collections.emptyList();
                Map<String, Object> current = new HashMap<>();
                current.put("user_name", "employee" + args[0]);
                current.put("password", "hash" + args[0]);
                current.put("status", "0");
                current.put("del_flag", "0");
                current.put("auth_version", version);
                return Collections.singletonList(current);
            }
        });
        inject("redisCache", new RedisCache() {
            @Override public <T> void setCacheObject(String key, T value, Integer timeout, TimeUnit unit) {
                cache.put(key, value);
            }
            @Override @SuppressWarnings("unchecked")
            public <T> T getCacheObject(String key) { return (T) cache.get(key); }
            @Override public boolean deleteObject(String key) { return cache.remove(key) != null; }
        });
        inject("userMapper", Proxy.newProxyInstance(SysUserMapper.class.getClassLoader(),
            new Class<?>[]{SysUserMapper.class}, (proxy, method, args) -> {
                assertEquals("selectActiveAuthVersion", method.getName());
                return activeVersions.get(args[0]);
            }));
    }

    @Test
    public void revocationCoversEveryDeviceAndSurvivesReactivationAndLateRefresh()
    {
        LoginUser first = login(21L, 8L, 0L);
        String web = tokens.createToken(first);
        String mobile = tokens.createToken(login(21L, 8L, 0L));
        String colleague = tokens.createToken(login(22L, 8L, 0L));
        String otherDept = tokens.createToken(login(23L, 9L, 0L));
        assertSame(first, http(web));

        activeVersions.remove(21L);
        assertNull(http(web));
        assertFalse(cache.containsKey(Constants.LOGIN_TOKEN_KEY + first.getToken()));
        activeVersions.put(21L, 2L);
        first.getUser().setAuthVersion(2L);
        tokens.refreshToken(first);
        assertNull(http(web));
        assertNull(tokens.getUserByToken(mobile));
        assertNotNull(http(colleague));
        assertNotNull(http(otherDept));
        assertNotNull(http(tokens.createToken(login(21L, 9L, 2L))));
    }

    @Test
    public void permissionsChangeInvalidatesTokensWithoutAccountDeactivation()
    {
        String token = tokens.createToken(login(31L, 8L, 1L));
        assertNotNull(tokens.getUserByToken(token));
        activeVersions.put(31L, 2L);
        assertNull(tokens.getUserByToken(token));
        assertTrue(cache.isEmpty());
    }

    @Test
    public void authorizationChangedDuringLoginCannotBeReissuedWithTheLatestVersion()
    {
        LoginUser stale = login(31L, 8L, 0L);
        activeVersions.put(31L, 1L);
        assertThrows(ServiceException.class, () -> tokens.createToken(stale));
        activeVersions.remove(31L);
        assertThrows(ServiceException.class, () -> tokens.createToken(stale));
        stale.getUser().setAuthVersion(null);
        assertThrows(IllegalStateException.class, () -> tokens.createToken(stale));
        assertTrue(cache.isEmpty());
    }

    @Test
    public void unversionedSessionCannotMatchVersionZero()
    {
        LoginUser user = login(41L, 8L, 0L);
        tokens.createToken(user);
        String legacy = Jwts.builder().claim(Constants.LOGIN_USER_KEY, user.getToken())
            .signWith(SignatureAlgorithm.HS512, signingKey).compact();
        assertNull(http(legacy));
    }

    @Test
    public void mixedRolesKeepOnlyActiveAssignmentsAndAdminDoesNotNeedAnAssignment()
    {
        SysUser user = new SysUser(21L);
        SysRole disabled = new SysRole(2L);
        disabled.setStatus("1");
        SysRole enabled = new SysRole(3L);
        enabled.setStatus("0");
        user.setRoles(Arrays.asList(disabled, enabled));
        assertTrue(SysPermissionService.retainActiveRoles(user));
        assertEquals(Collections.singletonList(enabled), user.getRoles());
        assertTrue(SysPermissionService.retainActiveRoles(new SysUser(1L)));
        user.setRoles(Collections.singletonList(disabled));
        assertThrows(ServiceException.class, () -> new UserDetailsServiceImpl().createLoginUser(user));
    }

    private LoginUser login(Long id, Long department, Long version)
    {
        activeVersions.put(id, version);
        SysUser user = new SysUser(id);
        user.setUserName("employee" + id);
        user.setPassword("hash" + id);
        user.setDeptId(department);
        user.setAuthVersion(version);
        return new LoginUser(id, department, user, Collections.singleton("badge:flow:receive"));
    }

    private LoginUser http(String token)
    {
        return tokens.getLoginUser((HttpServletRequest) Proxy.newProxyInstance(
            HttpServletRequest.class.getClassLoader(), new Class<?>[]{HttpServletRequest.class},
            (proxy, method, args) -> Constants.TOKEN_PREFIX + token));
    }

    private void inject(String name, Object value) throws Exception
    {
        Field field = TokenService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(tokens, value);
    }
}
