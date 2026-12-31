package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;

/** Explicit input/output allowlist. SQL identifiers never come from a request. */
public final class OrderFields {
    public static final Map<String, String> SHEET = new LinkedHashMap<>();
    public static final Map<String, String> INFO = new LinkedHashMap<>();
    public static final Map<String, String> FINANCE = new LinkedHashMap<>();
    private static final Map<String, Integer> LENGTH = new HashMap<>();
    static {
        field(SHEET,"designNo","design_no",128); field(SHEET,"productName","product_name",255);
        field(SHEET,"businessOrderType","business_order_type",32); field(SHEET,"clientCode","client_code",64);
        field(SHEET,"clientName","client_name",255); field(SHEET,"orderDate","order_date",10);
        field(SHEET,"requestDate","request_date",10); field(SHEET,"deliveryNote","delivery_note",128);
        field(SHEET,"quantity","quantity",0);
        for(String name:Arrays.asList("packaging","process","polishing","plating","accessory","back"))
            field(SHEET,name+"Requirements",name+"_requirements",500);
        field(SHEET,"sizeDescription","size_description",255); field(SHEET,"materialDescription","material_description",255);
        field(SHEET,"thicknessDescription","thickness_description",255);
        field(SHEET,"productionInstructions","production_instructions",10000);
        field(INFO,"purchaseOrderNo","purchase_order_no",128);
        field(INFO,"remark","remark",500);
        field(FINANCE,"unitPrice","unit_price",0); field(FINANCE,"moldFee","mold_fee",0);
        field(FINANCE,"sampleAmount","sample_amount",0); field(FINANCE,"freight","freight",0);
        field(FINANCE,"amount","amount",0); field(FINANCE,"amountWithSampleFreight","amount_with_sample_freight",0);
        field(FINANCE,"paidAmount","paid_amount",0); field(FINANCE,"paymentReference","payment_reference",512);
        field(FINANCE,"currencyCode","currency_code",3); field(FINANCE,"financeNote","finance_note",2000);
    }
    private static void field(Map<String,String> map,String name,String column,int length) { map.put(name,column); LENGTH.put(name,length); }
    private OrderFields() {}
    public static Map<String,Object> object(Object value) {
        if(value==null) return new LinkedHashMap<>();
        if(!(value instanceof Map)) throw bad("应提供字段对象");
        Map<String,Object> result=new LinkedHashMap<>();
        for(Map.Entry<?,?> e:((Map<?,?>)value).entrySet()) {
            if(!(e.getKey() instanceof String)) throw bad("字段名无效");
            result.put((String)e.getKey(),e.getValue());
        }
        return result;
    }
    public static void keys(Map<String,Object> input,String... allowed) {
        Set<String> names=new HashSet<>(Arrays.asList(allowed));
        for(String key:input.keySet()) if(!names.contains(key)) throw bad("不允许的字段："+key);
    }
    public static Map<String,Object> validate(Object raw,Map<String,String> fields) {
        Map<String,Object> input=object(raw), result=new TreeMap<>();
        for(Map.Entry<String,Object> e:input.entrySet()) {
            String key=e.getKey(); Object v=e.getValue();
            if(!fields.containsKey(key)) throw bad("不允许的字段："+key);
            if(v==null || "".equals(v)) { result.put(key,null); continue; }
            if(!(v instanceof String) && !(v instanceof Number)) throw bad(key+" 格式无效");
            String text=v.toString();
            if(LENGTH.get(key)==0) {
                try {
                    if(!text.matches("[0-9]+(\\.[0-9]+)?")) throw new IllegalArgumentException();
                    BigDecimal n=new BigDecimal(text);
                    int scale="unitPrice".equals(key)?4:2, precision="quantity".equals(key)?14:18;
                    if(n.scale()>scale || n.precision()-n.scale()>precision-scale) throw new IllegalArgumentException();
                    result.put(key,n.stripTrailingZeros().toPlainString());
                } catch(Exception ex) { throw bad(key+" 必须是非负十进制数，且小数位及金额不超出允许范围"); }
            } else if("orderDate".equals(key)||"requestDate".equals(key)) {
                try { if(!text.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException();
                    LocalDate date=LocalDate.parse(text); if(date.getYear()<1000) throw new IllegalArgumentException(); }
                catch(Exception ex) { throw bad(key+" 必须是有效的 YYYY-MM-DD 日期"); }
                result.put(key,text);
            } else {
                if(text.codePointCount(0,text.length())>LENGTH.get(key) || text.indexOf('\0')>=0) throw bad(key+" 超出长度或包含无效字符");
                if("currencyCode".equals(key) && !text.matches("[A-Z]{3}")) throw bad("币种请填写三位大写代码；未确定可留空");
                if("productName".equals(key) && text.trim().isEmpty()) throw bad("产品名称不能为空白");
                result.put(key,text);
            }
        }
        // Keep the existing NOT NULL product_name column and technical product relationship intact.
        if(result.containsKey("productName") && result.get("productName")==null) throw bad("产品名称不能清空");
        return result;
    }
    public static long version(Object value) {
        try { if(value==null || !value.toString().matches("[0-9]+")) throw new IllegalArgumentException(); return Long.parseLong(value.toString()); }
        catch(Exception e) { throw bad("必须提供有效版本"); }
    }
    public static String hash(Object value) {
        try { return sha(new ObjectMapper().writeValueAsBytes(canonical(value))); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    private static Object canonical(Object value) {
        if(value instanceof Map) { Map<String,Object> sorted=new TreeMap<>(); ((Map<?,?>)value).forEach((k,v)->sorted.put(k.toString(),canonical(v))); return sorted; }
        return value;
    }
    public static String sha(byte[] bytes) {
        try { StringBuilder s=new StringBuilder(); for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes)) s.append(String.format("%02x",b&255)); return s.toString(); }
        catch(Exception e) { throw new IllegalStateException(e); }
    }
    public static String json(Object value) {
        try { return new ObjectMapper().writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException(e); }
    }
    public static ServiceException bad(String message) { return new ServiceException(message,400); }
}
