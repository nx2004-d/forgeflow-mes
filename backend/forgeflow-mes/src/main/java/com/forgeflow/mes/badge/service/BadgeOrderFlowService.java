package com.forgeflow.mes.badge.service;

import com.forgeflow.mes.order.ExecutionPlan;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.BusinessDateRange;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.system.strategy.AutoCodeUtil;
import com.forgeflow.mes.order.routing.RoutePlanService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class BadgeOrderFlowService {
    private RoutePlanService routes;
    private final BadgeOrderFlowMapper mapper;
    private final AutoCodeUtil codes;
    private final TransactionTemplate transaction;
    private final String scanBaseUrl;
    private String stableScanBase;
    private Path scanBaseFile;
    private final boolean enabled;
    private final boolean allowPrivateHttp;
    @Autowired
    public BadgeOrderFlowService(BadgeOrderFlowMapper mapper, AutoCodeUtil codes,
            PlatformTransactionManager manager, Environment environment, RoutePlanService routes) {
        this(mapper, codes, manager, environment.getProperty("forgeflow.flow.scan-base-url", ""),
                environment.getProperty("forgeflow.flow.enabled", Boolean.class, false),
                environment.getProperty("forgeflow.flow.allow-private-http", Boolean.class, false));
        this.routes=routes;
        String stable=environment.getProperty("FORGEFLOW_STABLE_SCAN_BASE_URL","");
        String addressFile = environment.getProperty("forgeflow.flow.scan-base-file", "").trim();
        if (!stable.isEmpty()) stableScanBase=stable;
        else if (!addressFile.isEmpty()) scanBaseFile = Paths.get(addressFile).toAbsolutePath().normalize();
    }

    public BadgeOrderFlowService(BadgeOrderFlowMapper mapper, AutoCodeUtil codes,
            PlatformTransactionManager manager, String scanBaseUrl, boolean enabled) {
        this(mapper,codes,manager,scanBaseUrl,enabled,false);
    }
    public BadgeOrderFlowService(BadgeOrderFlowMapper mapper, AutoCodeUtil codes,
            PlatformTransactionManager manager, String scanBaseUrl, boolean enabled, boolean allowPrivateHttp) {
        this.mapper=mapper; this.codes=codes; this.scanBaseUrl=scanBaseUrl; this.enabled=enabled;
        this.allowPrivateHttp=allowPrivateHttp;
        this.transaction=new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.transaction.setTimeout(30);
    }

    public BadgeFlowOrder create(String operation, Long actor, String operator) {
        return create(operation,actor,operator,null,id -> {});
    }
    /** The details callback executes BEFORE commit, in the same transaction as numbering and the flow snapshot. */
    public BadgeFlowOrder create(String operation, Long actor, String operator, String requestHash, java.util.function.Consumer<Long> details) {
        return create(operation,actor,operator,requestHash,details,null);
    }
    public BadgeFlowOrder create(String operation, Long actor, String operator, String requestHash,
                                 java.util.function.Consumer<Long> details,Object routeSpec) {
        if (!enabled) throw new ServiceException("新订单流转功能尚未启用", 409);
        String key = normalizeOperation(operation);
        for (int attempt=0; attempt<3; attempt++) {
            try {
                return transaction.execute(status -> createInTransaction(key, actor, operator, requestHash, details,routeSpec));
            } catch (DuplicateKeyException ex) {
                // Retry in a NEW transaction; never continue in a failed transaction.
                if (attempt==2) throw new ServiceException("订单编号冲突，请使用同一 createOperationId 重试",409);
            } catch (TransientDataAccessException ex) {
                if (attempt==2) throw new ServiceException("并发创建冲突，请使用同一 createOperationId 重试",409);
            }
        }
        throw new IllegalStateException("unreachable");
    }

    private BadgeFlowOrder createInTransaction(String operation, Long actor, String operator, String requestHash, java.util.function.Consumer<Long> details,Object routeSpec) {
        // The existing rule row is present even before the first flow/sequence row.
        // All code generators take this lock, including the old admin endpoint.
        mapper.lockNumberRule();
        BadgeFlowOrder existing=mapper.byOperation(operation);
        if (existing!=null) {
            if (!Objects.equals(existing.getCreatedBy(),actor))
                throw new ServiceException("createOperationId 已被其他用户使用",409);
            if(!Objects.equals(mapper.createRequestHash(existing.getWorkorderId()),requestHash))
                throw new ServiceException("相同 createOperationId 的订单资料不一致",409);
            return hydrate(existing);
        }
        ExecutionPlan plan=routeSpec instanceof ExecutionPlan?(ExecutionPlan)routeSpec:null;
        if (plan!=null && plan.serial!=null) {
            Long same=mapper.matchingSerial(plan);
            if (same!=null) return hydrate(mapper.byOrder(same));
        }
        if (!mapper.validPlaceholder()) throw new ServiceException("缺少标准技术占位产品 CUSTOM-ORDER / 10022 / PCS");
        String code=null;
        for(int i=0;i<1000;i++) {
            String candidate=codes.genSerialCode("WORKORDER_CODE","");
            if (!mapper.codeExists(candidate)) { code=candidate; break; }
        }
        if(code==null) throw new ServiceException("编号规则与历史订单冲突，请管理员检查规则",409);
        String qr=qrPayload(currentScanBase(),code,allowPrivateHttp);
        Long order=plan==null?mapper.insertOrder(code,operator):mapper.insertOrder(code,operator,plan.serial);
        Long flow=mapper.insertFlow(order,qr,operation,actor);
        mapper.setCreateRequestHash(order,requestHash);
        details.accept(order);
        List<Map<String,Object>> departments=plan!=null?plan.stations:
            requestHash!=null && routes!=null ? routes.plan(order,routeSpec,false) : null;
        if(departments==null) {
            departments=mapper.departments();
            for(String required:Arrays.asList(BadgeOrderFlowMapper.ARTWORK_STAGE_CODE,BadgeOrderFlowMapper.MOULD_PHOTO_STAGE_CODE)) {
                if(departments.stream().filter(d->required.equals(d.get("workshop_code"))).count()!=1)
                    throw new ServiceException("黑白稿及模具照片工序必须启用且唯一，异常编码："+required,409);
            }
        }
        Long first=null;
        int seq=0;
        for(Map<String,Object> department:departments) {
            Long stage=mapper.insertStage(flow,order,++seq,department);
            if(first==null) first=stage;
        }
        mapper.event(flow,order,null,"ORDER_CREATED","CONFIRMED",operation,actor);
        if (plan!=null) {
            mapper.holdForReview(flow);
            mapper.event(flow,order,null,"INTAKE_REVIEW","PENDING_REVIEW",operation+":intake",actor);
            return hydrate(mapper.byOrder(order));
        }
        mapper.setInitialStage(flow,first);
        mapper.event(flow,order,null,"FLOW_STARTED","ACTIVE",operation+":start",actor);
        mapper.event(flow,order,first,"HANDOFF_READY","WAIT_RECEIVE",operation+":handoff",actor);
        return hydrate(mapper.byOrder(order));
    }
    public BadgeFlowOrder detail(Long id) {
        BadgeFlowOrder order=mapper.byOrder(id);
        if(order==null) throw new ServiceException("新流程订单不存在；历史订单请使用原查询接口",404);
        return hydrate(order);
    }
    public Map<String,Object> page(Long user, boolean queue, int page, int size) {
        int safePage=Math.max(1,Math.min(page,1000000)), safeSize=Math.max(1,Math.min(size,100));
        List<BadgeFlowOrder> rows=mapper.page(user,queue,(safePage-1)*safeSize,safeSize);
        rows.forEach(this::hydrate);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("rows",rows); result.put("total",mapper.count(user,queue));
        result.put("pageNum",safePage); result.put("pageSize",safeSize);
        return result;
    }
    public Map<String,Object> board(String search, String dateFrom, String dateTo, String displayStatus, int page, int size) {
        int safePage=Math.max(1,Math.min(page,1000000)), safeSize=Math.max(1,Math.min(size,100));
        BusinessDateRange range=BusinessDateRange.parse(dateFrom,dateTo);
        String term=search==null?"":search.trim();
        if(term.length()>80) throw new ServiceException("查询内容最多 80 字",400);
        List<BadgeFlowOrder> rows=mapper.boardPage(term,range,displayStatus,(safePage-1)*safeSize,safeSize);
        rows.forEach(this::hydrate);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("rows",rows); result.put("total",mapper.boardCount(term,range,displayStatus));
        result.put("pageNum",safePage); result.put("pageSize",safeSize);
        return result;
    }
    public List<Map<String,Object>> timeline(Long id) { detail(id); return mapper.timeline(id); }
    public boolean assigned(Long id,Long user) { return mapper.assigned(id,user); }
    private BadgeFlowOrder hydrate(BadgeFlowOrder order) {
        List<Stage> stages=mapper.stages(order.getFlowId());
        order.setStages(stages);
        try {
            order.setQrPayload(printPayload(order.getOrderNo(),order.getQrPayload()));
        } catch (ServiceException ex) {
            order.setQrPayload(null);
            order.setQrWarning(ex.getMessage());
        }
        long done=stages.stream().filter(s -> "DONE".equals(s.getStageStatus()) || "SKIPPED".equals(s.getStageStatus())).count();
        order.setProgressPercent(stages.isEmpty()?0:(int)(100*done/stages.size()));
        order.setCurrentStage(stages.stream().filter(s -> Objects.equals(s.getStageId(),order.getCurrentStageId())).findFirst().orElse(null));
        return order;
    }
    public static String normalizeOperation(String operation) {
        if(operation==null || !operation.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))
            throw new ServiceException("createOperationId 必须是 UUID",400);
        return operation.toLowerCase(Locale.ROOT);
    }
    /** 可选的本机地址文件由网关守护进程原子更新。只读配置，不信任浏览器请求头。 */
    public String currentScanBase() {
        String address = stableScanBase==null?scanBaseUrl:stableScanBase;
        if (scanBaseFile != null) {
            try {
                if (!Files.isRegularFile(scanBaseFile, LinkOption.NOFOLLOW_LINKS) || Files.size(scanBaseFile)>512)
                    throw new IOException("invalid address file");
                address = new String(Files.readAllBytes(scanBaseFile), StandardCharsets.UTF_8).trim();
                if (!address.startsWith("http://") || !allowPrivateHttp)
                    throw new IOException("dynamic addresses require private LAN mode");
            } catch (IOException | SecurityException ex) {
                throw new ServiceException("扫码入口暂不可用，请管理员核对内网地址后刷新重试",503);
            }
        }
        qrPayload(address,"CHECK",stableScanBase==null && allowPrivateHttp);
        return address.replaceAll("/+$","");
    }

    public String printPayload(String orderNo, String stored) {
        if (stored==null || orderNo==null || (scanBaseFile==null && stableScanBase==null)) return stored;
        return qrPayload(currentScanBase(),orderNo,allowPrivateHttp);
    }

    public static String qrPayload(String base,String code) {
        return qrPayload(base,code,false);
    }
    public static String qrPayload(String base,String code,boolean allowPrivateHttp) {
        try {
            URI uri=new URI(base);
            if(!("https".equalsIgnoreCase(uri.getScheme()) || allowPrivateHttp && "http".equalsIgnoreCase(uri.getScheme()) && privateIpv4(uri.getHost())) || uri.getHost()==null || uri.getUserInfo()!=null
                || uri.getPort()==0 || uri.getPort()>65535 || uri.getQuery()!=null || uri.getFragment()!=null || !(uri.getPath().isEmpty() || "/".equals(uri.getPath())))
                throw new IllegalArgumentException();
            String value=base.replaceAll("/+$","")+"/scan/upload?orderNo="+URLEncoder.encode(code,StandardCharsets.UTF_8.name());
            if(value.length()>512) throw new IllegalArgumentException();
            return value;
        } catch(Exception ex) {
            throw new ServiceException("请配置 HTTPS 或内网私有 IPv4 HTTP 的 forgeflow.flow.scan-base-url 根地址",400);
        }
    }
    private static boolean privateIpv4(String host) {
        if(host==null || !host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")) return false;
        String[] parts=host.split("\\.");int[] octets=new int[4];
        for(int i=0;i<4;i++){octets[i]=Integer.parseInt(parts[i]);if(octets[i]>255)return false;}
        return octets[0]==10 || octets[0]==172 && octets[1]>=16 && octets[1]<=31 || octets[0]==192 && octets[1]==168;
    }
}
