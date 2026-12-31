package com.forgeflow.mes.badge;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import org.junit.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.Assert.*;

public class BadgeOrderFlowTest {
    @Test public void stableQrAndLegacyOrderNoParameter() {
        assertEquals("https://example.test/scan/upload?orderNo=WO001",
            BadgeOrderFlowService.qrPayload("https://example.test/","WO001"));
        assertEquals(BadgeOrderFlowService.qrPayload("https://example.test","WO001"),
            BadgeOrderFlowService.qrPayload("https://example.test","WO001"));
        assertTrue(BadgeOrderFlowService.qrPayload("https://example.test","工单 01").contains("%E5%B7%A5"));
    }
    @Test public void lanChangeUsesLiveAddressForNewAndReprintedCodesWithoutRewritingOldPayloads() throws Exception {
        java.nio.file.Path file=java.nio.file.Files.createTempFile("scan-base-",".txt");
        try {
            String old="http://10.253.78.21:8082", next="http://10.253.78.22:8082";
            org.springframework.mock.env.MockEnvironment env=new org.springframework.mock.env.MockEnvironment()
                .withProperty("forgeflow.flow.allow-private-http","true").withProperty("forgeflow.flow.scan-base-url",old)
                .withProperty("forgeflow.flow.scan-base-file",file.toString());
            BadgeOrderFlowService service=new BadgeOrderFlowService(null,null,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(),env,null);
            java.nio.file.Files.write(file,old.getBytes("UTF-8"));
            String stored=BadgeOrderFlowService.qrPayload(service.currentScanBase(),"TEST 01",true);
            java.nio.file.Files.write(file,next.getBytes("UTF-8"));
            assertEquals(next,service.currentScanBase());
            assertEquals(next+"/scan/upload?orderNo=TEST+01",service.printPayload("TEST 01",stored));
            assertEquals(old+"/scan/upload?orderNo=TEST+01",stored);
            assertNull(service.printPayload("LEGACY",null));
            for(String invalid:new String[]{"","http://example.test:8082","https://example.test","http://10.2.3.4:99999"}) {
                java.nio.file.Files.write(file,invalid.getBytes("UTF-8"));
                assertThrows(ServiceException.class,()->service.printPayload("TEST 01",stored));
            }
        } finally {java.nio.file.Files.deleteIfExists(file);}
    }

    private BadgeOrderFlowService reader(MockEnvironment env, String stored) {
        BadgeOrderFlowMapper readOnly=new BadgeOrderFlowMapper(null) {
            @Override public BadgeFlowOrder byOrder(Long id) {
                BadgeFlowOrder row=new BadgeFlowOrder();
                row.setOrderNo("TEST 01");
                row.setQrPayload(stored);
                return row;
            }
            @Override public java.util.List<BadgeFlowOrder.Stage> stages(Long flowId) {
                return java.util.Collections.emptyList();
            }
        };
        return new BadgeOrderFlowService(readOnly,null,new DataSourceTransactionManager(),env,null);
    }

    @Test public void stableOriginFollowsAnAddressChangeButOrdinaryModeKeepsStoredCodes() {
        String stored="http://10.253.78.21:8082/scan/upload?orderNo=TEST+01";
        MockEnvironment env=new MockEnvironment().withProperty("forgeflow.flow.scan-base-url","https://ordinary.example.test")
            .withProperty("forgeflow.flow.allow-private-http","true");
        BadgeOrderFlowService ordinary=reader(env,stored);
        assertEquals(stored,ordinary.detail(1L).getQrPayload());
        env.withProperty("forgeflow.flow.scan-base-file","missing-old-address.txt");
        for(String origin:new String[]{"https://plant.example.test","https://new.example.test:8443"}) {
            env.withProperty("FORGEFLOW_STABLE_SCAN_BASE_URL",origin+"/");
            BadgeOrderFlowService service=reader(env,stored);
            assertEquals(origin,service.currentScanBase());
            assertEquals(origin+"/scan/upload?orderNo=TEST+01",service.detail(1L).getQrPayload());
            assertEquals(origin+"/scan/upload?orderNo=NEW",BadgeOrderFlowService.qrPayload(service.currentScanBase(),"NEW"));
            assertNull(service.printPayload("LEGACY",null));
        }
        assertEquals(stored,ordinary.detail(1L).getQrPayload());
    }

    @Test public void invalidStableOriginCannotFallBackToAPreviousQrOrPrivateHttp() {
        MockEnvironment env=new MockEnvironment().withProperty("forgeflow.flow.scan-base-url","https://old.example.test")
            .withProperty("forgeflow.flow.allow-private-http","true");
        for(String invalid:new String[]{"http://10.1.2.3:8082","https://example.test:65536",
                "https://example.test/extra","https://example.test?old","https://user@example.test"}) {
            env.withProperty("FORGEFLOW_STABLE_SCAN_BASE_URL",invalid);
            BadgeOrderFlowService service=reader(env,"https://old.example.test/scan/upload?orderNo=TEST+01");
            assertThrows(ServiceException.class,service::currentScanBase);
            BadgeFlowOrder order=service.detail(1L);
            assertNull(order.getQrPayload());
            assertNotNull(order.getQrWarning());
        }
    }

    @Test public void invalidConfigurationFailsClosed() {
        for(String url:new String[]{"","http://example.test","https://user:pass@example.test",
                "https://example.test/path","https://example.test?token=x","https://example.test#x",
                "http://8.8.8.8","http://172.15.0.1","http://172.32.0.1","http://127.0.0.1",
                "http://192.0.2.44","http://10.0.0.256","http://10.253.78.21/path",
                "http://user@10.253.78.21"}) {
            assertThrows(ServiceException.class,()->BadgeOrderFlowService.qrPayload(url,"WO001",true));
        }
    }
    @Test public void privateIpv4HttpScanAddressesAreAccepted() {
        for(String url:new String[]{"http://10.253.78.21:8082", "http://10.0.0.1", "http://172.16.0.1", "http://172.31.255.255"})
            assertEquals(url+"/scan/upload?orderNo=WO001", BadgeOrderFlowService.qrPayload(url,"WO001",true));
        assertThrows(ServiceException.class,()->BadgeOrderFlowService.qrPayload("http://10.253.78.21:8082","WO001"));
    }
    @Test public void operationIdsAreValidatedAndCanonical() {
        assertEquals("abcdef01-2345-6789-abcd-012345678901",
            BadgeOrderFlowService.normalizeOperation("ABCDEF01-2345-6789-ABCD-012345678901"));
        assertThrows(ServiceException.class,()->BadgeOrderFlowService.normalizeOperation("1-2-3-4-5"));
        assertThrows(ServiceException.class,()->BadgeOrderFlowService.normalizeOperation(null));
    }
}
