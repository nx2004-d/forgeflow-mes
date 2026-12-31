package com.forgeflow.mes.order;

import com.forgeflow.common.config.ForgeflowConfig;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.printing.PrintingOpeningArtwork;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.Semaphore;

@Service
public class OrderArtworkService {
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final TransactionTemplate transaction;
    private final String configuredRoot;
    private final Semaphore decoders=new Semaphore(2);
    private final OrderIntakeWorkbook workbooks=new OrderIntakeWorkbook();
    public OrderArtworkService(JdbcTemplate jdbc,OrderAccess access,PlatformTransactionManager manager,Environment environment) {
        this.jdbc=jdbc;this.access=access;this.transaction=new TransactionTemplate(manager);
        this.configuredRoot=environment.getProperty("forgeflow.order.artwork-dir","");
        if(!configuredRoot.isEmpty()) root();
    }
    public Map<String,Object> intakeWorkbook(String name,String sheet,String digest,int part,int parts,MultipartFile file) {
        access.permission("mes:pro:workorder:add");
        access.permission("mes:pro:workorder:list");
        long actor=SecurityUtils.getUserId();
        if(!digest.matches("[a-f0-9]{64}") || !name.toLowerCase(Locale.ROOT).endsWith(".xlsx") || name.length()>255 ||
            name.matches("(?s).*[\\\\/\\p{Cntrl}].*") || sheet.trim().isEmpty() || sheet.length()>31 || sheet.matches("(?s).*\\p{Cntrl}.*"))
            throw OrderFields.bad("工作簿名、工作表或摘要无效");
        String key="intake/"+actor+"/"+digest+".xlsx";
        Path target=root().resolve(key);
        try {
            verifyNoSymlinks(target);
            Files.createDirectories(target.getParent());
            verifyNoSymlinks(target);
            privatePermissions(target.getParent(),true);
        } catch(IOException error) {throw new ServiceException("原件私有目录不可用",503);}
        long size=workbooks.store(target,actor,digest,sheet,part,parts,file);
        if(size==0) return ExecutionRegistry.map("part",part);
        jdbc.update("INSERT INTO mes_order_intake_batch(actor,sha256,storage_key,size_bytes,original_name,sheet_name) "+
            "VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE batch_id=batch_id",actor,digest,key,size,name,sheet);
        return jdbc.queryForMap("SELECT batch_id batchId,sha256,size_bytes sizeBytes FROM mes_order_intake_batch "+
            "WHERE actor=? AND sha256=? AND sheet_name=?",actor,digest,sheet);
    }
    public InputStream intakeOriginal(long batchId) {
        access.permission("mes:pro:workorder:list");
        access.permission("mes:pro:workorder:add");
        long actor=SecurityUtils.getUserId();
        List<Map<String,Object>> rows=jdbc.queryForList(
            "SELECT storage_key,sha256,size_bytes FROM mes_order_intake_batch WHERE batch_id=? AND actor=?",batchId,actor);
        if(rows.size()!=1) throw new ServiceException("只能下载本人留存的工作簿原件",403);
        Map<String,Object> row=rows.get(0);
        String digest=Objects.toString(row.get("sha256"),"");
        String key="intake/"+actor+"/"+digest+".xlsx";
        if(!digest.matches("[a-f0-9]{64}") || !key.equals(row.get("storage_key")))
            throw new ServiceException("原件批次信息异常，请联系管理员核对",503);
        Path file=root().resolve(key);
        try {
            verifyNoSymlinks(file);
            return OrderIntakeWorkbook.verifiedOriginal(file,((Number)row.get("size_bytes")).longValue(),digest);
        } catch(IOException error) {throw new ServiceException("原件不可用或校验失败，请联系管理员核对",503);}
    }
    public List<Map<String,Object>> list(Long id) {
        access.read(id);access.permission("mes:order:artwork:read");
        return jdbc.queryForList("SELECT artwork_id AS artworkId,original_name AS originalName,mime_type AS mimeType,size_bytes AS sizeBytes,width_px AS widthPx,height_px AS heightPx,caption,sort_order AS sortOrder,created_at AS createdAt FROM pro_workorder_artwork WHERE workorder_id=? AND status='READY' ORDER BY sort_order,artwork_id",artworkOrder(id));
    }
    public Reference reference(Long id) {
        return reference(id,null);
    }
    public Reference reference(Long id,Long artworkId) {
        access.read(id);access.permission("mes:order:artwork:read");
        id=artworkOrder(id);
        List<Map<String,Object>> rows=artworkId==null
            ? jdbc.queryForList("SELECT artwork_id,storage_key,original_name,mime_type FROM pro_workorder_artwork WHERE workorder_id=? AND status='READY' AND (caption IS NULL OR caption<>?) ORDER BY sort_order,artwork_id LIMIT 1",id,"进度识别照片")
            : jdbc.queryForList("SELECT artwork_id,storage_key,original_name,mime_type FROM pro_workorder_artwork WHERE workorder_id=? AND artwork_id=? AND status='READY' AND (caption IS NULL OR caption<>?)",id,artworkId,"进度识别照片");
        if(rows.isEmpty()) throw new ServiceException("该订单没有可用于比对的本地黑白稿",404);
        Map<String,Object> row=rows.get(0);Path file=path((String)row.get("storage_key"));
        try {
            if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) throw new IOException("missing artwork");
            return new Reference(((Number)row.get("artwork_id")).longValue(),(String)row.get("original_name"),(String)row.get("mime_type"),Files.readAllBytes(file));
        } catch(IOException e) { throw new ServiceException("本地黑白稿文件暂不可用",503); }
    }
    public Map<String,Object> upload(Long id,String operation,String caption,MultipartFile file) {
        access.read(id);access.permission("mes:order:artwork:upload");
        String op=BadgeOrderFlowService.normalizeOperation(operation);
        if(caption!=null&&caption.length()>500)throw OrderFields.bad("图稿说明不能超过500字");
        if(file==null||file.isEmpty())throw OrderFields.bad("请选择图片");
        if(file.getSize()>10L*1024*1024)throw new ServiceException("单张图稿不能超过10MB",413);
        String name=file.getOriginalFilename();
        if(name==null||name.length()>255||name.contains("/")||name.contains("\\")||name.chars().anyMatch(c -> c<32||c==127)||
            !name.toLowerCase(Locale.ROOT).matches(".+\\.(png|jpg|jpeg)")||name.toLowerCase(Locale.ROOT).matches(".*\\.(php|html?|svg|js|exe|sh|jsp)\\..*"))
            throw new ServiceException("仅支持文件名安全的 PNG/JPEG 图稿",415);
        if(!decoders.tryAcquire())throw new ServiceException("图片处理繁忙，请使用原上传编号重试",503);
        Path temporary=null,thumbTemporary=null;
        try {
            byte[] bytes=file.getBytes();
            if(bytes.length>10*1024*1024)throw new ServiceException("单张图稿不能超过10MB",413);
            boolean png=bytes.length>=8&&bytes[0]==(byte)0x89&&bytes[1]==0x50&&bytes[2]==0x4e&&bytes[3]==0x47&&bytes[4]==13&&bytes[5]==10&&bytes[6]==26&&bytes[7]==10;
            boolean jpg=bytes.length>=3&&bytes[0]==(byte)0xff&&bytes[1]==(byte)0xd8&&bytes[2]==(byte)0xff;
            if(!(png||jpg)||png!=name.toLowerCase(Locale.ROOT).endsWith(".png"))throw new ServiceException("图片后缀与文件内容不符",415);
            BufferedImage image;
            try(ImageInputStream input=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                Iterator<ImageReader> readers=ImageIO.getImageReaders(input);
                if(!readers.hasNext())throw new ServiceException("图片无法解码",415);
                ImageReader reader=readers.next();
                try {
                    reader.setInput(input,true,true);int width=reader.getWidth(0),height=reader.getHeight(0);
                    if(width<1||height<1||(long)width*height>40000000)throw new ServiceException("图片不能超过4000万像素",413);
                    image=reader.read(0);if(image==null)throw new ServiceException("图片无法解码",415);
                } finally { reader.dispose(); }
            }
            String hash=OrderFields.sha(bytes),mime=png?"image/png":"image/jpeg";
            Map<String,Object> record=transaction.execute(status -> {
                lockOrder(id);
                List<Map<String,Object>> existing=jdbc.queryForList("SELECT * FROM pro_workorder_artwork WHERE workorder_id=? AND upload_operation_id=?",id,op);
                if(!existing.isEmpty()) {
                    Map<String,Object> r=existing.get(0);
                    if(!hash.equals(r.get("sha256"))||!name.equals(r.get("original_name"))||!Objects.equals(caption,r.get("caption"))||((Number)r.get("uploaded_by")).longValue()!=SecurityUtils.getUserId()||"DELETED".equals(r.get("status")))
                        throw new ServiceException("原上传编号已用于其他内容或图稿已删除",409);
                    return r;
                }
                if(jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder_artwork WHERE workorder_id=? AND status IN ('STAGED','READY')",Integer.class,id)>=20)
                    throw new ServiceException("每张订单最多保留20张图稿",409);
                String key="orders/"+id+"/"+UUID.randomUUID()+(png?".png":".jpg");
                jdbc.update("INSERT INTO pro_workorder_artwork(workorder_id,upload_operation_id,uploaded_by,original_name,storage_key,mime_type,size_bytes,sha256,width_px,height_px,caption,status,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,'STAGED',NOW())",id,op,SecurityUtils.getUserId(),name,key,mime,bytes.length,hash,image.getWidth(),image.getHeight(),caption);
                return jdbc.queryForMap("SELECT * FROM pro_workorder_artwork WHERE workorder_id=? AND upload_operation_id=?",id,op);
            });
            // STAGED is durable before touching final files. A retry with the same UUID/hash resumes safely.
            Path target=path((String)record.get("storage_key"));
            Files.createDirectories(target.getParent());privatePermissions(target.getParent(),true);verifyNoSymlinks(target.getParent());
            if(!Files.exists(target,LinkOption.NOFOLLOW_LINKS)) {
                temporary=Files.createTempFile(target.getParent(),".upload-",".part");privatePermissions(temporary,false);Files.write(temporary,bytes);
                Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);temporary=null;
            } else if(!OrderFields.sha(Files.readAllBytes(target)).equals(hash))throw new ServiceException("存储文件校验失败，请联系管理员",503);
            int width=Math.min(image.getWidth(),640),height=Math.max(1,(int)((long)image.getHeight()*width/image.getWidth()));
            BufferedImage thumb=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);Graphics2D graphics=thumb.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);graphics.drawImage(image,0,0,width,height,null);graphics.dispose();
            Path thumbnail=path(record.get("storage_key")+".thumb.png");
            thumbTemporary=Files.createTempFile(target.getParent(),".thumb-",".part");privatePermissions(thumbTemporary,false);ImageIO.write(thumb,"png",thumbTemporary.toFile());
            Files.move(thumbTemporary,thumbnail,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);thumbTemporary=null;
            return transaction.execute(status -> {
                lockOrder(id);
                if(jdbc.update("UPDATE pro_workorder_artwork SET status='READY' WHERE artwork_id=? AND status IN ('STAGED','READY')",record.get("artwork_id"))!=1)throw new ServiceException("图稿状态已改变",409);
                return jdbc.queryForMap("SELECT artwork_id AS artworkId,original_name AS originalName,mime_type AS mimeType,size_bytes AS sizeBytes,width_px AS widthPx,height_px AS heightPx,caption FROM pro_workorder_artwork WHERE artwork_id=?",record.get("artwork_id"));
            });
        } catch(ServiceException e) { throw e; }
        catch(IOException e) { throw new ServiceException("图稿处理未完成，请使用原上传编号重试或检查私有存储配置",503); }
        finally { removeTemporary(temporary);removeTemporary(thumbTemporary);decoders.release(); }
    }
    public Content content(Long id,Long artworkId,boolean download,boolean thumbnail) {
        access.read(id);
        if (download) {
            access.permission("mes:order:artwork:download");
        } else if (!thumbnail || !coloringArtworkRead(id)) {
            access.permission("mes:order:artwork:read");
        }
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT storage_key,original_name,mime_type FROM pro_workorder_artwork WHERE artwork_id=? AND workorder_id=? AND status='READY'",artworkId,artworkOrder(id));
        if(rows.isEmpty())throw new ServiceException("图稿不存在或已删除",404);
        Map<String,Object> record=rows.get(0);
        if(thumbnail)return artworkThumbnail((String)record.get("storage_key"),(String)record.get("original_name"));
        Path file=path((String)record.get("storage_key"));
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw new ServiceException("图稿文件暂不可用，请联系管理员",503);
        return new Content(file,(String)record.get("original_name"),(String)record.get("mime_type"));
    }

    /** 上色管理员可读取存在上色任务的工单缩略图，未安装上色模块的实例按无权限处理。 */
    private boolean coloringArtworkRead(Long orderId) {
        if(!access.has("mes:coloring:work")) return false;
        try {
            return jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_coloring_job WHERE workorder_id=?",Integer.class,orderId)>0;
        } catch(DataAccessException e) {
            return false;
        }
    }

    public List<Map<String,Object>> coloringList(long orderId) {
        if (!coloringArtworkRead(orderId)) throw new ServiceException("没有读取该工单图稿的权限",403);
        return coloringArtworks(orderId);
    }

    public List<Map<String,Object>> coloringDesignList(long serialNo) {
        Long orderId = coloringDesignOrder(serialNo);
        return orderId == null ? Collections.emptyList() : coloringArtworks(orderId);
    }

    private List<Map<String,Object>> coloringArtworks(long orderId) {
        return jdbc.queryForList("SELECT artwork_id AS artworkId,original_name AS originalName,mime_type AS mimeType,"
            + "size_bytes AS sizeBytes,width_px AS widthPx,height_px AS heightPx,caption FROM pro_workorder_artwork "
            + "WHERE workorder_id=? AND status='READY' ORDER BY sort_order,artwork_id",artworkOrder(orderId));
    }

    public Content coloringContent(long orderId, long artworkId, boolean thumbnail) {
        if (!coloringArtworkRead(orderId)) throw new ServiceException("没有读取该工单图稿的权限",403);
        return coloringArtwork(orderId, artworkId, thumbnail);
    }

    public Content coloringDesignContent(long serialNo, long artworkId, boolean thumbnail) {
        Long orderId = coloringDesignOrder(serialNo);
        if (orderId == null) throw new ServiceException("图稿不存在或已删除",404);
        return coloringArtwork(orderId, artworkId, thumbnail);
    }

    private Long coloringDesignOrder(long serialNo) {
        if (!access.has("mes:coloring:work")) throw new ServiceException("没有读取该工单图稿的权限",403);
        Integer matching = jdbc.queryForObject("SELECT COUNT(*) FROM mes_coloring_design_snapshot WHERE snapshot_id=1 "
            + "AND JSON_CONTAINS(rows_json, JSON_OBJECT('serialNo', ?))", Integer.class, Long.toString(serialNo));
        if (matching == null || matching == 0) throw new ServiceException("设计订单不存在",404);
        List<Long> orders = jdbc.queryForList("SELECT workorder_id FROM pro_workorder WHERE serial_no=?", Long.class, serialNo);
        return orders.isEmpty() ? null : orders.get(0);
    }

    private Content coloringArtwork(long orderId, long artworkId, boolean thumbnail) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT storage_key,original_name,mime_type FROM pro_workorder_artwork "
                + "WHERE artwork_id=? AND workorder_id=? AND status='READY'", artworkId, artworkOrder(orderId));
        if (rows.isEmpty()) throw new ServiceException("图稿不存在或已删除",404);
        return queueArtworkContent(rows.get(0), !thumbnail);
    }

    /** The caller verifies this order is in the employee's mould queue. */
    List<Map<String,Object>> queueArtworkList(long id) {
        return jdbc.queryForList("SELECT artwork_id AS artworkId, original_name AS originalName, width_px AS widthPx, height_px AS heightPx "
            + "FROM pro_workorder_artwork WHERE workorder_id=? AND status='READY' AND (caption IS NULL OR caption<>?) ORDER BY sort_order,artwork_id",
            artworkOrder(id), "进度识别照片");
    }

    Content queueArtwork(long id, long artworkId, boolean full) {
        return shippingArtwork(artworkOrder(id), artworkId, full);
    }

    Content mouldQueueArtwork(long id, boolean full) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT storage_key,original_name,mime_type FROM pro_workorder_artwork WHERE workorder_id=? "
            + "AND status='READY' AND (caption IS NULL OR caption<>?) ORDER BY sort_order,artwork_id LIMIT 1",
            artworkOrder(id), "进度识别照片");
        if (rows.isEmpty()) throw new ServiceException("暂无图稿",404);
        return queueArtworkContent(rows.get(0), full);
    }

    /** The shipping workbench checks the order and shipping permissions before reading the artwork. */
    Content shippingArtwork(long orderId, long artworkId, boolean full) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT storage_key,original_name,mime_type FROM pro_workorder_artwork WHERE workorder_id=? "
            + "AND artwork_id=? AND status='READY' AND (caption IS NULL OR caption<>?)" + CURRENT_ART,
            orderId, artworkId, "进度识别照片");
        if (rows.isEmpty()) throw new ServiceException("订单图稿不存在或已删除", 404);
        return queueArtworkContent(rows.get(0), full);
    }
    static final String CURRENT_ART = " AND NOT EXISTS(SELECT 1 FROM mes_order_execution current_art "+
        "WHERE current_art.workorder_id=pro_workorder_artwork.workorder_id AND "+
        "(current_art.artwork_id IS NULL OR current_art.artwork_id<>pro_workorder_artwork.artwork_id))";

    public int printingArtworkCount(long id) {
        return jdbc.queryForObject("SELECT COUNT(*)" + PrintingOpeningArtwork.READY_XLSX_ARTWORK + " AND artwork.workorder_id=?", Integer.class, artworkOrder(id));
    }

    /** The caller verifies this order is in the employee's printing queue. */
    Content printingOpeningArtwork(long id, boolean full, int index) {
        if (index < 1) throw new ServiceException("图稿编号无效",400);
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT artwork.storage_key,artwork.original_name,artwork.mime_type" + PrintingOpeningArtwork.READY_XLSX_ARTWORK
                + " AND artwork.workorder_id=? ORDER BY EXISTS(SELECT 1 FROM mes_print_artwork_cover cover"
                + " WHERE cover.workorder_id=artwork.workorder_id AND cover.artwork_id=artwork.artwork_id) DESC,"
                + " embedded.anchor_index LIMIT 1 OFFSET ?",
            artworkOrder(id),index-1);
        if (rows.isEmpty()) throw new ServiceException("开单 XLSX 图稿待核对",404);
        return queueArtworkContent(rows.get(0), full);
    }

    private Content queueArtworkContent(Map<String,Object> record, boolean full) {
        String mime = (String)record.get("mime_type");
        if (!"image/png".equals(mime) && !"image/jpeg".equals(mime)) throw new ServiceException("图稿格式无法预览",415);
        String key = (String)record.get("storage_key");
        String name = (String)record.get("original_name");
        if (!full) return artworkThumbnail(key, name);
        Path original = path(key);
        if (!Files.isRegularFile(original,LinkOption.NOFOLLOW_LINKS)) throw new ServiceException("图稿文件暂不可用",404);
        return new Content(original,name,mime);
    }
    private Content artworkThumbnail(String key, String name) {
        Path existing = path(key + ".thumb.png");
        Path reduced = path(key + ".preview.jpg");
        Path temporary = null;
        try {
            boolean hasThumbnail = Files.isRegularFile(existing, LinkOption.NOFOLLOW_LINKS);
            if (hasThumbnail && Files.size(existing) <= 200L * 1024) return Content.preview(existing, name);
            if (Files.isRegularFile(reduced, LinkOption.NOFOLLOW_LINKS)) return Content.preview(reduced, name);

            Path source = hasThumbnail ? existing : path(key);
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new ServiceException("图稿文件暂不可用", 404);
            if (Files.size(source) > 10L * 1024 * 1024) throw new ServiceException("缩略图暂不可用，请下载原图查看", 422);
            byte[] thumb = PhotoPreviewThumbnail.from(Files.readAllBytes(source));
            temporary = Files.createTempFile(reduced.getParent(), ".preview-", ".part");
            privatePermissions(temporary, false);
            Files.write(temporary, thumb);
            Files.move(temporary, reduced, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return Content.preview(reduced, name);
        } catch (IOException failure) {
            throw new ServiceException("图稿缩略图暂不可用，请重试", 503);
        } finally {
            removeTemporary(temporary);
        }
    }
    public void remove(Long id,Long artworkId,String operation) {
        access.read(id);access.permission("mes:order:artwork:remove");String op=BadgeOrderFlowService.normalizeOperation(operation);
        String hash=OrderFields.hash(Collections.singletonMap("artworkId",artworkId));
        transaction.execute(status -> {
            lockOrder(id);
            List<Map<String,Object>> receipts=jdbc.queryForList("SELECT * FROM pro_workorder_change_operation WHERE workorder_id=? AND operation_id=?",id,op);
            if(!receipts.isEmpty()) {
                Map<String,Object> r=receipts.get(0);
                if(!hash.equals(r.get("request_hash"))||!"ARTWORK_REMOVE".equals(r.get("action_name"))||((Number)r.get("actor_user_id")).longValue()!=SecurityUtils.getUserId())throw new ServiceException("删除操作编号冲突",409);
                return null;
            }
            if(jdbc.queryForObject("SELECT COUNT(*) FROM mes_execution_version WHERE workorder_id=? AND artwork_id=?",Integer.class,id,artworkId)>0)
                throw new ServiceException("此图稿已核定，须保留原版本供生产及质量追溯",409);
            if(com.forgeflow.mes.order.quality.QualityArtwork.references(jdbc,artworkId))
                throw new ServiceException("此原稿已用于质检，请保留供历史批次追溯",409);
            if(jdbc.queryForObject("SELECT COUNT(*) FROM mes_shipping_dispatch WHERE workorder_id=? AND artwork_id=?",Integer.class,id,artworkId)>0)
                throw new ServiceException("此原稿已用于发货核对，须保留供售后追溯",409);
            if(jdbc.update("UPDATE pro_workorder_artwork SET status='DELETED',deleted_at=NOW(),deleted_by=? WHERE artwork_id=? AND workorder_id=? AND status='READY'",SecurityUtils.getUserId(),artworkId,id)!=1)throw new ServiceException("图稿不存在、尚未完成上传或已删除",409);
            jdbc.update("INSERT INTO pro_workorder_change_operation(workorder_id,operation_id,actor_user_id,action_name,request_hash,result_version,after_json,created_at) VALUES (?,?,?,'ARTWORK_REMOVE',?,0,?,NOW())",id,op,SecurityUtils.getUserId(),hash,OrderFields.json(Collections.singletonMap("artworkId",artworkId)));
            return null;
        });
    }
    private void lockOrder(Long id) {
        List<Long> ids=jdbc.queryForList("SELECT workorder_id FROM pro_workorder WHERE workorder_id=? FOR UPDATE",Long.class,id);
        if(ids.isEmpty())throw new ServiceException("订单不存在",404);
        if(jdbc.queryForObject("SELECT COUNT(*) FROM mes_order_execution e JOIN badge_order_flow f USING(workorder_id) "+
            "WHERE e.workorder_id=? AND f.flow_status IN ('SHIPPED','CLOSED','CANCELED')",Integer.class,id)>0)
            throw new ServiceException("已发货、已关单或撤销订单不能更换图稿",409);
        if(jdbc.queryForObject("SELECT COUNT(*) FROM mes_partial_rework_batch WHERE workorder_id=? AND (parent_order_id IS NOT NULL OR state='SPLIT')",Integer.class,id)>0)
            throw new ServiceException("部分返工订单及批次共用原图稿，请先完成批次流转后由主管核对",409);
        if(jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow WHERE workorder_id=?",Integer.class,id)==0 && jdbc.queryForObject("SELECT COUNT(*) FROM history_order_source WHERE workorder_id=?",Integer.class,id)==0)throw new ServiceException("旧订单仅允许读取",409);
    }
    private long artworkOrder(long id) {
        return com.forgeflow.mes.order.routing.PartialRework.rootId(jdbc,id);
    }
    private Path root() {
        if(configuredRoot.isEmpty())throw new ServiceException("尚未配置订单图稿私有持久化目录",503);
        try {
            Path p=Paths.get(configuredRoot).normalize();if(!p.isAbsolute())throw new IOException("absolute root required");
            verifyNoSymlinks(p);
            Path cwd=Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize(),tmp=Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
            if(p.startsWith(cwd)||p.startsWith(tmp)||cwd.startsWith(p))throw new IOException("source/temp directory forbidden");
            String profile=ForgeflowConfig.getProfile();
            if(profile!=null&&!profile.isEmpty()) {
                Path publicPath=Paths.get(profile).toAbsolutePath().normalize();
                if(p.startsWith(publicPath)||publicPath.startsWith(p))throw new IOException("public profile overlap");
            }
            for(Path a=p;a!=null;a=a.getParent()) if(Files.exists(a.resolve(".git"),LinkOption.NOFOLLOW_LINKS))throw new IOException("repository directory forbidden");
            Files.createDirectories(p);privatePermissions(p,true);if(!Files.isWritable(p))throw new IOException("not writable");return p;
        } catch(IOException|InvalidPathException e) { throw new ServiceException("订单图稿目录必须位于源码、临时目录和公开文件目录之外，且可写、无符号链接",503); }
    }
    private Path path(String key) {
        try {
            if(!key.matches("orders/[0-9]+/[0-9a-f-]{36}\\.(png|jpg)(\\.thumb\\.png|\\.preview\\.jpg)?"))throw new IOException("invalid key");
            Path root=root(),p=root.resolve(key).normalize();if(!p.startsWith(root))throw new IOException("invalid path");verifyNoSymlinks(p);return p;
        }catch(IOException e){throw new ServiceException("图稿存储路径校验失败",503);}
    }
    private static void verifyNoSymlinks(Path p)throws IOException { for(Path a=p;a!=null;a=a.getParent())if(Files.isSymbolicLink(a))throw new IOException("symlinks forbidden"); }
    private static void privatePermissions(Path path,boolean directory)throws IOException { try{Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(directory?"rwx------":"rw-------"));}catch(UnsupportedOperationException ignored){/* Windows ACL is configured by the deployment owner. */} }
    private static void removeTemporary(Path path) { if(path!=null)try{Files.deleteIfExists(path);}catch(IOException ignored){} }
    public static final class Content {
        public final Path path;public final String name,mime;
        Content(Path path,String name,String mime){this.path=path;this.name=name;this.mime=mime;}

        static Content preview(Path file, String originalName) {
            boolean png = file.getFileName().toString().endsWith(".thumb.png");
            String stem = originalName == null ? "" : originalName.replaceFirst("(?i)\\.(png|jpe?g)$", "");
            if (stem.trim().isEmpty()) stem = "artwork";
            return new Content(file, stem + (png ? ".png" : ".jpg"), png ? "image/png" : "image/jpeg");
        }
    }
    public static final class Reference {
        public final Long artworkId; public final String name,mime; public final byte[] bytes;
        Reference(Long artworkId,String name,String mime,byte[] bytes){this.artworkId=artworkId;this.name=name;this.mime=mime;this.bytes=bytes;}
    }
}
