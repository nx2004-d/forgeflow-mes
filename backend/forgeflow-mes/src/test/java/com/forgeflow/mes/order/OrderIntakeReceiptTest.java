package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.springframework.mock.web.MockMultipartFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static com.forgeflow.mes.order.ExecutionRegistry.map;

public class OrderIntakeReceiptTest {
    @Rule public final TemporaryFolder folder=new TemporaryFolder();

    private static byte[] xlsx(String rel,boolean large) throws IOException {
        ByteArrayOutputStream raw=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(raw)) {
            part(zip,"[Content_Types].xml","<Types><Override PartName=\"/xl/workbook.xml\" "+
                "ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/></Types>");
            part(zip,"xl/workbook.xml","<workbook><sheets><sheet name=\"开单\"/></sheets></workbook>");
            part(zip,"xl/worksheets/sheet1.xml","<worksheet/>");
            if(rel!=null) part(zip,"_rels/.rels",rel);
            if(large) {
                zip.setLevel(Deflater.NO_COMPRESSION);
                zip.putNextEntry(new ZipEntry("xl/media/test.png"));
                zip.write(new byte[OrderIntakeWorkbook.PART]);
                zip.closeEntry();
            }
        }
        return raw.toByteArray();
    }
    private static void part(ZipOutputStream zip,String name,String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
    private static void rejects(int code,Runnable step) {
        assertEquals(Integer.valueOf(code),assertThrows(ServiceException.class,step::run).getCode());
    }

    @Test public void noPartialOrWrongWorkbookIsPublished() throws IOException {
        Path target=folder.getRoot().toPath().resolve("original.xlsx");
        OrderIntakeWorkbook store=new OrderIntakeWorkbook();
        byte[] data=xlsx(null,false);
        String digest=OrderFields.sha(data);
        MockMultipartFile file=new MockMultipartFile("file",data);
        rejects(400,()->store.store(target,7,OrderFields.sha(new byte[]{1}),"开单",1,1,file));
        rejects(415,()->store.store(target,7,digest,"其他",1,1,file));
        rejects(400,()->store.store(target,7,digest,"开单",1,2,file));
        rejects(409,()->store.store(target,8,digest,"开单",2,2,file));
        for(String rel:Arrays.asList("<Relationship TargetMode=\"External\"/>","<!DOCTYPE x><x/>")){
            byte[] invalid=xlsx(rel,false);
            rejects(415,()->store.store(target,7,OrderFields.sha(invalid),"开单",1,1,new MockMultipartFile("file",invalid)));
        }
        assertFalse(Files.exists(target));
        assertEquals(data.length,store.store(target,7,digest,"开单",1,1,file));
        assertEquals(data.length,store.store(target,7,digest,"开单",1,1,file));
        Files.write(target,new byte[]{7});
        rejects(503,()->store.store(target,7,digest,"开单",1,1,file));
        assertArrayEquals(new byte[]{7},Files.readAllBytes(target));
    }

    @Test public void eightMegabytePartsAreReassembledForOneActorOnly() throws IOException {
        Path target=folder.getRoot().toPath().resolve("large.xlsx");
        OrderIntakeWorkbook store=new OrderIntakeWorkbook();
        byte[] data=xlsx(null,true);
        String digest=OrderFields.sha(data);
        MockMultipartFile first=new MockMultipartFile("file",Arrays.copyOf(data,OrderIntakeWorkbook.PART));
        MockMultipartFile last=new MockMultipartFile("file",Arrays.copyOfRange(data,OrderIntakeWorkbook.PART,data.length));
        assertEquals(0,store.store(target,7,digest,"开单",1,2,first));
        rejects(409,()->store.store(target,8,digest,"开单",2,2,last));
        assertFalse(Files.exists(target));
        assertEquals(data.length,store.store(target,7,digest,"开单",2,2,last));
        assertArrayEquals(data,Files.readAllBytes(target));
    }

    @Test public void crossVolumeCopyNeverPublishesAPartialFileOrReplacesAnExistingOne() throws IOException {
        Path area=folder.newFolder("store").toPath();
        Path target=area.resolve("source.xlsx");
        byte[] data=xlsx(null,false);
        Path original=Files.write(folder.newFile("source.xlsx").toPath(),data);
        String digest=OrderFields.sha(data);
        assertThrows(IOException.class,()->OrderIntakeWorkbook.copyAndPublish(original,target,"bad-digest"));
        assertFalse(Files.exists(target));
        assertArrayEquals(new String[0],area.toFile().list());
        OrderIntakeWorkbook.copyAndPublish(original,target,digest);
        assertArrayEquals(data,Files.readAllBytes(target));
        Files.write(target,new byte[]{9});
        OrderIntakeWorkbook.copyAndPublish(original,target,digest);
        assertArrayEquals(new byte[]{9},Files.readAllBytes(target));
        assertArrayEquals(data,Files.readAllBytes(original));
        assertArrayEquals(new String[]{"source.xlsx"},area.toFile().list());
    }

    @Test public void downloadUsesTheCheckedFileAndRejectsAlteredOrAbsentOriginals() throws IOException {
        byte[] data=xlsx(null,false);
        String digest=OrderFields.sha(data);
        Path target=Files.write(folder.newFile("verified.xlsx").toPath(),data);
        try(InputStream in=OrderIntakeWorkbook.verifiedOriginal(target,data.length,digest)) {
            byte[] actual=new byte[data.length];
            new DataInputStream(in).readFully(actual);
            assertEquals(-1,in.read());
            assertArrayEquals(data,actual);
        }
        assertThrows(IOException.class,()->OrderIntakeWorkbook.verifiedOriginal(target,data.length-1,digest));
        data[0]^=1;
        Files.write(target,data);
        assertThrows(IOException.class,()->OrderIntakeWorkbook.verifiedOriginal(target,data.length,digest));
        Files.delete(target);
        assertThrows(IOException.class,()->OrderIntakeWorkbook.verifiedOriginal(target,data.length,digest));
    }

    @Test public void concurrentPublishersReuseOneOriginal() throws Exception {
        Path area=folder.newFolder("store").toPath();
        Path target=area.resolve("source.xlsx");
        byte[] data=xlsx(null,false);
        String digest=OrderFields.sha(data);
        CyclicBarrier start=new CyclicBarrier(2);
        Callable<Long> publish=()->{
            start.await(10,TimeUnit.SECONDS);
            return new OrderIntakeWorkbook().store(target,7,digest,"开单",1,1,new MockMultipartFile("file",data));
        };
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try {
            Future<Long> left=workers.submit(publish),right=workers.submit(publish);
            assertEquals((long)data.length,left.get(15,TimeUnit.SECONDS).longValue());
            assertEquals((long)data.length,right.get(15,TimeUnit.SECONDS).longValue());
        } finally { workers.shutdownNow(); }
        assertArrayEquals(new String[]{"source.xlsx"},area.toFile().list());
        assertArrayEquals(data,Files.readAllBytes(target));
    }

    @Test public void differencesPreserveNumericPrecisionAndMatchOnlyTheSameArtwork() {
        String digest=OrderFields.sha(new byte[]{1}),other=OrderFields.sha(new byte[]{2});
        Map<String,Object> row=map("quantity_specified",true,"quantity","120.00","request_date","2027-01-06","design_no","SYNTH-A");
        Map<String,Object> sheet=map("quantity",120,"requestDate","2027-01-06","designNo","SYNTH-A");
        ExecutionPlan same=new ExecutionPlan(map("productionSheet",sheet,"execution",map("artworkSha256",digest)));
        assertFalse(same.differences(row,digest).contains("数量"));
        sheet.put("quantity",130);
        sheet.put("requestDate","2027-02-06");
        ExecutionPlan changed=new ExecutionPlan(map("productionSheet",sheet,"execution",map("artworkSha256",other)));
        assertEquals("数量、交期、图稿需核对",changed.differences(row,digest));
        assertNotEquals(same.proposalHash(null),changed.proposalHash(null));
        ExecutionPlan omitted=new ExecutionPlan(map("productionSheet",sheet));
        assertEquals(omitted.proposalHash(other),changed.proposalHash(null));
        assertNotEquals(omitted.proposalHash(digest),changed.proposalHash(null));
    }
}
