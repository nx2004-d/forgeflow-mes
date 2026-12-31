package com.forgeflow.mes.badge.service;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.mes.badge.domain.BadgeMiniBindRequest;
import com.forgeflow.mes.badge.domain.BadgeMiniPasswordLoginRequest;

import java.util.Map;

public interface IBadgeMiniAuthService
{
    AjaxResult loginByWechatCode(String code);

    AjaxResult bind(BadgeMiniBindRequest request);

    AjaxResult loginByPassword(BadgeMiniPasswordLoginRequest request);

    Map<String, Object> getBindingStatus(Long userId);

    Map<String, Object> generateBindingCode(Long userId, String operator);

    void unbind(Long userId, String operator);

    void deleteByUserIds(Long[] userIds);
}
