package com.forgeflow.mes.order;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class OrderDictService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern CONTROL = Pattern.compile("[\\u0000-\\u001f\\u007f]");
    private static final Set<String> SOURCES = new HashSet<String>(Arrays.asList("开单参数", "培训资料", "历史订单", "手工"));
    private static final String CUSTOMER = "customer";
    private static final String RETIRED_CUSTOMER_CATEGORIES = "('customer_no','customer_name')";
    private final JdbcTemplate jdbc;

    public OrderDictService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> options() {
        List<Map<String, Object>> categoryRows = jdbc.queryForList(
                "SELECT category_code,category_name,target_field,field_label,sort_order FROM mes_order_dict_category WHERE enabled=1 AND target_field IS NOT NULL ORDER BY sort_order,id");
        List<Map<String, Object>> itemRows = jdbc.queryForList(
                "SELECT id,category_code,zh_name,en_name,customer_number,aliases,group_name,sort_order,source FROM mes_order_dict_item WHERE enabled=1 ORDER BY sort_order,id");
        Map<String, Map<String, Object>> grouped = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> row : categoryRows) {
            Map<String, Object> category = new LinkedHashMap<String, Object>();
            String code = str(row.get("category_code"));
            category.put("code", code);
            category.put("name", str(row.get("category_name")));
            category.put("targetField", nullableStr(row.get("target_field")));
            category.put("fieldLabel", nullableStr(row.get("field_label")));
            category.put("sortOrder", intVal(row.get("sort_order")));
            category.put("items", new ArrayList<Map<String, Object>>());
            grouped.put(code, category);
        }
        for (Map<String, Object> row : itemRows) {
            Map<String, Object> category = grouped.get(str(row.get("category_code")));
            if (category == null) continue;
            List<Map<String, Object>> items = castList(category.get("items"));
            items.add(itemMap(row, false));
        }
        List<Map<String, Object>> categories = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> category : grouped.values()) {
            if (!castList(category.get("items")).isEmpty()) categories.add(category);
        }
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("version", version());
        out.put("categories", categories);
        return out;
    }

    public List<Map<String, Object>> categories() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.category_code,c.category_name,c.target_field,c.field_label,c.sort_order,c.enabled,c.remark,"
                        + "(SELECT COUNT(*) FROM mes_order_dict_item i WHERE i.category_code=c.category_code) AS total_count,"
                        + "(SELECT COUNT(*) FROM mes_order_dict_item i WHERE i.category_code=c.category_code AND i.enabled=1) AS enabled_count "
                        + "FROM mes_order_dict_category c WHERE c.category_code NOT IN " + RETIRED_CUSTOMER_CATEGORIES + " ORDER BY c.sort_order,c.id");
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("code", str(row.get("category_code")));
            m.put("name", str(row.get("category_name")));
            m.put("targetField", nullableStr(row.get("target_field")));
            m.put("fieldLabel", nullableStr(row.get("field_label")));
            m.put("sortOrder", intVal(row.get("sort_order")));
            m.put("enabled", intVal(row.get("enabled")) == 1);
            m.put("remark", str(row.get("remark")));
            m.put("totalCount", intVal(row.get("total_count")));
            m.put("enabledCount", intVal(row.get("enabled_count")));
            out.add(m);
        }
        return out;
    }

    public Map<String, Object> items(Map<String, String> query) {
        String categoryCode = trim(query == null ? null : query.get("categoryCode"));
        String keyword = trim(query == null ? null : query.get("keyword"));
        String status = trim(query == null ? null : query.get("status"));
        String group = trim(query == null ? null : query.get("group"));
        int pageNum = Math.max(1, intParse(query == null ? null : query.get("pageNum"), 1));
        int pageSize = intParse(query == null ? null : query.get("pageSize"), 25);
        if (pageSize < 1) pageSize = 25;
        if (pageSize > 200) pageSize = 200;

        StringBuilder where = new StringBuilder(" WHERE c.category_code NOT IN " + RETIRED_CUSTOMER_CATEGORIES);
        List<Object> args = new ArrayList<Object>();
        if (!categoryCode.isEmpty()) {
            where.append(" AND i.category_code=?");
            args.add(categoryCode);
        }
        if (!keyword.isEmpty()) {
            String like = "%" + keyword + "%";
            where.append(" AND (i.zh_name LIKE ? OR i.en_name LIKE ? OR i.aliases LIKE ? OR i.customer_number LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (!group.isEmpty()) {
            where.append(" AND i.group_name=?");
            args.add(group);
        }
        if ("enabled".equals(status) || "1".equals(status) || "true".equalsIgnoreCase(status)) {
            where.append(" AND i.enabled=1");
        } else if ("disabled".equals(status) || "0".equals(status) || "false".equalsIgnoreCase(status)) {
            where.append(" AND i.enabled=0");
        }
        String from = " FROM mes_order_dict_item i JOIN mes_order_dict_category c ON c.category_code=i.category_code";
        Integer total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<Object>(args);
        pageArgs.add(pageSize);
        pageArgs.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT i.id,i.category_code,i.zh_name,i.en_name,i.customer_number,i.aliases,i.group_name,i.sort_order,i.enabled,i.source,i.remark,i.update_by,i.update_time,c.category_name"
                        + from + where + " ORDER BY c.sort_order,i.category_code,i.sort_order,i.id LIMIT ? OFFSET ?",
                pageArgs.toArray());
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> row : rows) list.add(itemMap(row, true));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("rows", list);
        out.put("total", total == null ? 0 : total.intValue());
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        return out;
    }

    @Transactional
    public Map<String, Object> create(Map<String, Object> body) {
        Map<String, Object> data = normalize(body == null ? new LinkedHashMap<String, Object>() : body);
        String code = str(data.get("categoryCode"));
        String zh = str(data.get("zhName"));
        requireCategory(code);
        ensureUnique(code, zh, null);
        String operator = SecurityUtils.getUsername();
        try {
            jdbc.update("INSERT INTO mes_order_dict_item(category_code,zh_name,en_name,customer_number,aliases,group_name,sort_order,enabled,source,remark,create_by,update_by)"
                            + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                    code, zh, str(data.get("enName")), data.get("customerNumber"), writeAliases(stringList(data.get("aliases"))),
                    str(data.get("groupName")), intVal(data.get("sortOrder")),
                    Boolean.TRUE.equals(data.get("enabled")) ? 1 : 0, str(data.get("source")),
                    str(data.get("remark")), operator, operator);
        } catch (DuplicateKeyException e) {
            throw duplicateItemException(e, zh);
        }
        Long id = jdbc.queryForObject("SELECT id FROM mes_order_dict_item WHERE category_code=? AND zh_name=?", Long.class, code, zh);
        Map<String, Object> after = itemById(id);
        writeLog(id, code, "CREATE", null, after, "");
        return after;
    }

    @Transactional
    public Map<String, Object> update(Long id, Map<String, Object> body) {
        Map<String, Object> before = itemById(id);
        if (before == null) throw new ServiceException("词条不存在或已被删除", 404);
        Map<String, Object> merged = new LinkedHashMap<String, Object>(before);
        if (body != null) {
            for (String key : new String[]{"categoryCode", "zhName", "enName", "customerNumber", "aliases", "groupName", "sortOrder", "enabled", "source", "remark"}) {
                if (body.containsKey(key)) merged.put(key, body.get(key));
            }
        }
        Map<String, Object> data = normalize(merged);
        String code = str(data.get("categoryCode"));
        String zh = str(data.get("zhName"));
        requireCategory(code);
        ensureUnique(code, zh, id);
        String operator = SecurityUtils.getUsername();
        try {
            int changed = jdbc.update("UPDATE mes_order_dict_item SET category_code=?,zh_name=?,en_name=?,customer_number=?,aliases=?,group_name=?,sort_order=?,enabled=?,source=?,remark=?,update_by=?,update_time=NOW() WHERE id=?",
                    code, zh, str(data.get("enName")), data.get("customerNumber"), writeAliases(stringList(data.get("aliases"))),
                    str(data.get("groupName")), intVal(data.get("sortOrder")),
                    Boolean.TRUE.equals(data.get("enabled")) ? 1 : 0, str(data.get("source")),
                    str(data.get("remark")), operator, id);
            if (changed != 1) throw new ServiceException("词条不存在或已被删除", 404);
        } catch (DuplicateKeyException e) {
            throw duplicateItemException(e, zh);
        }
        Map<String, Object> after = itemById(id);
        writeLog(id, code, "UPDATE", before, after, "");
        return after;
    }

    @Transactional
    public Map<String, Object> updateStatus(Long id, Map<String, Object> body) {
        Map<String, Object> before = itemById(id);
        if (before == null) throw new ServiceException("词条不存在或已被删除", 404);
        requireCategory(str(before.get("categoryCode")));
        if (body == null || !body.containsKey("enabled")) throw new ServiceException("缺少启用状态");
        boolean enabled = boolVal(body.get("enabled"), true);
        String operator = SecurityUtils.getUsername();
        int changed = jdbc.update("UPDATE mes_order_dict_item SET enabled=?,update_by=?,update_time=NOW() WHERE id=?",
                enabled ? 1 : 0, operator, id);
        if (changed != 1) throw new ServiceException("词条不存在或已被删除", 404);
        Map<String, Object> after = itemById(id);
        String remark = body.containsKey("remark") ? trim(body.get("remark")) : "";
        writeLog(id, str(after.get("categoryCode")), enabled ? "ENABLE" : "DISABLE", before, after, remark);
        return after;
    }

    @Transactional
    public Map<String, Object> merge(Long id, Map<String, Object> body) {
        Long targetId = longVal(body == null ? null : body.get("targetId"));
        if (targetId == null) throw new ServiceException("请选择要合并到的目标词条");
        if (targetId.equals(id)) throw new ServiceException("不能合并到词条自身");
        jdbc.queryForList("SELECT id FROM mes_order_dict_item WHERE id IN (?,?) ORDER BY id FOR UPDATE", id, targetId);
        Map<String, Object> source = itemById(id);
        if (source == null) throw new ServiceException("词条不存在或已被删除", 404);
        Map<String, Object> target = itemById(targetId);
        if (target == null) throw new ServiceException("目标词条不存在", 404);
        String code = str(source.get("categoryCode"));
        requireCategory(code);
        if (!code.equals(str(target.get("categoryCode")))) throw new ServiceException("只能合并同一分类下的词条");
        if (!Boolean.TRUE.equals(target.get("enabled"))) throw new ServiceException("目标词条已停用，请选择启用中的词条");

        Set<String> aliasSet = new LinkedHashSet<String>();
        addAliases(aliasSet, target.get("aliases"));
        addAlias(aliasSet, str(source.get("zhName")), str(target.get("zhName")));
        addAliases(aliasSet, source.get("aliases"));
        String sourceNumber = trim(source.get("customerNumber"));
        String targetNumber = trim(target.get("customerNumber"));
        boolean transferNumber = CUSTOMER.equals(code) && targetNumber.isEmpty() && !sourceNumber.isEmpty();
        if (CUSTOMER.equals(code) && !sourceNumber.equals(targetNumber)) {
            addAlias(aliasSet, sourceNumber, str(target.get("zhName")));
        }
        List<String> aliases = new ArrayList<String>(aliasSet);
        String aliasesJson = writeAliases(aliases);
        if (aliasesJson.length() > 1024) throw new ServiceException("目标词条别名总长度将超过 1024 字符，请先精简后再合并");

        String operator = SecurityUtils.getUsername();
        String sourceRemark = appendRemark(str(source.get("remark")), "已合并至 " + str(target.get("zhName")));
        if (transferNumber) {
            jdbc.update("UPDATE mes_order_dict_item SET customer_number=NULL,enabled=0,remark=?,update_by=?,update_time=NOW() WHERE id=?",
                    sourceRemark, operator, id);
            jdbc.update("UPDATE mes_order_dict_item SET customer_number=?,aliases=?,update_by=?,update_time=NOW() WHERE id=?",
                    sourceNumber, aliasesJson, operator, targetId);
        } else {
            jdbc.update("UPDATE mes_order_dict_item SET aliases=?,update_by=?,update_time=NOW() WHERE id=?",
                    aliasesJson, operator, targetId);
            jdbc.update("UPDATE mes_order_dict_item SET enabled=0,remark=?,update_by=?,update_time=NOW() WHERE id=?",
                    sourceRemark, operator, id);
        }

        Map<String, Object> sourceAfter = itemById(id);
        Map<String, Object> targetAfter = itemById(targetId);
        String note = body != null && body.containsKey("remark") ? trim(body.get("remark")) : "";
        writeLog(id, code, "MERGE", source, sourceAfter, note.isEmpty() ? ("合并至 " + str(target.get("zhName"))) : note);
        writeLog(targetId, code, "MERGE", target, targetAfter, "合并来源 " + str(source.get("zhName")));
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("source", sourceAfter);
        out.put("target", targetAfter);
        return out;
    }

    private Map<String, Object> normalize(Map<String, Object> raw) {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        String code = trim(raw.get("categoryCode"));
        if (code.isEmpty()) throw new ServiceException("请选择分类");
        data.put("categoryCode", code);
        String zh = trim(raw.get("zhName"));
        if (zh.isEmpty()) throw new ServiceException("请填写中文主词");
        if (zh.length() > 64) throw new ServiceException("中文主词不能超过 64 个字");
        if (CONTROL.matcher(zh).find()) throw new ServiceException("中文主词不能包含换行或控制字符");
        data.put("zhName", zh);
        String en = trim(raw.get("enName"));
        if (en.length() > 255) throw new ServiceException("英文名称不能超过 255 个字符");
        if (CONTROL.matcher(en).find()) throw new ServiceException("英文名称不能包含换行或控制字符");
        data.put("enName", en);
        String customerNumber = CUSTOMER.equals(code) ? trim(raw.get("customerNumber")) : "";
        if (customerNumber.length() > 64 || CONTROL.matcher(customerNumber).find()) {
            throw new ServiceException("客户编号不能超过 64 个字符或包含控制字符");
        }
        data.put("customerNumber", customerNumber.isEmpty() ? null : customerNumber);
        data.put("aliases", normalizeAliases(raw.get("aliases"), zh));
        String group = trim(raw.get("groupName"));
        if (group.length() > 64) throw new ServiceException("分组不能超过 64 个字");
        if (CONTROL.matcher(group).find()) throw new ServiceException("分组不能包含换行或控制字符");
        data.put("groupName", group);
        int sortOrder = raw.get("sortOrder") == null || trim(raw.get("sortOrder")).isEmpty() ? 100 : intParse(trim(raw.get("sortOrder")), -1);
        if (sortOrder < 0 || sortOrder > 9999) throw new ServiceException("排序需为 0–9999 的整数");
        data.put("sortOrder", sortOrder);
        data.put("enabled", boolVal(raw.get("enabled"), true));
        String source = trim(raw.get("source"));
        if (source.isEmpty()) source = "手工";
        if (!SOURCES.contains(source)) throw new ServiceException("来源只能为：开单参数、培训资料、历史订单、手工");
        data.put("source", source);
        String remark = trim(raw.get("remark"));
        if (remark.length() > 500) throw new ServiceException("备注不能超过 500 个字");
        if (CONTROL.matcher(remark).find()) throw new ServiceException("备注不能包含换行或控制字符");
        data.put("remark", remark);
        return data;
    }

    private List<String> normalizeAliases(Object value, String zh) {
        Set<String> set = new LinkedHashSet<String>();
        List<String> raw = new ArrayList<String>();
        if (value instanceof Collection) {
            for (Object o : (Collection<?>) value) if (o != null) raw.add(String.valueOf(o));
        } else if (value instanceof String) {
            String text = ((String) value).trim();
            if (text.startsWith("[")) {
                for (String a : parseAliases(text)) raw.add(a);
            } else if (!text.isEmpty()) {
                for (String part : text.split("[、,，]")) raw.add(part);
            }
        }
        for (String part : raw) {
            String alias = trim(part);
            if (alias.isEmpty()) continue;
            if (alias.length() > 64) throw new ServiceException("别名不能超过 64 个字");
            if (CONTROL.matcher(alias).find()) throw new ServiceException("别名不能包含换行或控制字符");
            if (alias.equals(zh)) continue;
            set.add(alias);
        }
        List<String> out = new ArrayList<String>(set);
        if (writeAliases(out).length() > 1024) throw new ServiceException("别名总长度不能超过 1024 字符");
        return out;
    }

    private void requireCategory(String code) {
        if ("customer_no".equals(code) || "customer_name".equals(code)) throw new ServiceException("客户分类已合并，请使用客户分类");
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM mes_order_dict_category WHERE category_code=?", Integer.class, code);
        if (count == null || count.intValue() == 0) throw new ServiceException("分类不存在：" + code);
    }

    private ServiceException duplicateItemException(DuplicateKeyException e, String zh) {
        if (e.getMessage() != null && e.getMessage().contains("uk_order_dict_item_customer_number")) {
            return new ServiceException("该客户编号已被其他客户使用，请核对或合并词条", 409);
        }
        return new ServiceException("同分类下已存在词条「" + zh + "」，请改为合并或修改名称", 409);
    }

    private void ensureUnique(String code, String zh, Long excludeId) {
        Integer count;
        if (excludeId == null) {
            count = jdbc.queryForObject("SELECT COUNT(*) FROM mes_order_dict_item WHERE category_code=? AND zh_name=?", Integer.class, code, zh);
        } else {
            count = jdbc.queryForObject("SELECT COUNT(*) FROM mes_order_dict_item WHERE category_code=? AND zh_name=? AND id<>?", Integer.class, code, zh, excludeId);
        }
        if (count != null && count.intValue() > 0) {
            throw new ServiceException("同分类下已存在词条「" + zh + "」，请改为合并或修改中文名", 409);
        }
    }

    private Map<String, Object> itemById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT i.id,i.category_code,i.zh_name,i.en_name,i.customer_number,i.aliases,i.group_name,i.sort_order,i.enabled,i.source,i.remark,i.update_by,i.update_time,c.category_name"
                        + " FROM mes_order_dict_item i JOIN mes_order_dict_category c ON c.category_code=i.category_code WHERE i.id=?", id);
        if (rows.isEmpty()) return null;
        return itemMap(rows.get(0), true);
    }

    private Map<String, Object> itemMap(Map<String, Object> row, boolean detail) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", longVal(row.get("id")));
        m.put("categoryCode", str(row.get("category_code")));
        if (row.containsKey("category_name")) m.put("categoryName", str(row.get("category_name")));
        m.put("zhName", str(row.get("zh_name")));
        m.put("enName", str(row.get("en_name")));
        m.put("customerNumber", str(row.get("customer_number")));
        m.put("aliases", parseAliases(str(row.get("aliases"))));
        m.put("groupName", str(row.get("group_name")));
        m.put("sortOrder", intVal(row.get("sort_order")));
        if (detail && row.containsKey("enabled")) m.put("enabled", intVal(row.get("enabled")) == 1);
        if (row.containsKey("source")) m.put("source", str(row.get("source")));
        if (detail && row.containsKey("remark")) m.put("remark", str(row.get("remark")));
        if (detail && row.containsKey("update_by")) m.put("updateBy", str(row.get("update_by")));
        if (detail && row.containsKey("update_time")) {
            Object time = row.get("update_time");
            m.put("updateTime", time == null ? "" : String.valueOf(time));
        }
        return m;
    }

    private void writeLog(Long itemId, String categoryCode, String action, Map<String, Object> before,
                          Map<String, Object> after, String remark) {
        jdbc.update("INSERT INTO mes_order_dict_log(item_id,category_code,action,operator_id,operator_name,before_json,after_json,remark) VALUES(?,?,?,?,?,?,?,?)",
                itemId, categoryCode == null ? "" : categoryCode, action, SecurityUtils.getUserId(), SecurityUtils.getUsername(),
                before == null ? null : json(before), after == null ? null : json(after), remark == null ? "" : remark);
    }

    private String version() {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT COALESCE(UNIX_TIMESTAMP(MAX(update_time)),0) AS v, COUNT(*) AS c FROM mes_order_dict_item");
        return str(row.get("v")) + "-" + str(row.get("c"));
    }

    /** Orders store the text used at intake, including names retained by a customer merge. */
    static Set<String> customerKeys(JdbcTemplate jdbc, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT i.zh_name,i.en_name,IF(owner.id IS NULL,i.customer_number,NULL) AS customer_number,i.aliases"
            + " FROM mes_order_dict_item i"
            + " JOIN mes_order_dict_category c ON c.category_code=i.category_code"
            + " LEFT JOIN mes_order_dict_item owner ON owner.category_code=i.category_code AND owner.enabled=1"
            + " AND owner.zh_name=i.customer_number AND owner.id<>i.id"
            + " WHERE i.id=? AND i.category_code=? AND i.enabled=1 AND c.enabled=1", id, CUSTOMER);
        if (rows.isEmpty()) throw OrderFields.bad("客户词条已不可用，请重新选择客户");
        Map<String, Object> customer = rows.get(0);
        Set<String> keys = new LinkedHashSet<>();
        keys.add(trim(customer.get("zh_name")));
        keys.add(trim(customer.get("customer_number")));
        keys.remove("");
        if (keys.isEmpty()) throw OrderFields.bad("客户词条缺少名称和编号");
        // The intake name wins over a number. English names and aliases (including merged
        // customers) can identify old orders only if no other enabled customer uses them.
        Set<String> former = new LinkedHashSet<>();
        addAlias(former, trim(customer.get("en_name")), "");
        addAliases(former, parseAliases(str(customer.get("aliases"))));
        former.removeAll(keys);
        if (!former.isEmpty()) {
            keys.addAll(jdbc.queryForList(
                "SELECT k.term FROM JSON_TABLE(?, '$[*]' COLUMNS(term VARCHAR(255) PATH '$')) k"
                + " WHERE NOT EXISTS (SELECT 1 FROM mes_order_dict_item other"
                + " LEFT JOIN JSON_TABLE(IF(JSON_VALID(other.aliases),other.aliases,'[]'),"
                + " '$[*]' COLUMNS(alias_name VARCHAR(255) PATH '$')) a ON TRUE"
                + " WHERE other.category_code=? AND other.enabled=1 AND other.id<>?"
                + " AND k.term IN (other.zh_name,other.customer_number,other.en_name,TRIM(a.alias_name)))",
                String.class, writeAliases(new ArrayList<>(former)), CUSTOMER, id));
        }
        return keys;
    }

    private static List<String> parseAliases(String value) {
        if (value == null || value.trim().isEmpty()) return new ArrayList<String>();
        try {
            List<String> list = JSON.readValue(value, new TypeReference<List<String>>() { });
            return list == null ? new ArrayList<String>() : new ArrayList<String>(list);
        } catch (Exception e) {
            return new ArrayList<String>();
        }
    }

    private static String writeAliases(List<String> aliases) {
        try {
            return JSON.writeValueAsString(aliases == null ? new ArrayList<String>() : aliases);
        } catch (Exception e) {
            return "[]";
        }
    }

    private String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static void addAliases(Set<String> set, Object aliases) {
        if (aliases instanceof Collection) {
            for (Object o : (Collection<?>) aliases) addAlias(set, o == null ? "" : trim(o), "");
        }
    }

    private static void addAlias(Set<String> set, String alias, String targetZh) {
        String value = trim(alias);
        if (value.isEmpty() || value.equals(targetZh)) return;
        set.add(value);
    }

    private static String appendRemark(String remark, String addition) {
        String base = trim(remark);
        if (base.contains(addition)) return base;
        String out = base.isEmpty() ? addition : base + "；" + addition;
        return out.length() > 500 ? out.substring(0, 500) : out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castList(Object value) {
        return value instanceof List ? (List<Map<String, Object>>) value : new ArrayList<Map<String, Object>>();
    }

    private static List<String> stringList(Object value) {
        List<String> out = new ArrayList<String>();
        if (value instanceof Collection) {
            for (Object o : (Collection<?>) value) if (o != null) out.add(String.valueOf(o));
        }
        return out;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String nullableStr(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String trim(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static int intVal(Object value) {
        if (value instanceof Boolean) return ((Boolean) value).booleanValue() ? 1 : 0;
        if (value instanceof Number) return ((Number) value).intValue();
        return intParse(value == null ? "" : String.valueOf(value), 0);
    }

    private static int intParse(String value, int fallback) {
        if (value == null || value.trim().isEmpty()) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Long longVal(Object value) {
        if (value == null) return null;
        if (value instanceof Number) return ((Number) value).longValue();
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean boolVal(Object value, boolean fallback) {
        if (value == null) return fallback;
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() != 0;
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text) || "1".equals(text) || "Y".equalsIgnoreCase(text)) return true;
        if ("false".equalsIgnoreCase(text) || "0".equals(text) || "N".equalsIgnoreCase(text)) return false;
        return fallback;
    }
}
