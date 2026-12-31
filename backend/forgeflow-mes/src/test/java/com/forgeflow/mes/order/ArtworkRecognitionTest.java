package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import org.junit.Assume;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import static org.junit.Assert.*;

public class ArtworkRecognitionTest {
    private final ObjectMapper json=new ObjectMapper();
    private ObjectNode response(String status,String output) {
        ObjectNode root=json.createObjectNode();root.put("status",status);
        root.putArray("output").addObject().putArray("content").addObject().put("type","output_text").put("text",output);
        return root;
    }
    @Test public void acceptsOnlyValidKnownFields() throws Exception {
        Map<String,Object> result=ArtworkRecognitionService.extract(response("completed","{\"designNo\":\"A123\",\"quantity\":\"100\",\"requestDate\":\"2026-02-30\",\"productName\":null,\"extra\":\"bad\"}"));
        assertEquals("A123",result.get("designNo"));assertEquals("100",result.get("quantity"));
        assertFalse(result.containsKey("requestDate"));assertFalse(result.containsKey("productName"));assertFalse(result.containsKey("extra"));
    }
    @Test public void rejectsIncompleteResponse() {
        assertThrows(ServiceException.class,()->ArtworkRecognitionService.extract(response("incomplete","{}")));
    }
    @Test public void requestUsesHighReasoningAndDoesNotStoreResponses() {
        ArtworkRecognitionService service=new ArtworkRecognitionService(null,new MockEnvironment().withProperty("forgeflow.recognition.model","test-model"));
        String model=(String)org.springframework.test.util.ReflectionTestUtils.getField(service,"model");
        ObjectNode request=ArtworkRecognitionService.requestBody(model,new byte[]{1},"image/png");
        assertEquals("test-model",request.path("model").asText());
        assertEquals("high",request.path("reasoning").path("effort").asText());
        assertEquals(8000,request.path("max_output_tokens").asInt());
        assertFalse(request.path("store").asBoolean(true));
    }
    @Test public void liveRecognitionUsesOnlySyntheticImage() throws Exception {
        Assume.assumeTrue("Explicitly enabled live test only", "1".equals(System.getenv("FORGEFLOW_LIVE_RECOGNITION_TEST")));
        MockEnvironment env=new MockEnvironment().withProperty("forgeflow.recognition.api-key-file",System.getenv("FORGEFLOW_TEST_KEY_FILE"))
            .withProperty("forgeflow.recognition.model",System.getenv("FORGEFLOW_TEST_MODEL"))
            .withProperty("forgeflow.recognition.proxy-host",System.getenv("FORGEFLOW_TEST_PROXY_HOST"))
            .withProperty("forgeflow.recognition.proxy-port",System.getenv("FORGEFLOW_TEST_PROXY_PORT"));
        OrderAccess access=new OrderAccess(null,null) { @Override public void permission(String name) {} };
        BufferedImage image=new BufferedImage(1200,350,BufferedImage.TYPE_INT_RGB);Graphics2D g=image.createGraphics();
        g.setColor(Color.WHITE);g.fillRect(0,0,1200,350);g.setColor(Color.BLACK);g.setFont(new Font("Arial",Font.BOLD,48));
        g.drawString("ORDER NO: TEST-12345",35,85);g.drawString("QUANTITY: 100",35,160);g.drawString("PRODUCT: METAL BADGE",35,235);g.dispose();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(image,"png",bytes);
        Map<String,Object> result=new ArtworkRecognitionService(access,env).recognize(new MockMultipartFile("file","synthetic.png","image/png",bytes.toByteArray()));
        assertEquals("TEST-12345",result.get("designNo"));assertEquals("100",result.get("quantity"));
    }
}
