package com.forgeflow.mes.order.quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.redis.RedisCache;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderFields;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Issue a short-lived, actor-bound challenge only after the workplace transaction rolled back. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QualityChallenge {
    private final RedisCache redis;
    public QualityChallenge(RedisCache redis) {this.redis=redis;}

    private String key(String ticket) {return "quality:check:"+SecurityUtils.getUserId()+":"+ticket;}

    @ExceptionHandler(QualityGate.Required.class)
    public AjaxResult needed(QualityGate.Required required) {
        return new AjaxResult(460,required.getMessage(),issue(required.data));
    }
    Map<String,Object> issue(Map<String,Object> context) {
        String ticket=UUID.randomUUID().toString();
        redis.setCacheObject(key(ticket),OrderFields.json(context),30,TimeUnit.MINUTES);
        Map<String,Object> out=new LinkedHashMap<>(context);
        out.remove("authorization");
        out.remove("samplePhotoSha");
        out.put("ticket",ticket);
        return out;
    }
    Map<String,Object> read(String ticket) {
        String json=redis.getCacheObject(key(ticket));
        if(json==null)throw QualityPolicy.conflict("质检信息已过期或账号已切换，请从原工序重新提交");
        try {return OrderFields.object(new ObjectMapper().readValue(json,Map.class));}
        catch(Exception ex){throw QualityPolicy.conflict("请刷新工单重新检查");}
    }
}
