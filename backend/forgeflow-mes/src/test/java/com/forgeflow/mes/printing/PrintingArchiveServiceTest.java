package com.forgeflow.mes.printing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PrintingArchiveServiceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void printingIntentDistinguishesExclusionsAndContradictionsAcrossFields() {
        for (String note : Arrays.asList("不印刷", "免胶印", "不要丝网印刷", "无需 UV 印刷", "取消数码印刷"))
            assertEquals(note, PrintIntent.EXCLUDED, PrintIntent.classify(note));
        for (String note : Arrays.asList("胶印", "UV印刷", "需要 UV 印刷", "offset print", "丝网印刷", "移印", "数码印", "喷印"))
            assertEquals(note, PrintIntent.REQUIRED, PrintIntent.classify(note));
        assertEquals(PrintIntent.REVIEW, PrintIntent.classify("需要胶印", null, "取消印刷"));
        assertEquals(PrintIntent.REVIEW, PrintIntent.classify("仅印样"));
        assertEquals(PrintIntent.REVIEW, PrintIntent.classify("印刷样品待确认"));
        assertEquals(PrintIntent.REQUIRED, PrintIntent.classify("大货印刷取消大货")); // review the phase in dispatch
        assertEquals(PrintIntent.UNSPECIFIED, PrintIntent.classify("待图稿", null, "上色"));
    }

    @Test public void latestOrdersKeepConfirmedOwnersAndListUnassignedOnlyForAllPeople() throws IOException {
        Path root = temp.newFolder("screens").toPath();
        Path index = temp.newFile("index.json").toPath();
        PrintingArchiveService.IndexedFile unmatched = file(root,"DEMO660624-1-丙.ai",false);
        unmatched.designs = Collections.singletonList("781201A01");
        PrintingArchiveService.Index data = new PrintingArchiveService.Index();
        data.files = Arrays.asList(file(root,"DEMO650629-1-丙.ai",false), file(root,"DEMO660629-1-乙代.ai",false),
            file(root,"DEMO660630-2-戊.ai",false), file(root,"DEMO660701-1-丁.ai",true), unmatched);
        Files.write(root.resolve("DEMO660702-1-丁.ai"), new byte[] {1});
        ObjectMapper json = new ObjectMapper();
        json.writeValue(index.toFile(),data);
        Orders orders = new Orders();
        PrintingArchiveService service = new PrintingArchiveService(orders,json,new MockEnvironment()
            .withProperty("forgeflow.printing.screen-root",root.toString()).withProperty("forgeflow.printing.archive-index",index.toString()));

        List<?> bySerial = (List<?>) service.list(null,"780067",1).get("rows");
        assertEquals(2,bySerial.size());
        Map<?,?> operatorB = (Map<?,?>) ((List<?>) service.list(5L,"781203N02",1).get("rows")).get(0);
        assertEquals("戊",operatorB.get("personName"));
        assertEquals(Collections.singletonList("丙"),operatorB.get("otherPeople"));
        assertEquals(2,operatorB.get("sourceCount"));
        assertEquals("MATCHED",operatorB.get("status"));
        Map<?,?> order = (Map<?,?>) ((List<?>) operatorB.get("orders")).get(0);
        assertEquals(Boolean.TRUE,order.get("hasArtwork"));
        assertEquals(2L,order.get("artworkCount"));
        List<?> stale = (List<?>) service.list(null,"DEMO660701",1).get("rows");
        assertTrue(stale.isEmpty());
        assertTrue(((List<?>) service.list(null,"781201A01",1).get("rows")).isEmpty());
        assertTrue(((List<?>) service.list(5L,"780068",1).get("rows")).isEmpty());
        List<?> byUnassignedSerial = (List<?>) service.list(null,"780068",1).get("rows");
        assertEquals(1,byUnassignedSerial.size());
        assertEquals(Boolean.FALSE,((Map<?,?>) byUnassignedSerial.get(0)).get("personKnown"));
        Map<String,Object> all = service.list(null,"",1);
        List<?> allRows = (List<?>) all.get("rows");
        assertEquals("781203N02",((Map<?,?>) allRows.get(0)).get("designNo"));
        assertEquals("781207A01",((Map<?,?>) allRows.get(2)).get("designNo"));
        assertEquals(3,all.get("total"));
        assertTrue(((List<?>) service.list(null,"780069",1).get("rows")).isEmpty());
        assertTrue(((List<?>) service.list(null,"780070",1).get("rows")).isEmpty());

        Map<String,Object> selected = service.listForPeople(PrintingData.selectedPersonIds(null,"3,5,3"),"",1,true);
        assertEquals(2,selected.get("total"));
        List<?> selectedRows = (List<?>) selected.get("rows");
        assertEquals(bySerial,selectedRows);
        assertTrue(((List<?>) service.listForPeople(PrintingData.selectedPersonIds(null,"3,5"),"",2,true).get("rows")).isEmpty());
        assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,
            () -> service.listForPeople(PrintingData.selectedPersonIds(null,"3,99"),"",1,true)).getCode());

        orders.confirmed = true;
        List<?> confirmedColor = (List<?>) service.list(2L,"2432",1).get("rows");
        assertEquals(1,confirmedColor.size());
        Map<?,?> confirmed = (Map<?,?>) confirmedColor.get(0);
        assertEquals("丁",confirmed.get("personName"));
        assertEquals(Boolean.TRUE,confirmed.get("personKnown"));
        assertEquals(0,confirmed.get("sourceCount"));
        assertEquals(confirmedColor,service.listForPeople(PrintingData.selectedPersonIds(null,"2,5"),"2432",1,false).get("rows"));
        assertTrue(((List<?>) service.list(5L,"780067",1).get("rows")).isEmpty());
    }

    @Test public void dispatchKeepsReviewOrderVisibleInBothPassesWithoutWideningOrdinaryArchive() throws IOException {
        Path root = temp.newFolder("shared").toPath();
        Path index = temp.newFile("shared.json").toPath();
        PrintingArchiveService.Index data = new PrintingArchiveService.Index();
        data.files = Collections.singletonList(file(root,"DEMO661123-1-丙.ai",false));
        ObjectMapper json = new ObjectMapper();
        json.writeValue(index.toFile(),data);
        Orders orders = new Orders();
        orders.reviewPair = true;
        PrintingArchiveService service = new PrintingArchiveService(orders,json,new MockEnvironment()
            .withProperty("forgeflow.printing.screen-root",root.toString()).withProperty("forgeflow.printing.archive-index",index.toString()));

        assertEquals(0,service.list(null,"780071",1).get("total"));
        assertEquals(0,service.list(null,"780071",1,true).get("total"));
        Map<?,?> available = (Map<?,?>) ((List<?>) service.dispatchSources(1,true).get("rows")).get(0);
        Map<?,?> all = (Map<?,?>) ((List<?>) service.dispatchSources(1,false).get("rows")).get(0);
        List<?> open = (List<?>) available.get("orders");
        assertEquals(1,open.size());
        assertEquals(71L,((Map<?,?>) open.get(0)).get("workorderId"));
        assertEquals(2,((List<?>) all.get("orders")).size());
        assertEquals(available.get("sourceNames"),all.get("sourceNames"));
    }

    @Test public void explicitlyImportedOldOrderUsesOnlyMatchingValidSources() throws IOException {
        Path root = temp.newFolder("imported").toPath();
        Path index = temp.newFile("imported.json").toPath();
        PrintingArchiveService.IndexedFile imported = file(root,"DEMO661123-1-丙.ai",false);
        imported.importedOrders = Collections.singletonMap("781203N02",66L);
        PrintingArchiveService.IndexedFile stale = file(root,"DEMO661123-2-丁.ai",true);
        stale.importedOrders = imported.importedOrders;
        PrintingArchiveService.Index data = new PrintingArchiveService.Index();
        data.files = Arrays.asList(imported,stale,file(root,"DEMO660701-1-戊.ai",false));
        ObjectMapper json = new ObjectMapper();
        json.writeValue(index.toFile(),data);
        Orders orders = new Orders();
        PrintingArchiveService service = new PrintingArchiveService(orders,json,new MockEnvironment()
            .withProperty("forgeflow.printing.screen-root",root.toString()).withProperty("forgeflow.printing.archive-index",index.toString()));

        List<?> rows = (List<?>) service.list(null,"780066",1).get("rows");
        assertEquals(1,rows.size());
        Map<?,?> row = (Map<?,?>) rows.get(0);
        assertEquals("丙",row.get("personName"));
        assertEquals(Collections.singletonList("DEMO661123-1-丙.ai"),row.get("sourceNames"));
        assertTrue(service.canViewOrderArtwork(66));
        assertTrue(!service.canViewOrderArtwork(65));
        orders.importedRequiresPrinting = false;
        assertTrue(((List<?>) service.list(null,"780066",1).get("rows")).isEmpty());
        assertTrue(!service.canViewOrderArtwork(66));
    }

    @Test public void activityDayIncludesOlderPrintableOrdersWithoutUnprovenArtwork() throws IOException {
        Path root = temp.newFolder("activity").toPath();
        Path index = temp.newFile("activity.json").toPath();
        PrintingArchiveService.Index data = new PrintingArchiveService.Index();
        data.files = Collections.emptyList();
        ObjectMapper json = new ObjectMapper();
        json.writeValue(index.toFile(),data);
        Orders orders = new Orders();
        PrintingArchiveService service = new PrintingArchiveService(orders,json,new MockEnvironment()
            .withProperty("forgeflow.printing.screen-root",root.toString()).withProperty("forgeflow.printing.archive-index",index.toString()));

        assertEquals(0,service.list(null,"780066",1,true).get("total"));
        Set<Long> allPeople = Collections.emptySet();
        Map<String,Object> filtered = service.listForPeople(allPeople,"",1,true,"2026-11-23");
        assertEquals(2,filtered.get("total"));
        List<?> rows = (List<?>) filtered.get("rows");
        Map<?,?> order = (Map<?,?>) ((List<?>) ((Map<?,?>) rows.get(1)).get("orders")).get(0);
        assertEquals("780066",order.get("serialNo"));
        assertEquals("2026-11-11",order.get("orderUploadedOn"));
        assertEquals("2026-11-23",order.get("orderModifiedOn"));
        assertEquals(Boolean.FALSE,order.get("hasArtwork"));
        assertTrue(((List<?>) service.listForPeople(allPeople,"",2,true,"2026-11-23").get("rows")).isEmpty());
        assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,
            () -> service.listForPeople(allPeople,"",1,true,"2026-02-30")).getCode());
    }

    private PrintingArchiveService.IndexedFile file(Path root,String name,boolean stale) throws IOException {
        Path file = Files.write(root.resolve(name),new byte[] {1});
        PrintingArchiveService.IndexedFile indexed = new PrintingArchiveService.IndexedFile();
        indexed.relativePath = name;
        indexed.size = stale ? 5 : Files.size(file);
        indexed.modifiedMillis = Files.getLastModifiedTime(file).toMillis();
        indexed.designs = Collections.singletonList("781203N02");
        return indexed;
    }

    private static class Orders extends JdbcTemplate {
        boolean confirmed;
        boolean reviewPair;
        boolean importedRequiresPrinting = true;

        @Override public <T> T queryForObject(String sql,Class<T> type,Object... args) {
            return type.cast(0);
        }

        @Override public <T> List<T> queryForList(String sql,Class<T> type,Object... args) {
            assertTrue(sql.contains("active=1 AND person_id IN"));
            List<T> names = new ArrayList<>();
            for (Object arg : args) {
                if (Long.valueOf(2L).equals(arg)) names.add(type.cast("丁"));
                if (Long.valueOf(3L).equals(arg)) names.add(type.cast("丙"));
                if (Long.valueOf(5L).equals(arg)) names.add(type.cast("戊"));
            }
            return names;
        }

        @Override public List<Map<String,Object>> queryForList(String sql) {
            if (sql.startsWith("SELECT person_name,aliases FROM mes_print_person")) {
                Map<String,Object> person = new HashMap<>();
                person.put("person_name", "戊");
                person.put("aliases", "乙代");
                return Collections.singletonList(person);
            }
            assertTrue(sql.contains("w.order_date=(SELECT MAX(latest.order_date)"));
            List<Map<String,Object>> rows=new ArrayList<>();
            if (reviewPair) {
                Map<String,Object> ambiguous = order("781203N02","780071",71L);
                ambiguous.put("remark","不印刷，改做胶印");
                rows.add(ambiguous);
                if (!sql.contains("NOT EXISTS(SELECT 1 FROM mes_print_assignment pa")) rows.add(order("781203N02","780067",67L));
                return rows;
            }
            rows.add(order("781203N02","780067",67L));
            rows.add(order("781207A01","780068",68L));
            rows.add(order("781207A02","780069",69L));
            rows.add(order("781207A03","780070",70L));
            return rows;
        }

        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            if (sql.startsWith("SELECT w.workorder_id")) {
                if (sql.contains(PrintingData.ORDER_ACTIVITY_FILTER)) {
                    assertEquals(Arrays.asList("2026-11-23","2026-11-23"),Arrays.asList(args));
                    boolean latest = sql.contains("WHERE " + PrintingData.LATEST_MAIN_ORDER);
                    Map<String,Object> row = latest ? order("781203N02","780067",67L) : order("781203N02","780066",66L);
                    row.put("orderUploadedOn",latest ? "2026-11-23" : "2026-11-11");
                    row.put("orderModifiedOn","2026-11-23");
                    row.put("remark","印刷");
                    return Collections.singletonList(row);
                }
                assertEquals(66L,args[0]);
                Map<String,Object> row = order("781203N02","780066",66L);
                row.put("remark",importedRequiresPrinting ? "印刷" : "无需印刷");
                return Collections.singletonList(row);
            }
            if (sql.startsWith("SELECT process_requirements")) {
                assertEquals("781203N02",args[1]);
                return Collections.singletonList(Collections.singletonMap("remark",importedRequiresPrinting ? "印刷" : "无需印刷"));
            }
            if (!confirmed) return Collections.emptyList();
            assertTrue(sql.contains("t.color_display LIKE"));
            Map<String,Object> assignment = new HashMap<>();
            assignment.put("workorderId",67L); assignment.put("personId",2L); assignment.put("personName","丁");
            assignment.put("colorMatch", "%2432%".equals(args[0]) ? 1 : 0);
            return Collections.singletonList(assignment);
        }

        private Map<String,Object> order(String design,String serial,long id) {
            Map<String,Object> order=new HashMap<>();
            order.put("workorderId",id);
            order.put("designNo",design); order.put("serialNo",serial); order.put("orderNo","SYNTHETIC"+serial);
            order.put("artworkCount",2L);
            order.put("remark", id == 67L ? "UV印刷" : id == 68L ? "丝印" : id == 69L ? "无需印刷" : "仿珐琅");
            return order;
        }
    }
}
