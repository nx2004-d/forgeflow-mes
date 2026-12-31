package com.forgeflow.framework.web.service;

import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.system.mapper.SysUserMapper;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class StaffTokenRevocationTest
{
    private final MemoryCache cache = new MemoryCache();
    private Runnable duringVersionRead;
    private final TokenService tokens = new TokenService() {
        @Override public void setUserAgent(LoginUser loginUser) { /* No request context in this test. */ }
    };
    private final String signingKey = Base64.getEncoder().encodeToString(
            (UUID.randomUUID().toString() + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));

    public StaffTokenRevocationTest() throws ReflectiveOperationException
    {
        setField("header", "Authorization");
        setField("secret", signingKey);
        setField("expireTime", 30);
        setField("redisCache", cache);
        setField("userMapper", Proxy.newProxyInstance(SysUserMapper.class.getClassLoader(),
                new Class<?>[]{SysUserMapper.class}, (proxy, method, args) -> {
                    assertEquals("selectActiveAuthVersion", method.getName());
                    assertEquals(42L, args[0]);
                    if (duringVersionRead != null) duringVersionRead.run();
                    return 0L;
                }));
    }

    @Test
    public void revokedTokenStaysInvalidEvenWhenAnOlderRefreshWritesItBack()
    {
        LoginUser oldSession = session("employee-session");
        LoginUser anotherSession = session("another-employee-session");
        String oldJwt = jwt(oldSession);
        String otherJwt = jwt(anotherSession);
        String oldCacheKey = Constants.LOGIN_TOKEN_KEY + oldSession.getToken();
        assertSame(oldSession, tokens.getLoginUser(request(oldJwt)));
        assertSame(anotherSession, tokens.getUserByToken(otherJwt));

        cache.actions.clear();
        tokens.revokeStaffToken(oldSession.getToken());
        assertEquals(2, cache.actions.size());
        String markerKey = cache.actions.get(0).substring("set:".length());
        assertTrue(cache.actions.get(0).startsWith("set:"));
        assertEquals("delete:" + oldCacheKey, cache.actions.get(1));
        assertTrue(cache.ttlMinutes.get(markerKey) > 30);

        cache.values.put(oldCacheKey, oldSession);
        assertNull(tokens.getLoginUser(request(oldJwt)));
        assertNull(tokens.getUserByToken(oldJwt));
        cache.actions.clear();
        tokens.refreshToken(oldSession);
        assertTrue(cache.actions.isEmpty());
        assertSame(anotherSession, tokens.getLoginUser(request(otherJwt)));
        tokens.refreshToken(anotherSession);
        assertEquals(Integer.valueOf(30), cache.ttlMinutes.get(Constants.LOGIN_TOKEN_KEY + anotherSession.getToken()));
    }

    @Test
    public void revocationDuringVersionLookupCannotAuthorizeAnAlreadyReadSession()
    {
        LoginUser session = session("concurrent-read");
        duringVersionRead = () -> tokens.revokeStaffToken(session.getToken());
        assertNull(tokens.getUserByToken(jwt(session)));
        assertFalse(cache.values.containsKey(Constants.LOGIN_TOKEN_KEY + session.getToken()));
    }

    @Test
    public void refreshThatRacesRevocationRemovesItsStaleCacheWrite()
    {
        LoginUser user = session("racing-session");
        String sessionKey = Constants.LOGIN_TOKEN_KEY + user.getToken();
        cache.beforeNextWrite = () -> tokens.revokeStaffToken(user.getToken());

        tokens.refreshToken(user);

        assertFalse(cache.values.containsKey(sessionKey));
        assertNull(tokens.getLoginUser(request(jwt(user))));
    }

    @Test
    public void tokenIssuanceRejectsCredentialsChangedSinceAuthentication() throws ReflectiveOperationException
    {
        String originalHash = UUID.randomUUID().toString();
        String newHash = UUID.randomUUID().toString();
        Map<String, Object> current = new HashMap<>();
        current.put("user_name", "updated_account");
        current.put("password", newHash);
        current.put("status", "0");
        current.put("del_flag", "0");
        current.put("auth_version", 0L);
        setField("jdbc", new JdbcTemplate() {
            @Override public List<Map<String, Object>> queryForList(String sql, Object... args)
            {
                assertTrue(sql.endsWith("FOR SHARE"));
                assertArrayEquals(new Object[] { 42L }, args);
                return Collections.singletonList(current);
            }
        });

        assertThrows(ServiceException.class, () -> tokens.createToken(authenticated("original_account",newHash)));
        assertThrows(ServiceException.class, () -> tokens.createToken(authenticated("updated_account",originalHash)));
        assertTrue(cache.values.isEmpty());

        LoginUser fresh = authenticated("updated_account", newHash);
        String jwt = tokens.createToken(fresh);
        assertSame(fresh, tokens.getUserByToken(jwt));

        current.put("status", "1");
        assertThrows(ServiceException.class, () -> tokens.createToken(authenticated("updated_account",newHash)));
        current.put("status", "0");
        current.put("del_flag", "2");
        assertThrows(ServiceException.class, () -> tokens.createToken(authenticated("updated_account",newHash)));
        assertEquals(1, cache.values.size());
    }

    private LoginUser authenticated(String name, String passwordHash)
    {
        SysUser user = new SysUser(42L);
        user.setAuthVersion(0L);
        user.setUserName(name);
        user.setPassword(passwordHash);
        return new LoginUser(42L,null,user,Collections.emptySet());
    }

    private LoginUser session(String token)
    {
        LoginUser user = authenticated("employee", UUID.randomUUID().toString());
        user.setToken(token);
        tokens.refreshToken(user);
        return user;
    }

    private String jwt(LoginUser user)
    {
        return Jwts.builder().claim(Constants.LOGIN_USER_KEY, user.getToken())
                .claim("authVersion", user.getUser().getAuthVersion().toString())
                .signWith(SignatureAlgorithm.HS512, signingKey).compact();
    }

    private HttpServletRequest request(String jwt)
    {
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, arguments) -> {
                    if ("getHeader".equals(method.getName()) && "Authorization".equals(arguments[0]))
                    {
                        return Constants.TOKEN_PREFIX + jwt;
                    }
                    throw new AssertionError("Unexpected request method " + method.getName());
                });
    }

    private void setField(String name, Object value) throws ReflectiveOperationException
    {
        Field field = TokenService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(tokens, value);
    }

    private static final class MemoryCache extends RedisCache
    {
        private final Map<String, Object> values = new HashMap<>();
        private final Map<String, Integer> ttlMinutes = new HashMap<>();
        private final List<String> actions = new ArrayList<>();
        private Runnable beforeNextWrite;

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getCacheObject(String key)
        {
            return (T) values.get(key);
        }

        @Override
        public <T> void setCacheObject(String key, T value, Integer timeout, TimeUnit unit)
        {
            if (beforeNextWrite != null)
            {
                Runnable callback = beforeNextWrite;
                beforeNextWrite = null;
                callback.run();
            }
            values.put(key, value);
            ttlMinutes.put(key, (int) unit.toMinutes(timeout));
            actions.add("set:" + key);
        }

        @Override
        public boolean deleteObject(String key)
        {
            actions.add("delete:" + key);
            return values.remove(key) != null;
        }
    }
}
