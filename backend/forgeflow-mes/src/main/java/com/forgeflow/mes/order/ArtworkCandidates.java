package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.OrderFields.*;

/** Local visual shortlist only. The operator must pick the source order or explicitly request a redraw. */
@Service
public class ArtworkCandidates {
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final OrderArtworkService artwork;
    private final Semaphore slots=new Semaphore(2);

    public ArtworkCandidates(JdbcTemplate db,OrderAccess access,OrderArtworkService artwork) {
        this.db=db;this.access=access;this.artwork=artwork;
    }
    public Map<String,Object> candidates(String operationId,MultipartFile file) {
        access.permission("mes:pro:workorder:add");
        access.permission("mes:order:artwork:read");
        if(!access.has("mes:pro:workorder:query")) access.permission("mes:pro:workorder:list");
        String op=BadgeOrderFlowService.normalizeOperation(operationId);
        if(file==null || file.isEmpty() || file.getSize()>10*1024*1024) throw bad("请选择 10 MB 以内的客户照片");
        if(!slots.tryAcquire()) throw new ServiceException("正在查找相似照片，请稍后重试",503);
        try {
            byte[] bytes=file.getBytes();
            String digest=sha(bytes);
            Map<String,Object> old=replay(op,digest);
            if(old!=null) return old;
            int[] target=decode(bytes);
            List<Map<String,Object>> rows=db.queryForList("SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,"+
                "w.design_no AS designNo,a.artwork_id AS artworkId,a.sha256 FROM pro_workorder w "+
                "JOIN pro_workorder_artwork a ON a.workorder_id=w.workorder_id AND a.status='READY' "+
                "AND COALESCE(TRIM(a.caption),'')<>'进度识别照片' "+
                "LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id LEFT JOIN mes_order_execution e ON e.workorder_id=w.workorder_id "+
                "WHERE COALESCE(w.parent_id,0)=0 AND w.serial_no IS NOT NULL AND (e.artwork_id IS NULL OR e.artwork_id=a.artwork_id) "+
                "AND COALESCE(f.flow_status,w.status) IN ('CLOSED','FINISHED','HISTORICAL_UNACTIVATED') "+
                "ORDER BY (a.sha256=?) DESC,w.workorder_id DESC,a.artwork_id DESC",digest);
            List<Map<String,Object>> best=new ArrayList<>();
            int missing=0;
            for(Map<String,Object> item:rows) {
                long order=number(item.get("workorderId")), id=number(item.get("artworkId"));
                int score=100;
                if(!digest.equals(item.remove("sha256"))) {
                    try {
                        OrderArtworkService.Content thumb=artwork.content(order,id,false,true);
                        score=similarity(target,decode(Files.readAllBytes(thumb.path)));
                    } catch (ServiceException | IOException unreadable) {missing++;continue;}
                }
                if(score<82) continue;
                item.put("serialNo",String.format(Locale.ROOT,"%06d",number(item.get("serialNo"))));
                item.put("similarity",score);
                item.put("artworkUrl","/mes/orders/"+order+"/artworks/"+id+"/content");
                best.add(item);
                best.sort((a,b)->Integer.compare((int)b.get("similarity"),(int)a.get("similarity")));
                if(best.size()>12) best.remove(12);
                if(best.size()==12 && number(best.get(11).get("similarity"))==100) break;
            }
            String advice=best.isEmpty()?"未找到相似旧单，请转重绘或核查原单":"仅供比对，请核对原图和流水号后选择旧单，找不到可转重绘";
            if(missing>0) advice+="。有 "+missing+" 张旧稿暂不能读取，请核实原始资料";
            Map<String,Object> result=map("searchId",op,"candidates",best,"advice",advice);
            try {
                db.update("INSERT INTO mes_artwork_search(search_id,actor,image_hash,candidates_json) VALUES(?,?,?,?)",op,actor(),digest,json(result));
            } catch(DuplicateKeyException race) {
                Map<String,Object> saved=replay(op,digest);
                if(saved==null) throw conflict("照片比对回执尚未就绪，请稍后重试");
                return saved;
            }
            return result;
        } catch(IOException e) {throw bad("照片损坏或无法读取，请重新选择");}
        finally {slots.release();}
    }
    private Map<String,Object> replay(String id,String hash) {
        List<Map<String,Object>> rows=db.queryForList("SELECT actor,image_hash,candidates_json FROM mes_artwork_search WHERE search_id=?",id);
        if(rows.isEmpty()) return null;
        Map<String,Object> r=rows.get(0);
        if(actor()!=number(r.get("actor")) || !hash.equals(r.get("image_hash"))) throw conflict("比对编号已用于其他人员或照片");
        return parse(r.get("candidates_json"),Map.class);
    }
    private static int[] decode(byte[] input) throws IOException {
        try(MemoryCacheImageInputStream stream=new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext()) throw bad("请使用 PNG、JPEG 客户照片");
            ImageReader r=readers.next();
            try {
                if(!Arrays.asList("png","jpeg","jpg").contains(r.getFormatName().toLowerCase(Locale.ROOT))) throw bad("请使用 PNG、JPEG 客户照片");
                r.setInput(stream,true,true);
                int w=r.getWidth(0), h=r.getHeight(0);
                if(w<1 || h<1 || (long)w*h>40000000) throw bad("照片分辨率须在 4000 万像素以内");
                javax.imageio.ImageReadParam params=r.getDefaultReadParam();
                params.setSourceSubsampling(Math.max(1,w/160),Math.max(1,h/160),0,0);
                return grid(r.read(0,params));
            } finally {r.dispose();}
        }
    }
    static int[] grid(BufferedImage image) {
        int[] rgb=new int[16*16*3];
        for(int i=0;i<256;i++) {
            int pixel=image.getRGB((2*(i%16)+1)*image.getWidth()/32,(2*(i/16)+1)*image.getHeight()/32);
            int alpha=pixel>>>24;
            for(int c=0;c<3;c++) rgb[i*3+c]=255-alpha+(pixel>>>(8*c)&255)*alpha/255;
        }
        return rgb;
    }
    static int similarity(int[] a,int[] b) {
        long distance=0;
        for(int i=0;i<a.length;i++) distance+=Math.abs(a[i]-b[i]);
        return 100-(int)Math.round(100d*distance/(a.length*255));
    }
}
