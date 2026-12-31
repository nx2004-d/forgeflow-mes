package com.forgeflow.mes.order.routing;

import com.forgeflow.mes.JdbcJson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.OrderAccess;
import com.forgeflow.mes.order.OrderFields;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.forgeflow.mes.order.OrderFields.*;

@Service
public class RoutePlanService {
    static final String MANAGE="mes:route:manage", REVIEW="badge:flow:rework:approve";
    static final String CREATE="mes:pro:workorder:add", ANY="badge:progress:report:any";
    static final String EXTRA="FORGEFLOW-EXTRA", ALLOY="FORGEFLOW-N025", SAMPLE="FORGEFLOW-N026";
    static final List<String> CRAFTS=Arrays.asList("烤漆","仿珐琅");
    static final List<String> MATERIALS=Arrays.asList("铜","铁","铝","锌合金","压合金");
    static final List<String> PRINT=Arrays.asList("FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017");
    private static final Set<String> RESERVED=new HashSet<>(Arrays.asList("黑白稿","刻模","模具照片","冲压品检","合金胚子品检",
        "电镀前","电镀后","上色过程","上色打样过程","上色打样样品","上色样品品检","印刷","印刷样品","去印刷","印刷回","包装品检","出货"));
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final ObjectMapper json=new ObjectMapper();

    public RoutePlanService(JdbcTemplate jdbc, OrderAccess access) {
        this.jdbc=jdbc;
        this.access=access;
    }

    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) result.put((String)pairs[i],pairs[i+1]);
        return result;
    }
    static ServiceException conflict(String message) { return new ServiceException(message,409); }
    static String text(Object input,int limit,String label,boolean optional) {
        if(input==null && optional) return "";
        if(!(input instanceof String)) throw bad("请填写"+label);
        String value=((String)input).trim();
        if(!optional && value.isEmpty()) throw bad("请填写"+label);
        if(value.length()>limit || value.indexOf(0)>=0) throw bad(label+"最多 "+limit+" 字");
        return value;
    }
    static boolean flag(Object value) {
        if(!(value instanceof Boolean)) throw bad("请核实路线选项");
        return Boolean.TRUE.equals(value);
    }
    static boolean yes(Object value) { return Boolean.TRUE.equals(value)||"1".equals(String.valueOf(value)); }
    static long number(Object value) { return ((Number)value).longValue(); }
    static String customName(Object value) {
        String name=text(value,40,"工序名称",false);
        if(RESERVED.contains(name)) throw bad("不能把必经工序作为临时工序");
        return name;
    }

    public static List<String> codes(String craft,String method,boolean print,boolean reuse) {
        if(!CRAFTS.contains(craft)||!Arrays.asList("压模","合金模").contains(method)) throw bad("请核实路线工艺和制胚方式");
        List<String> result=new ArrayList<>();
        result.add("FORGEFLOW-N001");
        if(!reuse) result.add("FORGEFLOW-N002");
        result.add("压模".equals(method)?"FORGEFLOW-N005":ALLOY);
        List<String> plating=Arrays.asList("FORGEFLOW-N008","FORGEFLOW-N009");
        List<String> coloring=Arrays.asList("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014",SAMPLE);
        boolean paint="烤漆".equals(craft);
        result.addAll(paint?plating:coloring);
        result.addAll(paint?coloring:plating);
        if(print) result.addAll(PRINT);
        result.add("FORGEFLOW-N020");
        result.add("FORGEFLOW-N021");
        return result;
    }

    static boolean insertable(String code) {
        return Arrays.asList("FORGEFLOW-N001","FORGEFLOW-N002","FORGEFLOW-N005",ALLOY,"FORGEFLOW-N009",SAMPLE,"FORGEFLOW-N017",EXTRA).contains(code);
    }

    private List<Map<String,Object>> parseExtras(Object raw) {
        try {
            return json.readValue(JdbcJson.text(raw), new TypeReference<List<Map<String,Object>>>(){});
        } catch(Exception e) { throw conflict("模板附加工序配置异常，请联系路线管理员"); }
    }

    List<Map<String,Object>> departments(boolean lock) {
        return jdbc.queryForList("SELECT workshop_id,workshop_code,workshop_name FROM md_workshop "+
            "WHERE enable_flag='Y' AND COALESCE(attr1,'')<>'RETIRED_FLOW' ORDER BY attr3,workshop_id"+(lock?" FOR SHARE":""));
    }
    static Map<String,Object> station(List<Map<String,Object>> all,String code) {
        Map<String,Object> found=null;
        for(Map<String,Object> row:all) if(code.equals(row.get("workshop_code"))) {
            if(found!=null) throw conflict("部门编号重复，请管理员核对 "+code);
            found=row;
        }
        if(found==null) throw conflict("请管理员先启用工序 "+code);
        return found;
    }
    static Map<String,Object> extra(List<Map<String,Object>> all,Object name,long workshop) {
        if(all.stream().noneMatch(w->number(w.get("workshop_id"))==workshop)) throw conflict("接收部门已停用或不存在，请重新选择");
        return map("workshop_id",workshop,"workshop_code",EXTRA,"workshop_name",customName(name));
    }
    private List<Map<String,Object>> normalize(List<Map<String,Object>> all,List<String> codes,Object raw) {
        if(!(raw instanceof List)||((List<?>)raw).size()>30) throw bad("每份模板最多增加 30 道工序");
        List<Map<String,Object>> extras=new ArrayList<>();
        for(Object obj:(List<?>)raw) {
            Map<String,Object> item=object(obj);
            keys(item,"afterCode","name","workshopId");
            String after=String.valueOf(item.get("afterCode"));
            if(!codes.contains(after)||!insertable(after)) throw bad("附加工序只能放在工作组之间，不能拆开质检或出货");
            long id=version(item.get("workshopId"));
            Map<String,Object> dept=extra(all,item.get("name"),id);
            extras.add(map("afterCode",after,"name",dept.get("workshop_name"),"workshopId",id));
        }
        return extras;
    }

    /** Called after order details have been written, in the same transaction as flow creation. */
    public List<Map<String,Object>> plan(long order,Object spec,boolean confirming) {
        Map<String,Object> source=jdbc.queryForMap("SELECT * FROM mes_route_source_v WHERE workorder_id=?",order);
        if(spec==null && source.get("craft")==null) return null;
        Map<String,Object> s=object(spec);
        keys(s,"craft","material","print","reuse","mouldSerial","templateId","templateVersion","extras");
        String craft=(String)(spec==null?source.get("craft"):s.get("craft"));
        String material=(String)(spec==null?source.get("material"):s.get("material"));
        boolean print=spec==null?yes(source.get("needs_print")):flag(s.get("print"));
        boolean reuse=spec!=null && flag(s.get("reuse"));
        String serial=reuse?text(s.get("mouldSerial"),64,"历史模具流水号",false):null;
        if(!CRAFTS.contains(craft)||!MATERIALS.contains(material)||(spec==null&&source.get("needs_print")==null))
            throw bad("工艺、材料或印刷要求不明确，请开单员手工确认生产路线");
        if(source.get("quantity")==null) throw bad("该路线需要正整数件数，请开单员先核对订单数量");
        if(CRAFTS.contains(source.get("craft"))&&!craft.equals(source.get("craft"))
            ||source.get("material")!=null&&!material.equals(source.get("material")))
            throw bad("生产路线与开单材料或工艺不一致，请核对开单原文");
        String method=material.endsWith("合金")?"合金模":"压模";
        List<Map<String,Object>> templates=jdbc.queryForList("SELECT * FROM mes_route_template WHERE craft=? "+
            "AND method=? AND needs_print=? AND enabled=1 FOR SHARE",craft,method,print);
        if(templates.size()!=1) throw conflict("没有匹配的启用模板，请联系路线管理员核对");
        Map<String,Object> t=templates.get(0);
        if(spec!=null && (version(s.get("templateId"))!=number(t.get("id"))||
            version(s.get("templateVersion"))!=number(t.get("version")))) throw conflict("路线模板已更新，请重新匹配并确认");
        List<String> codes=codes(craft,method,print,reuse);
        List<Map<String,Object>> all=departments(true);
        List<Map<String,Object>> extras=normalize(all,codes,spec==null?parseExtras(t.get("extras")):s.get("extras"));
        List<Map<String,Object>> result=new ArrayList<>();
        for(String code:codes) {
            result.add(station(all,code));
            for(Map<String,Object> e:extras) if(code.equals(e.get("afterCode")))
                result.add(extra(all,e.get("name"),number(e.get("workshopId"))));
        }
        if(confirming) {
            if(jdbc.update("UPDATE mes_order_route SET craft=?,material=?,needs_print=?,reuse_mould=?,mould_serial=?,"+
                    "template_id=?,template_version=? WHERE workorder_id=? AND template_id IS NULL",
                    craft,material,print,reuse,serial,t.get("id"),t.get("version"),order)!=1) throw conflict("该路线已核对");
        } else {
            jdbc.update("INSERT INTO mes_order_route(workorder_id,craft,material,needs_print,reuse_mould,mould_serial,"+
                "template_id,template_version,source) VALUES(?,?,?,?,?,?,?,?,'WEB')",
                order,craft,material,print,reuse,serial,t.get("id"),t.get("version"));
        }
        if("压模".equals(method)) jdbc.update("INSERT INTO mes_stamping_order(workorder_id,iron_quantity,material_group) VALUES(?,?,?)",
            order,source.get("quantity"),"铁".equals(material)?"IRON":"OTHER");
        jdbc.update("UPDATE badge_order_flow SET template_version='multi-v1' WHERE workorder_id=?",order);
        return result;
    }

    public Map<String,Object> config() {
        boolean manage=access.has(MANAGE);
        List<Map<String,Object>> departments=jdbc.queryForList("SELECT workshop_id AS workshopId,workshop_name AS name "+
            "FROM md_workshop WHERE enable_flag='Y' AND COALESCE(attr1,'')<>'RETIRED_FLOW' ORDER BY attr3,workshop_id");
        List<Map<String,Object>> templates=jdbc.queryForList("SELECT id,name,craft,method,needs_print,enabled,version,extras FROM mes_route_template "+
            (manage?"":"WHERE enabled=1 ")+"ORDER BY id");
        for(Map<String,Object> row:templates) {
            row.put("print",yes(row.remove("needs_print")));
            row.put("enabled",yes(row.get("enabled")));
            row.put("extras",parseExtras(row.get("extras")));
        }
        return map("canManage",manage,"canReview",access.has(REVIEW),"canCreate",access.has(CREATE),
            "departments",departments,"templates",templates,"presets",jdbc.queryForList("SELECT name FROM mes_route_preset ORDER BY created_at,name",String.class));
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> configure(Map<String,Object> body,boolean preset) {
        access.permission(MANAGE);
        String action=preset?"PRESET":"TEMPLATE";
        String op=operation(body), hash=hash(body);
        if(replayed(op,null,action,hash)) return map("ok",true);
        try {
            if(preset) {
                keys(body,"operationId","name");
                String name=customName(body.get("name"));
                jdbc.update("INSERT INTO mes_route_preset(name,created_by) VALUES(?,?)",name,SecurityUtils.getUserId());
            } else {
                keys(body,"operationId","id","name","craft","method","print","enabled","version","extras");
                String name=text(body.get("name"),80,"模板名称",false);
                String craft=(String)body.get("craft"), method=(String)body.get("method");
                boolean print=flag(body.get("print")), enabled=flag(body.get("enabled"));
                String extras=json(normalize(departments(true),codes(craft,method,print,false),body.get("extras")));
                if(body.get("id")==null) {
                    jdbc.update("INSERT INTO mes_route_template(name,craft,method,needs_print,enabled,extras,updated_by) VALUES(?,?,?,?,?,?,?)",
                        name,craft,method,print,enabled,extras,SecurityUtils.getUserId());
                } else if(jdbc.update("UPDATE mes_route_template SET name=?,craft=?,method=?,needs_print=?,enabled=?,extras=?,updated_by=?,"+
                        "version=version+1 WHERE id=? AND version=?",name,craft,method,print,enabled,extras,SecurityUtils.getUserId(),
                        version(body.get("id")),version(body.get("version")))!=1) throw conflict("模板已变更，请刷新核对后再保存");
            }
            record(op,null,action,hash,(preset?"新增预设 ":"保存模板 ")+body.get("name"));
        } catch(DuplicateKeyException e) { throw conflict("已有同名预设或启用中的路线模板，请刷新核对"); }
        return map("ok",true);
    }

    static String operation(Map<String,Object> body) {
        return com.forgeflow.mes.badge.service.BadgeOrderFlowService.normalizeOperation((String)body.get("operationId"));
    }
    boolean replayed(String op,Long order,String action,String hash) {
        List<Map<String,Object>> ops=jdbc.queryForList("SELECT * FROM mes_route_operation WHERE operation_id=?",op);
        if(ops.isEmpty()) return false;
        Map<String,Object> saved=ops.get(0);
        if(!Objects.equals(order,saved.get("workorder_id"))||!action.equals(saved.get("action_name"))||
            !hash.equals(saved.get("request_hash"))||!Objects.equals(SecurityUtils.getUserId(),saved.get("actor")))
            throw conflict("操作编号已用于其他请求，请核对原提交记录");
        return true;
    }
    void record(String op,Long order,String action,String hash,String summary) {
        jdbc.update("INSERT INTO mes_route_operation(operation_id,workorder_id,actor,action_name,request_hash,summary) VALUES(?,?,?,?,?,?)",
            op,order,SecurityUtils.getUserId(),action,hash,summary);
    }
}
