package com.forgeflow.mes.badge.service.impl;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.DateUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.common.utils.uuid.IdUtils;
import com.forgeflow.framework.web.service.SysLoginService;
import com.forgeflow.framework.web.service.TokenService;
import com.forgeflow.framework.web.service.UserDetailsServiceImpl;
import com.forgeflow.mes.badge.domain.BadgeMiniBindCode;
import com.forgeflow.mes.badge.domain.BadgeMiniBindRequest;
import com.forgeflow.mes.badge.domain.BadgeMiniBinding;
import com.forgeflow.mes.badge.domain.BadgeMiniPasswordLoginRequest;
import com.forgeflow.mes.badge.domain.BadgeMiniWechatIdentity;
import com.forgeflow.mes.badge.domain.BadgeUserDepartment;
import com.forgeflow.mes.badge.mapper.BadgeMiniAuthMapper;
import com.forgeflow.mes.badge.service.BadgeMiniAccessService;
import com.forgeflow.mes.badge.service.IBadgeMiniAuthService;
import com.forgeflow.mes.badge.service.IBadgeUserDepartmentService;
import com.forgeflow.system.service.ISysUserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
public class BadgeMiniAuthServiceImpl implements IBadgeMiniAuthService
{
    private static final String ACTIVE = "0";
    private static final String UNUSED = "0";
    private static final String BIND_SESSION_PREFIX = "badge:mini:bind:";
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 8;
    private static final long CODE_VALID_MILLIS = 24L * 60L * 60L * 1000L;
    private static final int BIND_SESSION_MINUTES = 10;

    private final SecureRandom secureRandom = new SecureRandom();
    private final RestTemplate restTemplate = new RestTemplate();

    @Autowired
    private BadgeMiniAuthMapper authMapper;

    @Autowired
    private IBadgeUserDepartmentService userDepartmentService;

    @Autowired
    private BadgeMiniAccessService accessService;

    @Autowired
    private ISysUserService userService;

    @Autowired
    private UserDetailsServiceImpl userDetailsService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private SysLoginService loginService;

    @Autowired
    private RedisCache redisCache;

    @Autowired
    private AuthenticationManager authenticationManager;

    @Value("${wechat.miniapp.app-id:}")
    private String appId;

    @Value("${wechat.miniapp.app-secret:}")
    private String appSecret;

    @Value("${wechat.miniapp.password-login-enabled:true}")
    private boolean passwordLoginEnabled;

    @Override
    public AjaxResult loginByWechatCode(String code)
    {
        BadgeMiniWechatIdentity identity = exchangeCode(code);
        BadgeMiniBinding binding = authMapper.selectBindingByOpenId(identity.getOpenId());
        if (binding == null)
        {
            String ticket = IdUtils.fastUUID();
            redisCache.setCacheObject(BIND_SESSION_PREFIX + ticket, identity,
                    BIND_SESSION_MINUTES, TimeUnit.MINUTES);

            Map<String, Object> data = new LinkedHashMap<String, Object>();
            data.put("needBinding", true);
            data.put("sessionTicket", ticket);
            data.put("sessionExpiresIn", BIND_SESSION_MINUTES * 60);
            return AjaxResult.success("微信账号尚未绑定 MES 员工账号", data);
        }
        if (!ACTIVE.equals(binding.getStatus()))
        {
            throw new ServiceException("该微信绑定已停用，请联系管理员");
        }

        SysUser user = requireActiveUser(binding.getUserId());
        LoginUser loginUser = (LoginUser) userDetailsService.createLoginUser(user);
        requireMiniAccess(loginUser);
        Date now = DateUtils.getNowDate();
        authMapper.updateLastLogin(binding.getBindingId(), now);
        return AjaxResult.success("登录成功", buildLoginData(loginUser));
    }

    @Override
    @Transactional
    public AjaxResult bind(BadgeMiniBindRequest request)
    {
        if (request == null || StringUtils.isBlank(request.getSessionTicket()))
        {
            throw new ServiceException("微信登录状态已失效，请重新登录");
        }
        if (StringUtils.isBlank(request.getBindCode()))
        {
            throw new ServiceException("请输入管理员提供的绑定码");
        }

        String sessionKey = BIND_SESSION_PREFIX + request.getSessionTicket().trim();
        BadgeMiniWechatIdentity identity = redisCache.getCacheObject(sessionKey);
        if (identity == null || StringUtils.isBlank(identity.getOpenId()))
        {
            throw new ServiceException("微信登录状态已失效，请重新登录");
        }

        BadgeMiniBinding existingOpenId = authMapper.selectBindingByOpenId(identity.getOpenId());
        if (existingOpenId != null)
        {
            throw new ServiceException("该微信已绑定其他员工账号，请联系管理员处理");
        }

        BadgeMiniBindCode bindCode = authMapper.selectBindCodeByHash(hashCode(request.getBindCode()));
        Date now = DateUtils.getNowDate();
        if (bindCode == null || !UNUSED.equals(bindCode.getStatus()))
        {
            throw new ServiceException("绑定码无效或已经使用");
        }
        if (bindCode.getExpireTime() == null || bindCode.getExpireTime().before(now))
        {
            throw new ServiceException("绑定码已经过期，请让管理员重新生成");
        }

        SysUser user = requireActiveUser(bindCode.getUserId());
        LoginUser loginUser = (LoginUser) userDetailsService.createLoginUser(user);
        requireMiniAccess(loginUser);
        if (authMapper.selectBindingByUserId(user.getUserId()) != null)
        {
            throw new ServiceException("该员工账号已经绑定微信，请联系管理员处理");
        }

        BadgeMiniBinding binding = new BadgeMiniBinding();
        binding.setUserId(user.getUserId());
        binding.setOpenId(identity.getOpenId());
        binding.setUnionId(identity.getUnionId());
        binding.setStatus(ACTIVE);
        binding.setBindTime(now);
        binding.setLastLoginTime(now);
        binding.setCreateBy(user.getUserName());
        binding.setCreateTime(now);
        binding.setUpdateBy(user.getUserName());
        binding.setUpdateTime(now);
        try
        {
            authMapper.insertBinding(binding);
        }
        catch (DuplicateKeyException ex)
        {
            throw new ServiceException("该微信或员工账号已经完成绑定");
        }
        if (authMapper.markCodeUsed(bindCode.getCodeId(), now) != 1)
        {
            throw new ServiceException("绑定码已经被使用，请重新获取");
        }
        redisCache.deleteObject(sessionKey);
        return AjaxResult.success("账号绑定成功", buildLoginData(loginUser));
    }

    @Override
    public AjaxResult loginByPassword(BadgeMiniPasswordLoginRequest request)
    {
        if (!passwordLoginEnabled)
        {
            throw new ServiceException("账号密码登录已关闭，请使用微信登录");
        }
        if (request == null || StringUtils.isBlank(request.getUsername()) || StringUtils.isBlank(request.getPassword()))
        {
            throw new ServiceException("请输入账号和密码");
        }

        Authentication authentication;
        try
        {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername().trim(), request.getPassword()));
        }
        catch (BadCredentialsException ex)
        {
            throw new ServiceException("账号或密码错误");
        }
        catch (Exception ex)
        {
            throw new ServiceException(ex.getMessage());
        }

        LoginUser loginUser = (LoginUser) authentication.getPrincipal();
        requireMiniAccess(loginUser);
        loginService.recordLoginInfo(loginUser.getUserId());
        return AjaxResult.success("登录成功", buildLoginData(loginUser));
    }

    @Override
    public Map<String, Object> getBindingStatus(Long userId)
    {
        SysUser user = requireActiveUser(userId);
        List<BadgeUserDepartment> departments = userDepartmentService.selectByUserId(userId);
        BadgeMiniBinding binding = authMapper.selectBindingByUserId(userId);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("userId", user.getUserId());
        data.put("userName", user.getUserName());
        data.put("nickName", user.getNickName());
        data.put("departments", departments);
        data.put("bound", binding != null);
        if (binding != null)
        {
            data.put("openId", maskOpenId(binding.getOpenId()));
            data.put("bindTime", binding.getBindTime());
            data.put("lastLoginTime", binding.getLastLoginTime());
            data.put("bindingStatus", binding.getStatus());
        }
        return data;
    }

    @Override
    @Transactional
    public Map<String, Object> generateBindingCode(Long userId, String operator)
    {
        SysUser user = requireActiveUser(userId);
        LoginUser loginUser = (LoginUser) userDetailsService.createLoginUser(user);
        requireMiniAccess(loginUser);
        if (authMapper.selectBindingByUserId(userId) != null)
        {
            throw new ServiceException("该员工账号已绑定微信，请先解绑");
        }

        authMapper.invalidateCodesByUserId(userId);
        String plainCode = generateCode();
        Date now = DateUtils.getNowDate();
        Date expireTime = new Date(now.getTime() + CODE_VALID_MILLIS);

        BadgeMiniBindCode bindCode = new BadgeMiniBindCode();
        bindCode.setUserId(userId);
        bindCode.setCodeHash(hashCode(plainCode));
        bindCode.setStatus(UNUSED);
        bindCode.setExpireTime(expireTime);
        bindCode.setCreateBy(StringUtils.defaultIfEmpty(operator, "admin"));
        bindCode.setCreateTime(now);
        authMapper.insertBindCode(bindCode);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("bindCode", formatCode(plainCode));
        data.put("expireTime", expireTime);
        data.put("userId", user.getUserId());
        data.put("userName", user.getUserName());
        data.put("nickName", user.getNickName());
        return data;
    }

    @Override
    @Transactional
    public void unbind(Long userId, String operator)
    {
        requireActiveUser(userId);
        authMapper.deleteBindingByUserId(userId);
        authMapper.invalidateCodesByUserId(userId);
    }

    @Override
    @Transactional
    public void deleteByUserIds(Long[] userIds)
    {
        if (userIds == null || userIds.length == 0)
        {
            return;
        }
        authMapper.deleteBindingByUserIds(userIds);
        authMapper.invalidateCodesByUserIds(userIds);
    }

    private BadgeMiniWechatIdentity exchangeCode(String code)
    {
        if (StringUtils.isBlank(code))
        {
            throw new ServiceException("微信登录凭证不能为空");
        }
        String effectiveAppId = StringUtils.isBlank(appId)
                ? System.getenv("WECHAT_MINIAPP_APP_ID") : appId;
        String effectiveAppSecret = StringUtils.isBlank(appSecret)
                ? System.getenv("WECHAT_MINIAPP_APP_SECRET") : appSecret;
        if (StringUtils.isBlank(effectiveAppId) || StringUtils.isBlank(effectiveAppSecret))
        {
            throw new ServiceException("尚未配置微信小程序 AppID 和密钥");
        }

        String url = UriComponentsBuilder
                .fromHttpUrl("https://api.weixin.qq.com/sns/jscode2session")
                .queryParam("appid", effectiveAppId.trim())
                .queryParam("secret", effectiveAppSecret.trim())
                .queryParam("js_code", code.trim())
                .queryParam("grant_type", "authorization_code")
                .build()
                .encode()
                .toUriString();
        String response;
        try
        {
            response = restTemplate.getForObject(url, String.class);
        }
        catch (RestClientException ex)
        {
            throw new ServiceException("连接微信登录服务失败，请稍后重试");
        }

        JSONObject result = JSON.parseObject(response);
        String openId = result == null ? null : result.getString("openid");
        if (StringUtils.isBlank(openId))
        {
            String message = result == null ? null : result.getString("errmsg");
            throw new ServiceException("微信登录失败" + (StringUtils.isBlank(message) ? "" : "：" + message));
        }
        return new BadgeMiniWechatIdentity(openId, result.getString("unionid"));
    }

    private SysUser requireActiveUser(Long userId)
    {
        SysUser user = userId == null ? null : userService.selectUserById(userId);
        if (user == null || "2".equals(user.getDelFlag()))
        {
            throw new ServiceException("员工账号不存在或已删除");
        }
        if (!ACTIVE.equals(user.getStatus()))
        {
            throw new ServiceException("员工账号已停用，请联系管理员");
        }
        return user;
    }

    private void requireAssignedDepartment(Long userId)
    {
        if (userDepartmentService.selectByUserId(userId).isEmpty())
        {
            throw new ServiceException("员工账号尚未分配生产部门，请联系管理员");
        }
    }

    private void requireMiniAccess(LoginUser loginUser)
    {
        if (!accessService.isManager(loginUser))
        {
            requireAssignedDepartment(loginUser.getUserId());
        }
    }

    private Map<String, Object> buildLoginData(LoginUser loginUser)
    {
        String token = tokenService.createToken(loginUser);
        SysUser user = loginUser.getUser();
        List<BadgeUserDepartment> departments = userDepartmentService.selectByUserId(user.getUserId());

        Map<String, Object> userData = new LinkedHashMap<String, Object>();
        userData.put("userId", user.getUserId());
        userData.put("userName", user.getUserName());
        userData.put("nickName", user.getNickName());
        userData.put("avatar", user.getAvatar());

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put(Constants.TOKEN, token);
        data.put("needBinding", false);
        data.put("expiresAt", loginUser.getExpireTime());
        data.put("user", userData);
        data.put("departments", departmentPayload(departments));
        data.put("access", accessService.buildAccessPayload(loginUser, !departments.isEmpty()));
        return data;
    }

    private List<Map<String, Object>> departmentPayload(List<BadgeUserDepartment> departments)
    {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (BadgeUserDepartment department : departments)
        {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("departmentId", department.getWorkshopId());
            item.put("departmentCode", department.getWorkshopCode());
            item.put("departmentName", department.getWorkshopName());
            item.put("primary", "Y".equals(department.getPrimaryFlag()));
            result.add(item);
        }
        return result;
    }

    private String generateCode()
    {
        StringBuilder value = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++)
        {
            value.append(CODE_ALPHABET.charAt(secureRandom.nextInt(CODE_ALPHABET.length())));
        }
        return value.toString();
    }

    private String formatCode(String code)
    {
        return code.substring(0, 4) + "-" + code.substring(4);
    }

    private String hashCode(String code)
    {
        String normalized = normalizeCode(code);
        if (StringUtils.isBlank(normalized))
        {
            throw new ServiceException("绑定码不能为空");
        }
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte value : bytes)
            {
                result.append(String.format("%02x", value & 0xff));
            }
            return result.toString();
        }
        catch (NoSuchAlgorithmException ex)
        {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private String normalizeCode(String code)
    {
        return code == null ? null : code.replace("-", "").replace(" ", "").trim().toUpperCase();
    }

    private String maskOpenId(String openId)
    {
        if (StringUtils.isBlank(openId) || openId.length() <= 8)
        {
            return "已绑定";
        }
        return openId.substring(0, 4) + "****" + openId.substring(openId.length() - 4);
    }
}
