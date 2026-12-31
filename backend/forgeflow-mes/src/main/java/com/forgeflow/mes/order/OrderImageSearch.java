package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Local feature retrieval followed by full-resolution model verification in the caller. */
@Service
public class OrderImageSearch {
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final String python,script,blackWhiteRoot,artworkRoot,cacheRoot;
    private final ObjectMapper json=new ObjectMapper();
    private final java.util.concurrent.Semaphore requests=new java.util.concurrent.Semaphore(1);

    public OrderImageSearch(JdbcTemplate jdbc,OrderAccess access,Environment env) {
        this.jdbc=jdbc;this.access=access;
        python=env.getProperty("forgeflow.recognition.matcher-python","");
        script=env.getProperty("forgeflow.recognition.matcher-script","");
        blackWhiteRoot=env.getProperty("forgeflow.recognition.black-white-dir","");
        artworkRoot=env.getProperty("forgeflow.order.artwork-dir","");
        cacheRoot=env.getProperty("forgeflow.recognition.matcher-cache-dir","");
    }

    public List<Map<String,Object>> find(byte[] uploaded) {
        access.permission("mes:order:artwork:read");
        if(python.isEmpty()||script.isEmpty()||cacheRoot.isEmpty()) throw new ServiceException("请配置本地图案检索程序",503);
        if(!requests.tryAcquire()) throw new ServiceException("本地图案检索忙，请稍后重试",429);
        Process process=null;
        try {
            List<Map<String,Object>> orders=jdbc.queryForList("SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,w.workorder_code AS orderNo,w.design_no AS designNo,w.product_name AS productName,w.status,f.flow_status AS flowStatus FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id");
            Map<Long,Map<String,Object>> byId=new LinkedHashMap<>();
            for(Map<String,Object> row:orders) byId.put(((Number)row.get("workorderId")).longValue(),row);
            Map<String,Object> input=new LinkedHashMap<>();input.put("orders",orders);
            input.put("artworks",jdbc.queryForList("SELECT artwork_id AS artworkId,workorder_id AS workorderId,storage_key AS storageKey FROM pro_workorder_artwork WHERE status='READY' AND (caption IS NULL OR caption<>?)","进度识别照片"));
            input.put("image",Base64.getEncoder().encodeToString(uploaded));input.put("blackWhiteRoot",blackWhiteRoot);
            input.put("artworkRoot",artworkRoot);input.put("cacheRoot",cacheRoot);
            process=new ProcessBuilder(python,"-X","utf8",script).start();
            try(OutputStream stream=process.getOutputStream()){json.writeValue(stream,input);}
            if(!process.waitFor(180,TimeUnit.SECONDS)) throw new ServiceException("本地图案索引仍在准备，请稍后用原图片重试",503);
            if(process.exitValue()!=0) throw new ServiceException("本地图案检索失败，请检查识别环境",503);
            JsonNode answer=json.readTree(process.getInputStream());
            List<Map<String,Object>> result=new ArrayList<>();
            for(JsonNode match:answer.path("matches")) {
                Map<String,Object> row=byId.get(match.path("workorderId").asLong());
                if(row==null) continue;
                access.read(((Number)row.get("workorderId")).longValue());
                Map<String,Object> candidate=new LinkedHashMap<>(row);
                candidate.put("referencePath",match.path("referencePath").asText());
                candidate.put("referenceName",match.path("referenceName").asText());candidate.put("matchMethod","LOCAL_FEATURES");
                candidate.put("matchedPoints",match.path("inliers").asInt());
                candidate.put("mirrored",match.path("mirrored").asBoolean());result.add(candidate);
            }
            return result;
        } catch(IOException ex) {throw new ServiceException("本地图案检索程序暂不可用",503);}
        catch(InterruptedException ex) {Thread.currentThread().interrupt();throw new ServiceException("本地图案检索已中断",503);}
        finally {if(process!=null&&process.isAlive())process.destroyForcibly();requests.release();}
    }

    public byte[] reference(Map<String,Object> candidate) {
        Path path=Paths.get(String.valueOf(candidate.get("referencePath"))).toAbsolutePath().normalize();
        boolean allowed=(!blackWhiteRoot.isEmpty()&&path.startsWith(Paths.get(blackWhiteRoot).toAbsolutePath().normalize()))
            ||(!artworkRoot.isEmpty()&&path.startsWith(Paths.get(artworkRoot).toAbsolutePath().normalize()));
        if(!allowed||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new ServiceException("本地参考图稿不可用",503);
        try {return Files.readAllBytes(path);}catch(IOException ex){throw new ServiceException("本地参考图稿读取失败",503);}
    }
}
