package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.*;
import java.time.LocalDate;
import java.util.regex.*;

/** Creation-only suggestions. This service does not persist orders, design attachments or progress. */
@Service
public class OrderImageRecognitionService {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final OrderAccess access;
    private final ArtworkRecognitionService recognition;
    public OrderImageRecognitionService(OrderAccess access,ArtworkRecognitionService recognition){this.access=access;this.recognition=recognition;}
    public Map<String,Object> recognize(MultipartFile file,boolean consent){
        access.permission("mes:pro:workorder:add");access.permission("mes:order:artwork:upload");
        if(!consent)throw new ServiceException("请先确认原图将发送至配置的识别服务；也可继续手动建单和添加图稿",400);
        if(file==null||file.isEmpty())throw new ServiceException("请选择完整订单图",400);
        if(file.getSize()>10L*1024*1024)throw new ServiceException("完整订单图不能超过10MB",413);
        try{
            byte[] original=file.getBytes();ImageCanonicalizer.ImageData image=ImageCanonicalizer.canonicalize(original);
            Map<String,Object> values=recognition.recognizeJson(image.bytes,prompt(),schema());
            Map<String,Object> result=sanitize(values,image.width,image.height,OrderFields.sha(original));result.put("recognitionMeta",values.get("_recognition"));return result;
        }catch(IOException ex){throw new ServiceException("订单图读取失败，手动建单不受影响",400);}
    }
    static String prompt(){
        return "你正在辅助员工创建生产订单，而不是建单或报工。请读取整张订单图的顶部表格，也检查图稿旁明确可见的尺寸、材料、厚度、工艺和生产要求。"+
          "返回17个字段的原文、可用值、单位、状态和核对理由。字段依次为designNo单号/图号、quantity数量、clientCode客户、orderDate下单日期、requestDate交期、productName产品、businessOrderType类型、processRequirements工艺、backRequirements背面、polishingRequirements抛光、platingRequirements电镀、accessoryRequirements配件、packagingRequirements包装、sizeDescription尺寸、materialDescription材料、thicknessDescription厚度、productionInstructions生产说明。"+
          "只抄图上明确内容，不从图案、文件名、今天日期或常识补填。quantity为50+、150+、约数、范围、带疑义时必须status=uncertain，rawValue保留加号和单位，value=null；不能去加号。"+
          "日期仅图中明确写出且可确定时规范为YYYY-MM-DD，否则null并核对；rawValue仍保留原文。多个部件不同厚度、大件小件尺寸、UV/印刷层、渐变、夜光、模具粗细沙、连接环、背面等要求不能遗漏；完整分项写入说明并保留单位。不得输出财务或价格字段。"+
          "再定位每一块独立生产图稿：正面、背面、不同部件、黑白线稿、印刷/UV分层、组合效果、轮廓背模均可成为单独图稿。不要把整页当唯一图稿；不要截颜色表、顶部表格、标题或空白。"+
          "每个框要保留完整图案、必要连接环及相邻尺寸线/生产说明，不能截掉脚、轮廓、尺寸、细小配件；紧邻但独立的小部件可独立框。不要用一个大框合并相互分离的正反面和分层图。"+
          "框坐标x,y,width,height使用相对于整张正确朝向原图的0..1000整数，原点左上；每框须在原图内且width/height>0。label写中文用途；uncertain标记边界或用途待员工确认的框。"+
          "逐项检查所有行列及底部线稿，不要只找最大的彩图。可疑遗漏区、是否应该保留周边说明等争议写入possibleOmissions，不得悄悄略去。所有建议都由员工核对后采用，截图必须取自原图像素，不能重绘。";
    }
    static ObjectNode schema(){
        ObjectNode schema=object();ObjectNode properties=(ObjectNode)schema.get("properties");ArrayNode required=(ArrayNode)schema.get("required");
        ObjectNode review=properties.putObject("review");review.put("type","array");ObjectNode field=object();review.set("items",field);
        ObjectNode fp=(ObjectNode)field.get("properties");ArrayNode fr=(ArrayNode)field.get("required");
        ObjectNode key=fp.putObject("field");key.put("type","string");ArrayNode keys=key.putArray("enum");for(String name:ArtworkRecognitionService.FIELDS)keys.add(name);
        for(String name:Arrays.asList("rawValue","value","reason","unit"))fp.putObject(name).putArray("type").add("string").add("null");
        ObjectNode status=fp.putObject("status");status.put("type","string");status.putArray("enum").add("recognized").add("uncertain").add("missing");
        fr.add("field").add("rawValue").add("value").add("status").add("reason").add("unit");
        ObjectNode regions=properties.putObject("regions");regions.put("type","array");ObjectNode region=object();regions.set("items",region);
        ObjectNode rp=(ObjectNode)region.get("properties");ArrayNode rr=(ArrayNode)region.get("required");
        for(String name:Arrays.asList("x","y","width","height")){rp.putObject(name).put("type","integer").put("minimum",0).put("maximum",1000);rr.add(name);}
        rp.putObject("label").put("type","string");rp.putObject("kind").put("type","string").putArray("enum").add("FRONT").add("BACK").add("LINE_ART").add("PRINT_LAYER").add("UV_LAYER").add("ASSEMBLY").add("COMPONENT").add("OTHER");rp.putObject("uncertain").put("type","boolean");rr.add("label").add("kind").add("uncertain");
        properties.putObject("possibleOmissions").put("type","array").putObject("items").put("type","string");required.add("review").add("regions").add("possibleOmissions");return schema;
    }
    private static ObjectNode object(){ObjectNode node=JSON.createObjectNode();node.put("type","object");node.put("additionalProperties",false);node.putObject("properties");node.putArray("required");return node;}
    static Map<String,Object> sanitize(Map<String,Object> raw,int width,int height,String hash){
        JsonNode root=JSON.valueToTree(raw);Map<String,Object> fields=new LinkedHashMap<>();List<Map<String,Object>> review=new ArrayList<>();Set<String> seen=new HashSet<>();
        String designName=null;
        for(JsonNode item:root.path("review")){
            String name=item.path("field").asText();if(!ArtworkRecognitionService.FIELDS.contains(name)||!seen.add(name))continue;
            String original=text(item.get("rawValue")),value=text(item.get("value")),status=item.path("status").asText("uncertain"),reason=text(item.get("reason"));
            if(!Arrays.asList("recognized","uncertain","missing").contains(status))status="uncertain";
            if("quantity".equals(name)&&original!=null&&!original.matches("[0-9]+(\\.[0-9]+)?")){status="uncertain";value=null;reason="数量原文含单位、加号或未确认含义，请保留原文人工确认";}
            if(original==null&&value!=null){status="uncertain";reason="缺少明确可见原文，不能自动填写";}
            if(("orderDate".equals(name)||"requestDate".equals(name))&&value!=null&&!dateVisibleInOriginal(original,value)){
                status="uncertain";value=null;reason="日期原文缺少明确年月日、包含多个日期或与建议不一致，请核对，不能补用表单默认日期";
            }
            if("designNo".equals(name)&&original!=null&&value!=null){
                Map<String,Object> normalized=com.forgeflow.mes.order.batch.StageEvidenceRecognitionService.normalizeDesignText(original);
                if(!Boolean.TRUE.equals(normalized.get("uncertain"))&&normalized.get("designNo")!=null&&original.matches("[0-9]{6}[A-Za-z][0-9]{2}(?:\\s*-\\s*.+)?")){
                    value=String.valueOf(normalized.get("designNo"));
                    designName=normalized.get("designName")==null?null:String.valueOf(normalized.get("designName"));
                    if(designName!=null)reason=(reason==null?"":reason+"；")+"按负责人确认规则仅保存首段图号，后续名称另存产品名或说明，完整原文保留";
                }
            }
            if(value!=null){
                try{Object validated=OrderFields.validate(Collections.singletonMap(name,value),OrderFields.SHEET).get(name);value=validated==null?null:String.valueOf(validated);}
                catch(ServiceException ex){status="uncertain";value=null;reason="识别值不符合字段格式，请依据原图核对";}
            }
            if("recognized".equals(status)&&value!=null)fields.put(name,value);
            Map<String,Object> row=new LinkedHashMap<>();row.put("field",name);row.put("rawValue",original);row.put("value",value);row.put("status",status);row.put("reason",reason);row.put("unit",text(item.get("unit")));review.add(row);
        }
        for(String name:ArtworkRecognitionService.FIELDS)if(!seen.contains(name)){Map<String,Object> row=new LinkedHashMap<>();row.put("field",name);row.put("rawValue",null);row.put("value",null);row.put("status","missing");row.put("reason","未识别到明确内容，请核对原图");row.put("unit",null);review.add(row);}
        if(designName!=null){
            // These are suggestions only. The frontend still fills only blank employee fields.
            for(String field:Arrays.asList("productName","productionInstructions"))if(fields.containsKey(field)){
                String previous=String.valueOf(fields.get(field));
                if(previous.contains(designName))continue;
                String combined=previous+("productName".equals(field)?" · ":"\n图稿名称：")+designName;
                try{
                    OrderFields.validate(Collections.singletonMap(field,combined),OrderFields.SHEET);fields.put(field,combined);
                    for(Map<String,Object> row:review)if(field.equals(row.get("field"))){row.put("value",combined);row.put("reason",(row.get("reason")==null?"":row.get("reason")+"；")+"另保留已确认单号后缀名称，员工已有内容不覆盖");}
                }catch(ServiceException tooLong){/* The separate designName and original review remain available for manual preservation. */}
            }
            if(!fields.containsKey("productName")&&!fields.containsKey("productionInstructions")){
                for(Map<String,Object> row:review)if("productName".equals(row.get("field"))&&"missing".equals(row.get("status"))){
                    try{
                        OrderFields.validate(Collections.singletonMap("productName",designName),OrderFields.SHEET);fields.put("productName",designName);
                        row.put("rawValue",designName);row.put("value",designName);row.put("status","recognized");row.put("reason","名称来自负责人确认可拆分的单号后缀，原单号全文仍保留");
                    }catch(ServiceException tooLong){/* Retain original only. */}
                }
            }
        }
        List<Map<String,Object>> regions=new ArrayList<>();List<String> omissions=new ArrayList<>();
        for(JsonNode item:root.path("possibleOmissions"))if(item.isTextual()&&omissions.size()<40)omissions.add(item.asText());
        for(JsonNode item:root.path("regions")){
            if(regions.size()>=40){omissions.add("超过40块图稿，请检查是否需要手动补截");break;}
            int nx=item.path("x").asInt(-1),ny=item.path("y").asInt(-1),nw=item.path("width").asInt(0),nh=item.path("height").asInt(0);
            if(nx<0||ny<0||nx>=1000||ny>=1000||nw<=0||nh<=0||nw>1000||nh>1000){omissions.add("有图稿框坐标无效，已保留人工补截路径");continue;}
            int x=(int)Math.floor(nx*width/1000D),y=(int)Math.floor(ny*height/1000D);
            int right=Math.min(width,(int)Math.ceil((nx+nw)*width/1000D)),bottom=Math.min(height,(int)Math.ceil((ny+nh)*height/1000D));
            if(right-x<2||bottom-y<2||((long)(right-x)*(bottom-y))>.92D*width*height){omissions.add("疑似整页或无效截图框未自动采用，请手动调整");continue;}
            Map<String,Object> row=new LinkedHashMap<>();row.put("id","region-"+(regions.size()+1));row.put("x",x);row.put("y",y);row.put("width",right-x);row.put("height",bottom-y);row.put("label",item.path("label").asText("待核对图稿"));row.put("kind",item.path("kind").asText("OTHER"));row.put("uncertain",item.path("uncertain").asBoolean()||nx+nw>1000||ny+nh>1000);regions.add(row);
        }
        if(regions.isEmpty())omissions.add("未自动定位图稿，请手动框选或添加文件；识别不会自动建单");
        Map<String,Object> image=new LinkedHashMap<>();image.put("width",width);image.put("height",height);image.put("orientationApplied",true);image.put("sha256",hash);
        Map<String,Object> result=new LinkedHashMap<>();result.put("fields",fields);result.put("review",review);result.put("designName",designName);result.put("image",image);result.put("regions",regions);result.put("possibleOmissions",omissions);return result;
    }
    private static String text(JsonNode value){return value!=null&&value.isTextual()&&!value.asText().trim().isEmpty()?value.asText().trim():null;}
    private static boolean dateVisibleInOriginal(String original,String value){
        if(original==null)return false;
        Matcher dates=Pattern.compile("(?<![0-9])([12][0-9]{3})[^0-9]+([0-9]{1,2})[^0-9]+([0-9]{1,2})(?![0-9])").matcher(original);
        LocalDate found=null;
        try{
            while(dates.find()){
                LocalDate date=LocalDate.of(Integer.parseInt(dates.group(1)),Integer.parseInt(dates.group(2)),Integer.parseInt(dates.group(3)));
                if(found!=null)return false;
                found=date;
            }
            return found!=null&&found.toString().equals(value);
        }catch(RuntimeException invalid){return false;}
    }
}
