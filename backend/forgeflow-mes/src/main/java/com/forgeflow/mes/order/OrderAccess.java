package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class OrderAccess {
    private final JdbcTemplate jdbc;
    private final BadgeOrderFlowMapper flow;
    public OrderAccess(JdbcTemplate jdbc,BadgeOrderFlowMapper flow) { this.jdbc=jdbc; this.flow=flow; }
    public boolean has(String permission) {
        Set<String> p=SecurityUtils.getLoginUser().getPermissions();
        return p!=null && (p.contains("*:*:*") || p.contains(permission));
    }
    public void permission(String permission) { if(!has(permission)) throw new ServiceException("没有此操作权限",403); }
    public void read(Long id) { checkRead(id,false); }
    public void readBusiness(Long id) { checkRead(id,true); }
    private void checkRead(Long id,boolean business) {
        if(id==null || jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder WHERE workorder_id=?",Integer.class,id)==0)
            throw new ServiceException("订单不存在",404);
        if(!canReadExisting(id,business)) throw new ServiceException("无权访问该订单",403);
    }
    boolean canReadExisting(Long id) { return canReadExisting(id,false); }
    private boolean canReadExisting(Long id,boolean business) {
        if(has("mes:pro:workorder:query") || has("mes:pro:workorder:list")) return true;
        List<String> templates=jdbc.queryForList("SELECT template_version FROM badge_order_flow WHERE workorder_id=?",String.class,id);
        // Shared workshops do not identify material groups or assignees. Their scoped APIs check each lot.
        if(templates.contains("explicit-v1")) return !business && has("badge:progress:board");
        if(has("mes:coloring:work") && jdbc.queryForObject("SELECT COUNT(*) FROM mes_coloring_batch WHERE workorder_id=?",Integer.class,id)>0) return true;
        return !templates.isEmpty() && (has("badge:progress:board") || flow.assigned(id,SecurityUtils.getUserId()));
    }
    public List<String> allowed() {
        List<String> result=new ArrayList<>();
        for(String permission:Arrays.asList("mes:pro:workorder:edit","mes:order:edit:production","mes:order:finance:read",
                "mes:order:finance:edit","mes:order:print","mes:order:artwork:read","mes:order:artwork:upload",
                "mes:order:artwork:download","mes:order:artwork:remove")) if(has(permission)) result.add(permission);
        return result;
    }
}
