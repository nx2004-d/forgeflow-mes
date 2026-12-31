package com.forgeflow.mes.order;

import com.forgeflow.mes.printing.PrintIntent;
import java.util.*;
import java.util.regex.Pattern;
import static com.forgeflow.mes.order.OrderFields.*;

/** One interpretation of the operator's choices, shared by preview, workbook, edit and manual creation. */
public final class ExecutionPlan {
    static final List<String> CRAFTS=Arrays.asList("烤漆","仿珐琅","Die-struck","3D Casting","3D Enamels","Offset Print","UV","UV 3D");
    static final List<String> METAL=Arrays.asList("铁","铜","铝","锌合金","压合金");
    static final List<String> STEPS=Arrays.asList("blank","plating","coloring","print","sample");
    final List<String> issues=new ArrayList<>();
    final Map<String,Object> sheet, info, spec, finance;
    final Long reorder;
    public final Long serial;
    final String source;
    Long conflictingOrder;
    String conflictReason, proposalHash;
    public final List<Map<String,Object>> stations=new ArrayList<>();
    final List<Map<String,Object>> route=new ArrayList<>();

    ExecutionPlan(Map<String,Object> input) {
        sheet=validate(input.get("productionSheet"),SHEET);
        info=validate(input.get("orderInfo"),INFO);
        finance=validate(input.get("finance"),FINANCE);
        spec=object(input.get("execution"));
        keys(spec,"craft","material","blank","plating","coloring","print","sample","sequence","artwork3d",
            "mouldUserId","mouldCount","reuse","salesUserId","platingFactory","printOperator","printMethod",
            "colorNote","printColorNote","sampleQuantity","confirmation","artworkSha256","searchId");
        serial=id(input.get("serialNo"));
        reorder=id(input.get("reorderSourceId"));
        source=String.valueOf(input.getOrDefault("source","WEB"));
        if (!Arrays.asList("WEB","EXCEL").contains(source)) throw bad("开单来源无效");
        for (String k:Arrays.asList("salesUserId","mouldUserId","sampleQuantity","mouldCount")) {
            if (!absent(spec.get(k))) spec.put(k,id(spec.get(k)));
        }
        for (String key:spec.keySet()) {
            Object v=spec.get(key);
            if (absent(v)) continue;
            if (STEPS.contains(key) || "reuse".equals(key) || "artwork3d".equals(key)) {
                if (!(v instanceof Boolean)) throw bad("工序选项须明确选择是或否");
            } else if (!(v instanceof Long)) {
                if (!(v instanceof String) || v.toString().length()>500 || v.toString().contains("\0"))
                    throw bad("开单字段格式或长度无效");
                spec.put(key,v.toString().trim());
            }
        }
        spec.values().removeIf(ExecutionPlan::absent);
        if (spec.containsKey("artworkSha256") && !text("artworkSha256").matches("[a-f0-9]{64}")) throw bad("图稿校验值无效");
        if (spec.containsKey("searchId")) com.forgeflow.mes.badge.service.BadgeOrderFlowService.normalizeOperation(text("searchId"));
        check();
    }

    static boolean absent(Object v) { return v==null || v.toString().trim().isEmpty(); }
    static Long id(Object v) {
        if (absent(v)) return null;
        if (!v.toString().matches("[0-9]{1,18}") || Long.parseLong(v.toString())==0)
            throw bad("流水号、人员编号及件数须为正整数");
        return Long.valueOf(v.toString());
    }
    String text(String key) { return String.valueOf(spec.getOrDefault(key,"")); }
    boolean on(String key) { return Boolean.TRUE.equals(spec.get(key)); }
    String phase() { return on("sample")?"SAMPLE":"BULK"; }
    private static boolean count(Object n) {
        return n!=null && n.toString().matches("[1-9][0-9]{0,9}") && Long.parseLong(n.toString())<=Integer.MAX_VALUE;
    }
    private void check() {
        String craft=text("craft"), material=text("material");
        if (!CRAFTS.contains(craft)) issues.add("请开单员核对工艺");
        if (absent(sheet.get("designNo"))) issues.add("请补图号");
        if (!count(sheet.get("quantity"))) issues.add("请核对订购件数，须为正整数");
        if (!spec.containsKey("salesUserId")) issues.add("请选择本单业务员");
        String[] names={"制胚","电镀","上色","印刷","打样"};
        for (int i=0;i<STEPS.size();i++) if (!spec.containsKey(STEPS.get(i))) issues.add("请明确是否"+names[i]);
        boolean classic="烤漆".equals(craft)||"仿珐琅".equals(craft);
        if (on("blank") && !METAL.contains(material)) issues.add("请明确制胚材料");
        if (!on("blank") && !"无".equals(material) && !METAL.contains(material)) issues.add("请核对材料或明确选择无");
        if (!absent(sheet.get("materialDescription"))) {
            String value=sheet.get("materialDescription").toString().trim();
            if (METAL.contains(value) && !value.equals(material)) issues.add("开单材料与所选制胚材料不一致");
        }
        if (on("blank") && (!spec.containsKey("mouldUserId") || !count(spec.get("mouldCount"))))
            issues.add("请选择刻模人员并核对模具套数");
        if (on("reuse") && (reorder==null || !on("blank"))) issues.add("复用旧模须关联历史原单并由刻模岗核验");
        if (on("plating") && (text("platingFactory").isEmpty() || text("platingFactory").length()>100))
            issues.add("请指定一家电镀厂");
        if (craft.contains("3D") && !on("artwork3d")) issues.add("请先核实立体图稿要求");
        if (classic && !on("blank")) issues.add("常规金属工艺须核对制胚");
        if (on("coloring") && on("plating")) {
            String sequence=text("sequence");
            if (classic) {
                String expected="烤漆".equals(craft)?"PLATE_FIRST":"COLOR_FIRST";
                if (!sequence.isEmpty() && !expected.equals(sequence)) issues.add("电镀与上色先后顺序与工艺冲突");
                if (sequence.isEmpty()) spec.put("sequence",expected);
            } else if (!Arrays.asList("PLATE_FIRST","COLOR_FIRST").contains(sequence)) issues.add("特殊工艺请明确上色、电镀顺序");
        }
        if (!on("blank") && !on("plating") && !on("coloring") && !on("print")) issues.add("尚未指定任何生产工序");
        if (on("print")) {
            String operator=text("printOperator");
            if (operator.isEmpty() || operator.length()>64 || operator.chars().anyMatch(Character::isISOControl)) issues.add("请填写有效的印刷人员名称，最多 64 个字符");
            if (!Arrays.asList("丝网印刷","UV","移印","胶印","丝印","数码印","喷印").contains(text("printMethod")))
                issues.add("请选择一种印刷工艺");
            if (craft.startsWith("UV") && !"UV".equals(text("printMethod"))) issues.add("UV 工艺与指定印刷工艺不符");
        } else if (craft.startsWith("UV")||"Offset Print".equals(craft)) issues.add("印刷工艺与无需印刷的选择冲突");
        if (on("sample") && (!count(spec.get("sampleQuantity")) ||
                !Arrays.asList("FINAL","STAGED").contains(text("confirmation"))))
            issues.add("请核对样品数量和客户确认方式");
        String note=String.valueOf(sheet.getOrDefault("processRequirements",""))+" "+sheet.getOrDefault("productionInstructions","");
        for (String c:CRAFTS) {
            if (c.startsWith("UV")) continue;
            if (!c.equals(craft) && note.toLowerCase(Locale.ROOT).contains(c.toLowerCase(Locale.ROOT))) {
                issues.add("工艺原文与勾选内容不符，请开单员核对"); break;
            }
        }
        checkNote(note,"coloring","上色");
        checkNote(note,"plating","电镀");
        PrintIntent intent = PrintIntent.classify((String) sheet.get("processRequirements"),
            (String) sheet.get("productionInstructions"), (String) info.get("remark"));
        if (intent == PrintIntent.REVIEW) issues.add("印刷要求不明确或互相矛盾，请开单员核对原文");
        else if (spec.containsKey("print") && (on("print") ? intent == PrintIntent.EXCLUDED : intent == PrintIntent.REQUIRED))
            issues.add("开单原文与印刷选项冲突");
        checkNote(note,"sample","打样");
    }

    private void checkNote(String note,String key,String pattern) {
        if (!spec.containsKey(key)) return;
        String stages="(?:"+pattern+")";
        String excluded=note.replaceAll("(?:无需|不需要|不做|不用|不要|取消|没有|无须|不|无|免)\\s*"+stages,"");
        if ((on(key) && !excluded.equals(note)) || (!on(key) && Pattern.compile(stages).matcher(excluded).find()))
            issues.add("开单原文与"+pattern.split("[|]")[0]+"选项冲突");
    }

    List<String> codes() {
        List<String> result=new ArrayList<>();
        if (!issues.isEmpty()) return result;
        result.add("FORGEFLOW-N001");
        if (on("blank")) {
            result.add("FORGEFLOW-N002");
            result.add(text("material").endsWith("合金")?"FORGEFLOW-N025":"FORGEFLOW-N005");
        }
        List<String> plate=on("plating")?Arrays.asList("FORGEFLOW-N008","FORGEFLOW-N009"):Collections.emptyList();
        if (!"COLOR_FIRST".equals(text("sequence"))) result.addAll(plate);
        if (on("coloring")) Collections.addAll(result,"FORGEFLOW-N011","FORGEFLOW-N026");
        if ("COLOR_FIRST".equals(text("sequence"))) result.addAll(plate);
        if (on("print")) Collections.addAll(result,"FORGEFLOW-N016","FORGEFLOW-N017");
        Collections.addAll(result,"FORGEFLOW-N020","FORGEFLOW-N021");
        return result;
    }
    Map<String,Object> snapshot() {
        Map<String,Object> fields=new LinkedHashMap<>();
        fields.put("productionSheet",sheet); fields.put("execution",spec);
        if (reorder!=null) fields.put("reorderSourceId",reorder);
        return fields;
    }
    String contentHash() {
        Map<String,Object> fields=snapshot(), stable=new TreeMap<>(spec);
        stable.remove("searchId"); stable.remove("artworkSha256");
        fields.put("execution",stable);
        fields.put("productionSheet",nonempty(sheet)); fields.put("orderInfo",nonempty(info));
        return hash(fields);
    }
    /** Called while holding the common WORKORDER_CODE lock shared with the old order API. */
    public Long existing(org.springframework.jdbc.core.JdbcTemplate db) {
        List<Map<String,Object>> rows=db.queryForList("SELECT w.workorder_id,w.quantity,w.quantity_specified,w.design_no,w.request_date,e.content_hash,e.state,"+
            "a.sha256 AS boundHash,JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.artworkSha256')) AS artworkHash "+
            "FROM pro_workorder w LEFT JOIN mes_order_execution e USING(workorder_id) "+
            "LEFT JOIN pro_workorder_artwork a ON a.artwork_id=e.artwork_id WHERE w.serial_no=? FOR UPDATE",serial);
        if (rows.isEmpty()) return null;
        Map<String,Object> row=rows.get(0);
        Object digest=row.get("boundHash")==null?row.get("artworkHash"):row.get("boundHash");
        if (!contentHash().equals(row.get("content_hash")) || "CANCELED".equals(row.get("state")) ||
            (digest!=null && spec.containsKey("artworkSha256") && !text("artworkSha256").equals(digest))) {
            conflictingOrder=((Number)row.get("workorder_id")).longValue();
            conflictReason=differences(row,digest);
            proposalHash=proposalHash(digest);
            throw new com.forgeflow.common.exception.ServiceException("流水号已存在，资料不同或已撤销，已进入待核对。请核对原单并提交变更",409);
        }
        return ((Number)row.get("workorder_id")).longValue();
    }
    String proposalHash(Object currentArtwork) {
        return hash(ExecutionRegistry.map("definition",contentHash(),"artwork",spec.getOrDefault("artworkSha256",currentArtwork)));
    }
    String differences(Map<String,Object> row,Object digest) {
        List<String> fields=new ArrayList<>();
        boolean known=Boolean.TRUE.equals(row.get("quantity_specified")) || "1".equals(String.valueOf(row.get("quantity_specified")));
        String amount=!known || row.get("quantity")==null?null:
            new java.math.BigDecimal(row.get("quantity").toString()).stripTrailingZeros().toPlainString();
        if(!Objects.equals(sheet.get("quantity"),amount)) fields.add("数量");
        if(!Objects.equals(sheet.get("requestDate"),Objects.toString(row.get("request_date"),null))) fields.add("交期");
        if(!Objects.equals(sheet.get("designNo"),row.get("design_no"))) fields.add("图号");
        if(digest!=null && spec.containsKey("artworkSha256") && !digest.equals(text("artworkSha256"))) fields.add("图稿");
        if("CANCELED".equals(row.get("state"))) fields.add("已撤销");
        return fields.isEmpty()?"其他开单资料或原单状态不一致":String.join("、",fields)+"需核对";
    }
    static Map<String,Object> nonempty(Map<String,Object> values) {
        Map<String,Object> result=new TreeMap<>(values);
        result.values().removeIf(ExecutionPlan::absent); return result;
    }
}
