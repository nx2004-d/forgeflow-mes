package com.forgeflow.mes.staff;

import com.forgeflow.mes.JdbcJson;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

final class StaffInput {
    private static final ObjectMapper JSON = new ObjectMapper();
    static ServiceException bad(String message) { return new ServiceException(message,400); }
    static ServiceException conflict(String message) { return new ServiceException(message,409); }
    static ServiceException missing(String message) { return new ServiceException(message,404); }
    private StaffInput() { }

    static void keys(Map<String,Object> request,String... allowed) {
        if (request==null || !Arrays.asList(allowed).containsAll(request.keySet()))
            throw bad("存在不支持的字段");
    }
    static String text(Object value,String label,int max,boolean required) {
        if (value==null) {
            if (!required) return null;
            throw bad(label+"不能为空");
        }
        if (!(value instanceof String)) throw bad(label+"格式错误");
        String result=((String)value).trim();
        if (result.isEmpty()&&!required) return null;
        if (result.isEmpty()||result.length()>max||result.matches("(?s).*[<>\\p{Cntrl}].*"))
            throw bad(label+"格式或长度错误");
        return result;
    }
    static String accountName(Object value) {
        String name=text(value,"登录账号",30,true);
        if(!name.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{1,29}"))
            throw bad("登录账号须为2至30位字母、数字或常用连接符");
        return name;
    }
    static String password(Object value) {
        if(!(value instanceof String)||((String)value).length()<10||((String)value).length()>20
            ||((String)value).trim().isEmpty()) throw bad("密码长度须为10至20位");
        return (String)value;
    }
    static String code(Object value,boolean required) {
        String code=text(value,"部门编码",32,required);
        if (code!=null&&(!code.matches("[A-Z][A-Z0-9_]{1,31}")||"UNCLASSIFIED".equals(code)))
            throw bad("部门编码须为大写字母、数字或下划线");
        return code;
    }
    static Long id(Object value,String label,boolean required) {
        if (value==null||"".equals(value)) {
            if (!required) return null;
            throw bad(label+"不能为空");
        }
        if (!(value instanceof Number)&&!(value instanceof String)) throw bad(label+"格式错误");
        String raw=value.toString();
        if (!raw.matches("[1-9][0-9]{0,18}")) throw bad(label+"格式错误");
        try { return Long.valueOf(raw); }
        catch (NumberFormatException e) { throw bad(label+"格式错误"); }
    }
    static List<Long> ids(Object value,String label) {
        if (!(value instanceof List)||((List<?>)value).size()>200) throw bad(label+"格式错误或数量过多");
        Set<Long> result=new LinkedHashSet<>();
        for (Object item:(List<?>)value) {
            if (!result.add(id(item,label,true))) throw bad(label+"重复");
        }
        return new ArrayList<>(result);
    }
    static List<String> codes(Object value) {
        if (!(value instanceof List)||((List<?>)value).size()>200) throw bad("关联工序格式错误或数量过多");
        Set<String> result=new LinkedHashSet<>();
        for (Object item:(List<?>)value) {
            String code=text(item,"工序编码",64,true);
            if (!result.add(code)) throw bad("关联工序重复");
        }
        return new ArrayList<>(result);
    }
    static boolean bool(Object value,String label) {
        if (!(value instanceof Boolean)) throw bad(label+"格式错误");
        return (Boolean)value;
    }
    static int sort(Object value) {
        if (!(value instanceof Number)||!value.toString().matches("[0-9]{1,5}")) throw bad("排序格式错误");
        return Integer.parseInt(value.toString());
    }
    static String json(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch(Exception e) { throw new IllegalStateException("员工管理数据序列化失败",e); }
    }
    static List<Long> jsonIds(Object value) {
        if (value==null) return Collections.emptyList();
        try { return JSON.readValue(JdbcJson.text(value),new TypeReference<List<Long>>(){}); }
        catch(Exception e) { throw conflict("岗位授权配置无法读取，请联系管理员"); }
    }
    static List<String> jsonCodes(Object value) {
        if (value==null) return Collections.emptyList();
        try { return JSON.readValue(JdbcJson.text(value),new TypeReference<List<String>>(){}); }
        catch(Exception e) { throw conflict("部门工序配置无法读取，请联系管理员"); }
    }
    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) result.put(pairs[i].toString(),pairs[i+1]);
        return result;
    }
    static Long number(Object value) { return value==null?null:((Number)value).longValue(); }
    static boolean enabled(Object value) {
        return Boolean.TRUE.equals(value) || value instanceof Number && ((Number)value).intValue()==1;
    }
    static boolean same(List<Long> a,List<Long> b) {return new HashSet<>(a).equals(new HashSet<>(b));}
    static String digest(Object... fields) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(json(fields).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder(64);
            for(byte b:bytes) hex.append(String.format("%02x",b&255));
            return hex.toString();
        } catch(Exception e){throw new IllegalStateException(e);}
    }
}
