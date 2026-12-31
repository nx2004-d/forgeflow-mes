package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.BadgeOrderFlowMysqlTest;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowActionRequest;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.*;
import com.forgeflow.system.strategy.AutoCodeUtil;
import org.junit.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class OrderManagementMysqlTest {
    @Configuration @Import(BadgeOrderFlowMysqlTest.Config.class)
    public static class Config {
        @Bean public OrderAccess access(JdbcTemplate jdbc,com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper mapper){return new OrderAccess(jdbc,mapper);}
        @Bean public OrderManagementService management(JdbcTemplate jdbc,BadgeOrderFlowService flow,OrderAccess access,PlatformTransactionManager tx){return new OrderManagementService(jdbc,flow,access,tx);}
        @Bean public OrderArtworkService artwork(JdbcTemplate jdbc,OrderAccess access,PlatformTransactionManager tx){return new OrderArtworkService(jdbc,access,tx,new MockEnvironment().withProperty("forgeflow.order.artwork-dir",System.getenv("FORGEFLOW_ORDER_TEST_ARTWORK_DIR")));}
        @Bean public BadgeFlowActionService actions(JdbcTemplate jdbc,BadgeOrderFlowService flow,PlatformTransactionManager tx){return new BadgeFlowActionService(jdbc,flow,tx,true);}
    }
    private AnnotationConfigApplicationContext context;
    private OrderManagementService orders; private OrderArtworkService art; private JdbcTemplate jdbc;private BadgeOrderFlowService flows;
    @Before public void setup(){
        Assume.assumeTrue("Requires disposable MySQL and a private test artwork directory",System.getenv("FORGEFLOW_FLOW_TEST_URL")!=null&&System.getenv("FORGEFLOW_ORDER_TEST_ARTWORK_DIR")!=null);
        context=new AnnotationConfigApplicationContext(Config.class);orders=context.getBean(OrderManagementService.class);art=context.getBean(OrderArtworkService.class);jdbc=context.getBean(JdbcTemplate.class);flows=context.getBean(BadgeOrderFlowService.class);
        jdbc.update("UPDATE md_workshop SET enable_flag='Y'");login(1,"*:*:*");
    }
    @After public void cleanup(){SecurityContextHolder.clearContext();if(context!=null)context.close();}
    public static void login(long id,String... perms){SysUser user=new SysUser();user.setUserId(id);user.setUserName("order-test-"+id);LoginUser u=new LoginUser(id,1L,user,new HashSet<>(Arrays.asList(perms)));SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(u,null,Collections.emptyList()));}
    private Map<String,Object> map(Object... values){Map<String,Object> m=new LinkedHashMap<>();for(int i=0;i<values.length;i+=2)m.put((String)values[i],values[i+1]);return m;}
    private Map<String,Object> request(){return map("createOperationId",UUID.randomUUID().toString(),"productionSheet",map("designNo","0007-A","productName","Synthetic acceptance product","businessOrderType","新订","clientCode","TEST-CLIENT","orderDate","2026-10-28","requestDate","2026-11-15","quantity","12.50","platingRequirements","镍","productionInstructions","测试图稿说明"),"orderInfo",map("purchaseOrderNo","0009-PO","remark","internal note"));}
    private long id(Map<String,Object> o){return ((Number)o.get("workorderId")).longValue();}
    private void fail(int code,Runnable r){assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,r::run).getCode());}
    private MockMultipartFile image(String name)throws Exception{BufferedImage im=new BufferedImage(80,60,BufferedImage.TYPE_INT_RGB);ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(im,"png",out);return new MockMultipartFile("file",name,"image/png",out.toByteArray());}
    @Test public void fullSaveSameUuidAndImmutableQr(){
        Map<String,Object> req=request(),o=orders.create(req);long id=id(o);assertTrue(Long.parseLong((String)o.get("serialNo"))>=100001);
        assertEquals("NORMAL",jdbc.queryForObject("SELECT serial_origin FROM pro_workorder WHERE workorder_id=?",String.class,id));
        assertEquals(id,id(orders.create(req)));assertEquals("0007-A",((Map<?,?>)o.get("productionSheet")).get("designNo"));assertEquals(true,o.get("quantitySpecified"));assertTrue(flows.detail(id).isQuantitySpecified());
        ((Map<String,Object>)req.get("productionSheet")).put("designNo","changed");fail(409,()->orders.create(req));
        assertEquals(id,id(orders.resolve((String)o.get("serialNo"))));assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder WHERE serial_no BETWEEN 1 AND 100000",Long.class).longValue());
        Map<String,Object> patch=map("operationId",UUID.randomUUID().toString(),"expectedDataVersion",0,"productionSheet",map("designNo","revised","platingRequirements","金"));
        orders.update(id,patch);orders.update(id,patch);assertEquals(o.get("qrPayload"),orders.detail(id).get("qrPayload"));assertEquals(o.get("serialNo"),orders.detail(id).get("serialNo"));assertEquals(0L,flows.detail(id).getVersion().longValue());
        Map<String,Object> print=orders.productionSheet(id);assertFalse(print.containsKey("orderInfo"));assertFalse(print.containsKey("finance"));assertEquals("金",((Map<?,?>)print.get("productionSheet")).get("platingRequirements"));
    }
    private Map<String,Object> intakeRequest(){
        Map<String,Object> req=request();
        req.put("serialNo",ThreadLocalRandom.current().nextLong(100000000000L,1000000000000L));
        req.put("execution",map());
        return req;
    }
    private OrderManagementService intakeService(JdbcTemplate db,BadgeOrderFlowMapper mapper){
        PlatformTransactionManager tx=context.getBean(PlatformTransactionManager.class);
        BadgeOrderFlowService flow=new BadgeOrderFlowService(mapper,context.getBean(AutoCodeUtil.class),tx,"https://example.test",true);
        return new OrderManagementService(db,flow,context.getBean(OrderAccess.class),tx);
    }
    @Test public void fixedSerialIntakeUpdatesOnceAndReplaysWithoutRewriting(){
        List<String> updates=new ArrayList<>();
        JdbcTemplate measured=new JdbcTemplate(jdbc.getDataSource()){
            @Override public int update(String sql,Object... args){
                if(sql.toLowerCase(Locale.ROOT).startsWith("update pro_workorder set ")) updates.add(sql);
                return super.update(sql,args);
            }
        };
        OrderManagementService service=intakeService(measured,new BadgeOrderFlowMapper(measured));
        String sequence="SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'";
        Long before=jdbc.queryForObject(sequence,Long.class);
        Map<String,Object> req=intakeRequest();
        req.put("source","EXCEL");
        Map<String,Object> saved=service.intake(req);
        long id=id(saved);
        assertEquals(req.get("serialNo").toString(),saved.get("serialNo"));
        assertEquals("PRODUCTION",jdbc.queryForObject("SELECT serial_origin FROM pro_workorder WHERE workorder_id=?",String.class,id));
        assertEquals("A4-P-v1",saved.get("productionSheetVersion"));
        assertEquals("0007-A",((Map<?,?>)saved.get("productionSheet")).get("designNo"));
        assertEquals(req.get("orderInfo"),saved.get("orderInfo"));
        assertEquals(id,id(service.intake(req)));
        req.put("createOperationId",UUID.randomUUID().toString());
        assertEquals(id,id(service.intake(req)));
        req.put("orderInfo",map("remark","conflicting note"));
        fail(409,()->service.intake(req));
        assertEquals(1,updates.size());
        assertEquals(before,jdbc.queryForObject(sequence,Long.class));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder_change_operation c JOIN badge_order_flow f USING(workorder_id) "+
            "WHERE c.workorder_id=? AND c.action_name='CREATE' AND c.operation_id=f.create_operation_id "+
            "AND c.request_hash=f.create_request_hash AND c.result_version=0",Integer.class,id).intValue());
    }
    @Test public void duplicateSerialOnInsertRetriesInANewTransaction(){
        Map<String,Object> req=intakeRequest();
        long original=id(orders.intake(req));
        req.put("createOperationId",UUID.randomUUID().toString());
        // Simulate a competing insert after the first lookup, exercising the real unique key.
        BadgeOrderFlowMapper mapper=new BadgeOrderFlowMapper(jdbc){
            private boolean first=true;
            @Override public Long matchingSerial(ExecutionPlan plan){
                if(first) {first=false;return null;}
                return super.matchingSerial(plan);
            }
        };
        assertEquals(original,id(intakeService(jdbc,mapper).intake(req)));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow WHERE create_operation_id=?",Integer.class,req.get("createOperationId")).intValue());
    }
    @Test public void missingNullAndZeroQuantitiesKeepTheirOriginalMeaning(){
        for(Map<String,Object> sheet:Arrays.asList(map(),map("quantity",null),map("quantity","0"))){
            Map<String,Object> req=intakeRequest();
            req.put("productionSheet",sheet);
            Map<String,Object> saved=orders.intake(req);
            boolean specified=sheet.get("quantity")!=null;
            assertEquals(specified,saved.get("quantitySpecified"));
            assertEquals(specified,((Map<?,?>)saved.get("productionSheet")).containsKey("quantity"));
            assertEquals("Custom Order",((Map<?,?>)saved.get("productionSheet")).get("productName"));
            assertEquals(0d,jdbc.queryForObject("SELECT quantity FROM pro_workorder WHERE workorder_id=?",Double.class,id(saved)),0d);
        }
    }
    @Test public void invalidIntakeAndFailedExecutionLeaveNoOrderOrReceipt(){
        Map<String,Object> req=intakeRequest();
        req.put("orderInfo",map("serial_no",123));
        fail(400,()->orders.intake(req));
        req.remove("orderInfo");
        req.put("execution",map("searchId",UUID.randomUUID().toString()));
        fail(409,()->orders.intake(req));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder WHERE serial_no=?",Integer.class,req.get("serialNo")).intValue());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder_change_operation WHERE operation_id=?",Integer.class,req.get("createOperationId")).intValue());
        req.put("execution",map());
        assertEquals(req.get("serialNo").toString(),orders.intake(req).get("serialNo"));
    }
    @Test public void parallelCreationAndDuplicateRequests()throws Exception{
        long before=jdbc.queryForObject("SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'",Long.class);ExecutorService pool=Executors.newFixedThreadPool(8);
        try{List<Callable<Map<String,Object>>> jobs=new ArrayList<>();for(int i=0;i<24;i++)jobs.add(()->{login(1,"*:*:*");try{return orders.create(request());}finally{SecurityContextHolder.clearContext();}});
            Set<String> numbers=new HashSet<>();for(Future<Map<String,Object>> f:pool.invokeAll(jobs))assertTrue(numbers.add((String)f.get(60,TimeUnit.SECONDS).get("serialNo")));assertEquals(24,numbers.size());
            assertEquals(before+24,jdbc.queryForObject("SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'",Long.class).longValue());
            Map<String,Object> same=request();jobs.clear();for(int i=0;i<16;i++)jobs.add(()->{login(1,"*:*:*");try{return orders.create(same);}finally{SecurityContextHolder.clearContext();}});
            Set<Long> ids=new HashSet<>();for(Future<Map<String,Object>> f:pool.invokeAll(jobs))ids.add(id(f.get(60,TimeUnit.SECONDS)));assertEquals(1,ids.size());
        }finally{pool.shutdownNow();}
    }
    @Test public void rollbackIncludesSequenceAndDetails(){
        long before=jdbc.queryForObject("SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'",Long.class),count=jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class);
        assertThrows(IllegalStateException.class,()->flows.create(UUID.randomUUID().toString(),1L,"test","broken",id->{jdbc.update("UPDATE pro_workorder SET design_no='rollback' WHERE workorder_id=?",id);throw new IllegalStateException("synthetic failure");}));
        assertEquals(before,jdbc.queryForObject("SELECT current_value FROM pro_workorder_serial_sequence WHERE sequence_key='ORDER'",Long.class).longValue());assertEquals(count,jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder",Long.class).longValue());
    }
    @Test public void versionConflictAndNullPatch(){
        long id=id(orders.create(request()));Map<String,Object> patch=map("operationId",UUID.randomUUID().toString(),"expectedDataVersion",0,"productionSheet",map("quantity",null,"designNo",null));orders.update(id,patch);
        Map<String,Object> latest=orders.detail(id);assertEquals(false,latest.get("quantitySpecified"));assertNull(((Map<?,?>)latest.get("productionSheet")).get("designNo"));assertEquals("TEST-CLIENT",((Map<?,?>)latest.get("productionSheet")).get("clientCode"));
        patch.put("operationId",UUID.randomUUID().toString());fail(409,()->orders.update(id,patch));
    }
    @Test public void financialPermissionsNoDerivedTotals(){
        long id=id(orders.create(request()));Map<String,Object> patch=map("operationId",UUID.randomUUID().toString(),"expectedFinanceVersion",0,"fields",map("unitPrice","1.2345","amount","29.00","paidAmount","0","currencyCode","USD"));orders.updateFinance(id,patch);orders.updateFinance(id,patch);
        Map<String,Object> finance=orders.finance(id);assertEquals("1.2345",finance.get("unitPrice"));assertEquals("29.00",finance.get("amount"));assertNull(finance.get("amountWithSampleFreight"));assertEquals(0L,flows.detail(id).getVersion().longValue());
        login(902001,"mes:pro:workorder:query","mes:pro:workorder:list");fail(403,()->orders.finance(id));fail(403,()->orders.updateFinance(id,patch));assertFalse(orders.detail(id).containsKey("finance"));
        for(Object row:(List<?>)orders.page(Collections.singletonMap("serialNo",(String)orders.detail(id).get("serialNo"))).get("rows"))assertFalse(((Map<?,?>)row).containsKey("finance"));
    }
    @Test public void internalBatchSharesArtworkButCannotBecomeCustomerOrder() throws Exception {
        long root=id(orders.create(request())), child=id(orders.create(request()));
        art.upload(root,UUID.randomUUID().toString(),null,image("root.png"));
        jdbc.update("UPDATE pro_workorder SET parent_id=?,quantity=5,status='FINISHED' WHERE workorder_id=?",root,child);
        jdbc.update("UPDATE badge_order_flow SET flow_status='CLOSED' WHERE workorder_id=?",child);
        com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper mapper=context.getBean(com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper.class);
        mapper.requireUnsplitOrderForEdit(root);
        jdbc.update("INSERT INTO mes_partial_rework_batch(workorder_id,root_order_id,batch_code,quantity,state) VALUES(?,?,?,12,'SPLIT')",root,root,"B-"+root);
        jdbc.update("INSERT INTO mes_partial_rework_batch(workorder_id,root_order_id,parent_order_id,batch_code,quantity,state) VALUES(?,?,?, ?,5,'MERGED')",child,root,root,"B-"+child);
        fail(409,()->mapper.requireUnsplitOrderForEdit(root));
        fail(409,()->mapper.requireUnsplitOrderForEdit(child));
        Map<String,Object> detail=orders.detail(child);
        assertEquals(true,detail.get("partialChild"));
        assertEquals(root,((Number)detail.get("rootOrderId")).longValue());
        assertEquals(orders.detail(root).get("artworks"),detail.get("artworks"));
        assertEquals(detail.get("artworks"),orders.productionSheet(child).get("artworks"));
        long artworkId=((Number)art.queueArtworkList(child).get(0).get("artworkId")).longValue();
        assertEquals(art.queueArtwork(root,artworkId,false).path,art.mouldQueueArtwork(child,false).path);
        assertEquals(art.queueArtwork(child,artworkId,true).path,art.mouldQueueArtwork(child,true).path);
        assertFalse(((List<?>)detail.get("permissions")).contains("mes:order:finance:edit"));
        fail(409,()->orders.reorderDraft(child));
        fail(409,()->orders.updateFinance(child,map("operationId",UUID.randomUUID().toString(),"expectedFinanceVersion",0,"fields",map("amount","50"))));
        fail(409,()->orders.update(child,map("operationId",UUID.randomUUID().toString(),"expectedDataVersion",0,"productionSheet",map("quantity","6"))));
        login(902003,"mes:pro:workorder:query","mes:order:print");
        fail(403,()->orders.productionSheet(child));
    }
    @Test public void productionEditNeedsExtraPermissionAndReason(){
        long id=id(orders.create(request()));BadgeFlowOrder f=flows.detail(id);BadgeFlowActionRequest action=new BadgeFlowActionRequest();action.setExpectedVersion(0L);action.setOperationId(UUID.randomUUID().toString());context.getBean(BadgeFlowActionService.class).stageAction(f.getCurrentStageId(),BadgeFlowActionService.Action.RECEIVE_START,action);
        Map<String,Object> patch=map("operationId",UUID.randomUUID().toString(),"expectedDataVersion",0,"productionSheet",map("quantity","25"));login(902001,"mes:pro:workorder:query","mes:pro:workorder:edit");fail(403,()->orders.update(id,patch));login(1,"*:*:*");fail(400,()->orders.update(id,patch));patch.put("reason","人工确认数量调整");orders.update(id,patch);assertEquals(1L,flows.detail(id).getVersion().longValue());
    }
    @Test public void printedHandwrittenFieldsCannotBeSaved(){
        Map<String,Object> req=request();((Map<String,Object>)req.get("productionSheet")).put("firstInspection","not allowed");fail(400,()->orders.create(req));
        ((Map<String,Object>)req.get("productionSheet")).remove("firstInspection");req.put("serialNo","100001");fail(400,()->orders.create(req));
    }
    @Test public void globalServerSearchAndWhitelistedSort(){
        String pattern="search-%-"+UUID.randomUUID();Map<String,Object> req=request();((Map<String,Object>)req.get("productionSheet")).put("designNo",pattern);Map<String,Object> o=orders.create(req);
        Map<String,String> q=new HashMap<>();q.put("designNo",pattern);q.put("pageSize","1");Map<String,Object> p=orders.page(q);assertEquals(1L,((Number)p.get("total")).longValue());assertEquals(id(o),id((Map<String,Object>)((List<?>)p.get("rows")).get(0)));
        q.put("sort","amount");fail(400,()->orders.page(q));q.put("sort","serialNo DESC; DROP TABLE pro_workorder");fail(400,()->orders.page(q));
    }
    @Test public void listsUseFactoryDaysAndExcludeOverdueFromOriginalStatus() {
        Map<String,Object> order = orders.create(request());
        long orderId = id(order);
        String serial = (String)order.get("serialNo");
        Map<String,String> query = new HashMap<>();
        query.put("serialNo", serial);
        jdbc.update("UPDATE pro_workorder SET request_date=DATE_SUB("+WorkshopTime.TODAY+",INTERVAL 3 DAY) WHERE workorder_id=?",orderId);
        for (String state : Arrays.asList("ACTIVE","WAIT_CLOSE","ON_HOLD")) {
            jdbc.update("UPDATE badge_order_flow SET flow_status=? WHERE workorder_id=?",state,orderId);
            query.put("displayStatus","OVERDUE");
            Map<?,?> row = (Map<?,?>)((List<?>)orders.page(query).get("rows")).get(0);
            assertEquals(-3, ((Number)row.get("dueInDays")).intValue());
            assertEquals(state, row.get("displayStatus"));
            Map<?,?> board = flows.board(serial,null,null,"OVERDUE",1,1);
            BadgeFlowOrder item = (BadgeFlowOrder)((List<?>)board.get("rows")).get(0);
            assertEquals(Integer.valueOf(-3), item.getDueInDays());
            assertEquals(state, item.getFlowStatus());
            query.put("displayStatus",state);
            assertEquals(0L,orders.page(query).get("total"));
            assertEquals(0L,flows.board(serial,null,null,state,1,1).get("total"));
        }
        for (String state : Arrays.asList("SHIPPED","CLOSED","CANCELED")) {
            jdbc.update("UPDATE badge_order_flow SET flow_status=? WHERE workorder_id=?",state,orderId);
            query.put("displayStatus","OVERDUE");
            assertEquals(0L,orders.page(query).get("total"));
            assertEquals(0L,flows.board(serial,null,null,"OVERDUE",1,1).get("total"));
            query.put("displayStatus",state);
            assertEquals(1L,orders.page(query).get("total"));
        }
        jdbc.update("UPDATE badge_order_flow SET flow_status='ACTIVE' WHERE workorder_id=?",orderId);
        query.put("displayStatus","ACTIVE");
        jdbc.update("UPDATE pro_workorder SET request_date="+WorkshopTime.TODAY+" WHERE workorder_id=?",orderId);
        Map<?,?> today = (Map<?,?>)((List<?>)orders.page(query).get("rows")).get(0);
        assertEquals(0, ((Number)today.get("dueInDays")).intValue());
        jdbc.update("UPDATE pro_workorder SET request_date=NULL WHERE workorder_id=?",orderId);
        Map<?,?> undated = (Map<?,?>)((List<?>)orders.page(query).get("rows")).get(0);
        assertNull(undated.get("dueInDays"));
        assertEquals(1L,flows.board(serial,null,null,"ACTIVE",1,1).get("total"));
    }

    @Test public void mixedKeywordRanksExactSerialBeforeOtherOrdersSharingThePo() {
        Map<String,Object> first = orders.create(request());
        long firstId = id(first);
        long secondId = id(orders.create(request()));
        String serial = (String)first.get("serialNo");
        // Keep a numeric keyword beyond Long.MAX_VALUE unique across repeated database runs.
        String overflow = String.format(java.util.Locale.ROOT,"9%019d",firstId);
        String po = "PO-" + serial + "-%_!" + overflow;
        jdbc.update("UPDATE pro_workorder SET purchase_order_no=? WHERE workorder_id IN (?,?)",po,firstId,secondId);
        Map<String,String> query = new HashMap<>();
        query.put("keyword", " " + serial + " ");
        query.put("pageSize","1");
        Map<String,Object> page = orders.page(query);
        assertEquals(2L,page.get("total"));
        assertEquals(firstId,id((Map<String,Object>)((List<?>)page.get("rows")).get(0)));
        query.put("pageNum","2");
        assertEquals(secondId,id((Map<String,Object>)((List<?>)orders.page(query).get("rows")).get(0)));
        query.put("keyword",overflow);
        assertEquals(2L,orders.page(query).get("total"));
        jdbc.update("UPDATE pro_workorder SET purchase_order_no=? WHERE workorder_id=?",po.replace("%_!","ABC"),secondId);
        query.put("keyword",serial + "-%_!");
        assertEquals(1L,orders.page(query).get("total"));
    }

    @Test public void selectedCustomerMatchesExactStoredCodesAndFormerNames() {
        String key = "test-" + UUID.randomUUID();
        jdbc.update("INSERT INTO mes_order_dict_item(category_code,zh_name,customer_number,aliases)"
            + " VALUES ('customer',?,?,JSON_ARRAY(?,?,?,?)),('customer',?,?,JSON_ARRAY(?,?,?))",
            key,key+"-id",key+"-old",key+"-other",key+"-other-id",key+"-shared",
            key+"-other",key+"-other-id",key,key+"-id",key+"-shared");
        jdbc.update("INSERT INTO mes_order_dict_item(category_code,zh_name,enabled) VALUES ('customer',?,0)",key+"-old");
        String customerId = jdbc.queryForObject("SELECT id FROM mes_order_dict_item WHERE category_code='customer' AND zh_name=?",String.class,key);
        for (String value : Arrays.asList(key,key+"-id"," "+key+"-old ",key+"-other",key+"-other-id",key+"-shared")) {
            Map<String,Object> data = request();
            ((Map<String,Object>)data.get("productionSheet")).put("clientCode",value);
            orders.create(data);
        }
        Map<String,String> query = new HashMap<>();
        query.put("customerId",customerId);
        query.put("keyword","0009-PO");
        assertEquals(3L,orders.page(query).get("total"));
        query.put("customerId",jdbc.queryForObject("SELECT id FROM mes_order_dict_item WHERE category_code='customer' AND zh_name=?",String.class,key+"-other"));
        assertEquals(2L,orders.page(query).get("total"));
        query.put("customerId",customerId);
        query.put("keyword","unrelated");
        assertEquals(0L,orders.page(query).get("total"));
        jdbc.update("UPDATE mes_order_dict_item SET enabled=0 WHERE id=?",customerId);
        fail(400,()->orders.page(query));
    }

    @Test public void artworkRequiresOrderAndDedicatedPermissions()throws Exception{
        long id=id(orders.create(request())),other=id(orders.create(request()));Map<String,Object> a=art.upload(id,UUID.randomUUID().toString(),"synthetic",image("fixture.png"));long file=((Number)a.get("artworkId")).longValue();
        assertTrue(Files.isRegularFile(art.content(id,file,false,false).path));assertEquals("image/png",art.content(id,file,false,true).mime);fail(404,()->art.content(other,file,false,false));
        login(902002,"mes:pro:workorder:query");fail(403,()->art.content(id,file,false,false));assertTrue(((List<?>)orders.detail(id).get("artworks")).isEmpty());
        login(902003,"mes:order:artwork:read");fail(403,()->art.content(id,file,false,false));login(902002,"mes:pro:workorder:query","mes:order:artwork:read");assertNotNull(art.content(id,file,false,false));fail(403,()->art.content(id,file,true,false));
    }
    @Test public void artworkReplayResumeAndSoftDelete()throws Exception{
        long id=id(orders.create(request()));String op=UUID.randomUUID().toString();MockMultipartFile file=image("fixture.png");Map<String,Object> a=art.upload(id,op,null,file);long fid=((Number)a.get("artworkId")).longValue();
        assertEquals(a.get("artworkId"),art.upload(id,op,null,file).get("artworkId"));jdbc.update("UPDATE pro_workorder_artwork SET status='STAGED' WHERE artwork_id=?",fid);assertEquals(a.get("artworkId"),art.upload(id,op,null,file).get("artworkId"));
        Path path=art.content(id,fid,false,false).path;String remove=UUID.randomUUID().toString();art.remove(id,fid,remove);art.remove(id,fid,remove);assertTrue(Files.exists(path));fail(404,()->art.content(id,fid,false,false));fail(409,()->art.upload(id,op,null,file));
    }
    @Test public void rejectsSpoofedFilesTraversalAndOversize()throws Exception{
        long id=id(orders.create(request()));MockMultipartFile png=image("safe.png"),badName=image("../unsafe.png");byte[] pngBytes=png.getBytes();fail(415,()->art.upload(id,UUID.randomUUID().toString(),null,badName));
        fail(415,()->art.upload(id,UUID.randomUUID().toString(),null,new MockMultipartFile("file","script.png","image/png","<script>bad</script>".getBytes())));
        fail(415,()->art.upload(id,UUID.randomUUID().toString(),null,new MockMultipartFile("file","fake.jpg","image/jpeg",pngBytes)));
        fail(413,()->art.upload(id,UUID.randomUUID().toString(),null,new MockMultipartFile("file","large.png","image/png",new byte[10*1024*1024+1])));
    }
    @Test public void printPermissionAndPrivateStorageBoundary(){
        long id=id(orders.create(request()));login(902002,"mes:pro:workorder:query");fail(403,()->orders.productionSheet(id));
        assertThrows(ServiceException.class,()->new OrderArtworkService(jdbc,context.getBean(OrderAccess.class),context.getBean(PlatformTransactionManager.class),new MockEnvironment().withProperty("forgeflow.order.artwork-dir",System.getProperty("user.dir")+"/uploads")));
    }
    @Test public void retiredFieldsAreNotExposedAndHistoryMetadataRemains() {
        long id=id(orders.create(request()));String source=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO history_order_source(workorder_id,source_sha256,source_sheet,source_row,raw_source,artwork_missing) VALUES (?,?,'synthetic',2,'{}',1)",id,OrderFields.sha(source.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Map<String,Object> detail=orders.detail(id);Map<?,?> info=(Map<?,?>)detail.get("orderInfo"), history=(Map<?,?>)detail.get("historicalProgress");
        assertFalse(info.containsKey("businessProcessNote"));assertFalse(history.containsKey("progressDate"));assertFalse(history.containsKey("progressDetail"));assertNotNull(history.get("artworkMissing"));
        assertEquals("ACTIVE",flows.detail(id).getFlowStatus());
    }

    private long importedOrderWithoutFlow(String productName){
        String code="HIST-"+UUID.randomUUID();jdbc.update("INSERT INTO pro_workorder(workorder_code,workorder_name,order_source,product_id,product_code,product_name,unit_of_measure,ancestors,status,quantity_specified) VALUES (?,?,'HISTORY',10022,'CUSTOM-ORDER',?,'PCS','0','HISTORICAL_UNACTIVATED',0)",code,"synthetic",productName);
        long id=jdbc.queryForObject("SELECT workorder_id FROM pro_workorder WHERE workorder_code=?",Long.class,code);
        jdbc.update("INSERT INTO history_order_source(workorder_id,source_sha256,source_sheet,source_row,raw_source) VALUES (?,?,'synthetic',4,'{}')",id,OrderFields.sha(code.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return id;
    }

    @Test public void importedUnactivatedOrderAllowsAuthorizedEditsWithoutFlow()throws Exception{
        long id=importedOrderWithoutFlow("synthetic");
        assertNull(((Map<?,?>)orders.detail(id).get("productionSheet")).get("quantity"));
        fail(409,()->context.getBean(com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper.class).requireLegacyOrder(id));
        orders.update(id,map("operationId",UUID.randomUUID().toString(),"expectedDataVersion",0,"productionSheet",map("productName","updated"),"orderInfo",map("remark","synthetic remark")));
        orders.updateFinance(id,map("operationId",UUID.randomUUID().toString(),"expectedFinanceVersion",0,"fields",map("amount","12.50")));
        Map<String,Object> uploaded=art.upload(id,UUID.randomUUID().toString(),null,image("fixture.png"));assertTrue(Files.isRegularFile(art.content(id,((Number)uploaded.get("artworkId")).longValue(),false,false).path));
        assertEquals("updated",((Map<?,?>)orders.detail(id).get("productionSheet")).get("productName"));assertEquals("12.50",orders.finance(id).get("amount"));assertEquals(0L,jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow WHERE workorder_id=?",Long.class,id).longValue());
    }

    @Test public void completedFilterAndReorderDraft(){
        Map<String,Object> source=orders.create(request());long sourceId=id(source);String sourceSerial=(String)source.get("serialNo");
        Map<String,String> completed=new HashMap<>();completed.put("displayStatus","COMPLETED");completed.put("serialNo",sourceSerial);
        assertFalse(((List<Map<String,Object>>)orders.page(completed).get("rows")).stream().anyMatch(r->((Number)r.get("workorderId")).longValue()==sourceId));
        fail(409,()->orders.reorderDraft(sourceId));
        jdbc.update("UPDATE pro_workorder SET status='FINISHED' WHERE workorder_id=?",sourceId);
        jdbc.update("UPDATE badge_order_flow SET flow_status='CLOSED' WHERE workorder_id=?",sourceId);
        assertTrue(((List<Map<String,Object>>)orders.page(completed).get("rows")).stream().anyMatch(r->((Number)r.get("workorderId")).longValue()==sourceId));
        Map<String,Object> draft=orders.reorderDraft(sourceId),sheet=(Map<String,Object>)draft.get("sheet");
        assertEquals("续订",sheet.get("businessOrderType"));assertNull(sheet.get("quantity"));assertNull(sheet.get("requestDate"));assertNull(sheet.get("orderDate"));
        assertEquals("0007-A",sheet.get("designNo"));assertEquals(sourceSerial,((Map<String,Object>)draft.get("source")).get("serialNo"));
        Map<String,Object> reorder=request();((Map<String,Object>)reorder.get("productionSheet")).put("businessOrderType","续订");((Map<String,Object>)reorder.get("productionSheet")).put("quantity","30");reorder.put("reorderSourceId",sourceId);
        long newId=id(orders.create(reorder));assertNotEquals(sourceId,newId);
        Map<String,Object> detail=orders.detail(newId);assertEquals(sourceId,((Number)detail.get("reorderSourceId")).longValue());assertEquals(sourceSerial,((Map<String,Object>)detail.get("reorderSource")).get("serialNo"));
        assertEquals(1,((List<?>)orders.detail(sourceId).get("reorders")).size());
        login(902010,"mes:pro:workorder:add");Map<String,Object> unauthorized=request();unauthorized.put("reorderSourceId",sourceId);fail(403,()->orders.create(unauthorized));login(1,"*:*:*");
        login(902011,"mes:pro:workorder:query");
        fail(403,()->orders.reorderDraft(sourceId));
    }

    @Test public void activeFlowTakesPrecedenceOverOldOrderStatus(){
        Map<String,Object> active=orders.create(request());
        long activeId=id(active);
        Map<String,String> completed=new HashMap<>();
        completed.put("displayStatus","COMPLETED");
        completed.put("serialNo",(String)active.get("serialNo"));
        for(String status:Arrays.asList("CONFIRMED","FINISHED","HISTORICAL_UNACTIVATED")){
            jdbc.update("UPDATE pro_workorder SET status=? WHERE workorder_id=?",status,activeId);
            assertEquals(0L,orders.page(completed).get("total"));
            fail(409,()->orders.reorderDraft(activeId));
            Map<String,Object> invalid=request();invalid.put("reorderSourceId",activeId);
            fail(409,()->orders.create(invalid));
        }
    }

    @Test public void historicalAndFinishedOrdersWithoutFlowCanBeReordered(){
        String product="历史产品-"+UUID.randomUUID();
        long original=importedOrderWithoutFlow(product);
        Map<String,String> completed=new HashMap<>();
        completed.put("displayStatus","COMPLETED");
        completed.put("productName",product);
        for(String status:Arrays.asList("HISTORICAL_UNACTIVATED","FINISHED")){
            jdbc.update("UPDATE pro_workorder SET status=? WHERE workorder_id=?",status,original);
            List<Map<String,Object>> rows=(List<Map<String,Object>>)orders.page(completed).get("rows");
            assertEquals(1,rows.size());
            assertEquals(status,rows.get(0).get("displayStatus"));
            assertEquals(product,((Map<?,?>)orders.reorderDraft(original).get("sheet")).get("productName"));
        }
    }

    @Test public void reorderLinksRequireReadAccessToEachRelatedOrder(){
        long original=importedOrderWithoutFlow("历史产品");
        Map<String,Object> reorder=request();reorder.put("reorderSourceId",original);
        long child=id(orders.create(reorder));
        assertEquals(original,orders.detail(child).get("reorderSourceId"));
        assertEquals(1,((List<?>)orders.detail(original).get("reorders")).size());
        long restricted=importedOrderWithoutFlow("无流程关联单");
        jdbc.update("UPDATE pro_workorder SET reorder_source_id=? WHERE workorder_id=?",child,restricted);
        assertEquals(1,((List<?>)orders.detail(child).get("reorders")).size());
        login(902012,"badge:progress:board");
        fail(403,()->orders.detail(original));
        fail(403,()->orders.detail(restricted));
        Map<String,Object> visible=orders.detail(child);
        assertFalse(visible.containsKey("reorderSourceId"));
        assertFalse(visible.containsKey("reorderSource"));
        assertFalse(visible.containsKey("reorders"));
    }


}
