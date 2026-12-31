package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.order.execution.SampleService;
import com.forgeflow.mes.order.quality.QualityService;
import com.forgeflow.mes.printing.PrintingScreenService;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.forgeflow.mes.order.ExecutionRegistry.number;

@RestController
@RequestMapping("/mes/orders/{order}/evidence")
@PreAuthorize("isAuthenticated()")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class OrderEvidenceController {
    private static final List<String> PUBLIC_FIELDS=Arrays.asList("kind","recordId","category","name","sizeBytes",
        "usageLabel","userId","uploader","atTime","designNo","revision","screenVersion","pages","stageName",
        "attemptNo","sampleRound","roundNo","batchNo","mouldSet","checkId","ruleId","artworkId");
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final OrderArtworkService art;
    private final StagePhotoService stage;
    private final BatchEvidenceStore files;
    private final RouteLotService lots;
    private final QualityService quality;
    private final SampleService samples;
    private final CommercePhotos commerce;
    private final PrintingOrderPhotoService printing;
    private final PrintingScreenService screens;

    public OrderEvidenceController(JdbcTemplate db,OrderAccess access,OrderArtworkService art,StagePhotoService stage,
            BatchEvidenceStore files,RouteLotService lots,QualityService quality,SampleService samples,
            CommercePhotos commerce,PrintingOrderPhotoService printing,PrintingScreenService screens) {
        this.db=db;
        this.access=access;
        this.art=art;
        this.stage=stage;
        this.files=files;
        this.lots=lots;
        this.quality=quality;
        this.samples=samples;
        this.commerce=commerce;
        this.printing=printing;
        this.screens=screens;
    }

    static Map<String,Object> metadata(Map<String,Object> row) {
        Map<String,Object> item=new LinkedHashMap<>();
        for(String key:PUBLIC_FIELDS) if(row.get(key)!=null) item.put(key,row.get(key));
        if(item.get("name")!=null) {
            String name=item.get("name").toString().replace('\\','/');
            item.put("name",name.substring(name.lastIndexOf('/')+1).replaceAll("[\\p{Cntrl}\\p{Cf}]",""));
        }
        return item;
    }

    @GetMapping
    public ResponseEntity<AjaxResult> list(@PathVariable long order) {
        List<Map<String,Object>> visible=new OrderEvidenceIndex(db,access,order,null,0).read(stage,quality);
        Map<String,Object> data=db.queryForMap("SELECT CAST(w.workorder_id AS CHAR) AS orderId,"+
            "CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.workorder_code AS orderNo "+
            "FROM pro_workorder w WHERE w.workorder_id=?",order);
        List<Map<String,Object>> entries=new ArrayList<>();
        for(Map<String,Object> row:visible) entries.add(metadata(row));
        entries.sort(Comparator.comparing(row->Objects.toString(row.get("atTime"),""),Comparator.reverseOrder()));
        data.put("entries",entries);
        data.put("canDownload",access.has("mes:order:artwork:download"));
        return ResponseEntity.ok().header("Cache-Control","private, no-store").body(AjaxResult.success(data));
    }

    @GetMapping("/{kind}/{record}")
    public ResponseEntity<?> content(@PathVariable long order,@PathVariable String kind,@PathVariable long record,
            @RequestParam(defaultValue="false") boolean download,@RequestParam(defaultValue="1") int page) {
        if(download) access.permission("mes:order:artwork:download");
        List<Map<String,Object>> matches=new OrderEvidenceIndex(db,access,order,kind,record).read(stage,quality);
        if(matches.isEmpty()) throw unavailable();
        // Several releases or print tasks may refer to the same immutable original.
        Map<String,Object> row=matches.get(0);
        byte[] bytes;
        switch(kind) {
            case "screen":
                ResponseEntity<?> screen=screens.preview(number(row.get("taskId")),record,page,download);
                HttpHeaders headers=new HttpHeaders();
                headers.putAll(screen.getHeaders());
                headers.setCacheControl("private, no-store");
                return new ResponseEntity<>(screen.getBody(),headers,screen.getStatusCode());
            case "art":
                OrderArtworkService.Content source=art.content(order,record,download,false);
                try {
                    if(Files.size(source.path)!=number(row.get("sizeBytes"))) throw mismatch();
                    bytes=Files.readAllBytes(source.path);
                } catch(IOException e) {throw new ServiceException("图稿暂不可用，请联系主管核对原件",503);}
                break;
            case "stage": bytes=files.read((String)row.get("storageKey"));break;
            case "lot": bytes=lots.photo(order,record).getBody();break;
            case "sample": bytes=samples.photo(number(row.get("checkpointId")),record).getBody();break;
            case "quality": bytes=quality.photo(record);break;
            case "commerce": bytes=commerce.content(order,record).getBody();break;
            case "print": bytes=printing.content(order,record).bytes;break;
            default: throw unavailable();
        }
        return image(row,bytes,download);
    }

    static ResponseEntity<byte[]> image(Map<String,Object> row,byte[] bytes,boolean download) {
        if(bytes==null || (row.get("sizeBytes")!=null && bytes.length!=number(row.get("sizeBytes"))) ||
            !OrderFields.sha(bytes).equals(row.get("sha256"))) throw mismatch();
        boolean png=bytes.length>=8 && bytes[0]==(byte)0x89 && bytes[1]=='P' && bytes[2]=='N' && bytes[3]=='G' &&
            bytes[4]==13 && bytes[5]==10 && bytes[6]==26 && bytes[7]==10;
        boolean jpg=bytes.length>=3 && bytes[0]==(byte)0xff && bytes[1]==(byte)0xd8 && bytes[2]==(byte)0xff;
        if(!png && !jpg) throw mismatch();
        if(!download) {
            bytes=PhotoPreviewThumbnail.from(bytes);
            png=false;
        }
        String name=row.get("kind")+"-"+row.get("recordId")+(png?".png":".jpg");
        return ResponseEntity.ok().header("Cache-Control","private, no-store").header("X-Content-Type-Options","nosniff")
            .header("Content-Disposition",ContentDisposition.builder(download?"attachment":"inline").filename(name).build().toString())
            .contentType(png?MediaType.IMAGE_PNG:MediaType.IMAGE_JPEG).body(bytes);
    }

    private static ServiceException unavailable() {return new ServiceException("本单没有可查看的对应凭证",404);}
    private static ServiceException mismatch() {return new ServiceException("凭证校验失败，请联系主管核对原件和备份",409);}
}
