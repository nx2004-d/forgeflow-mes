package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import javax.imageio.ImageIO;
import static org.junit.Assert.*;

public class OrderImageRecognitionTest {
    private final ObjectMapper json=new ObjectMapper();
    private Map<String,Object> value(String source)throws Exception{return json.readValue(source,Map.class);}
    @Test public void keepsPlusQuantityRawWithoutFillingNumericField()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"review\":[{\"field\":\"quantity\",\"rawValue\":\"150+\",\"value\":\"150\",\"status\":\"recognized\"}],\"regions\":[],\"possibleOmissions\":[]}"),1000,2000,"original");
        assertFalse(((Map<?,?>)result.get("fields")).containsKey("quantity"));
        Map<?,?> review=(Map<?,?>)((List<?>)result.get("review")).get(0);
        assertEquals("150+",review.get("rawValue"));assertEquals("uncertain",review.get("status"));assertNull(review.get("value"));
    }
    @Test public void rejectsInvalidDateAndValueWithoutVisibleOriginal()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"review\":[{\"field\":\"orderDate\",\"rawValue\":\"2026-02-30\",\"value\":\"2026-02-30\",\"status\":\"recognized\"},{\"field\":\"quantity\",\"rawValue\":null,\"value\":\"100\",\"status\":\"recognized\"}]}"),100,200,"hash");
        assertTrue(((Map<?,?>)result.get("fields")).isEmpty());assertEquals(17,((List<?>)result.get("review")).size());
    }
    @Test public void cannotInventYearFromPartialImageDateOrDefault()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"review\":[{\"field\":\"orderDate\",\"rawValue\":\"11/20\",\"value\":\"2026-11-20\",\"status\":\"recognized\"},{\"field\":\"requestDate\",\"rawValue\":\"2026年11月21日\",\"value\":\"2026-11-21\",\"status\":\"recognized\"}]}"),100,200,"hash");
        Map<?,?> fields=(Map<?,?>)result.get("fields");assertFalse(fields.containsKey("orderDate"));assertEquals("2026-11-21",fields.get("requestDate"));
        Map<?,?> review=(Map<?,?>)((List<?>)result.get("review")).get(0);assertEquals("11/20",review.get("rawValue"));assertEquals("uncertain",review.get("status"));assertNull(review.get("value"));
    }
    @Test public void rejectsDisagreeingOrMultipleImageDates()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"review\":[{\"field\":\"orderDate\",\"rawValue\":\"2026-11-20\",\"value\":\"2026-11-21\",\"status\":\"recognized\"},{\"field\":\"requestDate\",\"rawValue\":\"2026-11-20 / 2026-11-21\",\"value\":\"2026-11-20\",\"status\":\"recognized\"}]}"),100,200,"hash");
        Map<?,?> fields=(Map<?,?>)result.get("fields");assertFalse(fields.containsKey("orderDate"));assertFalse(fields.containsKey("requestDate"));
    }
    @Test public void separatesConfirmedDesignCodeAndKeepsNameOutsideOrderNumber()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"review\":[{\"field\":\"designNo\",\"rawValue\":\"970107K02-Demo Shapes-Blue\",\"value\":\"970107K02-Demo Shapes-Blue\",\"status\":\"recognized\"},{\"field\":\"productName\",\"rawValue\":\"lapel pin\",\"value\":\"lapel pin\",\"status\":\"recognized\"},{\"field\":\"productionInstructions\",\"rawValue\":\"原要求\",\"value\":\"原要求\",\"status\":\"recognized\"}]}"),100,200,"hash");
        Map<?,?> fields=(Map<?,?>)result.get("fields");assertEquals("970107K02",fields.get("designNo"));assertEquals("lapel pin · Demo Shapes-Blue",fields.get("productName"));
        assertEquals("原要求\n图稿名称：Demo Shapes-Blue",fields.get("productionInstructions"));assertEquals("Demo Shapes-Blue",result.get("designName"));
        assertEquals("970107K02-Demo Shapes-Blue",((Map<?,?>)((List<?>)result.get("review")).get(0)).get("rawValue"));
    }
    @Test public void preservesOtherCompoundDesignNumbersWithoutInventingPrefixRules()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"review\":[{\"field\":\"designNo\",\"rawValue\":\"ABC-123-A\",\"value\":\"ABC-123-A\",\"status\":\"recognized\"}]}"),100,200,"hash");
        assertEquals("ABC-123-A",((Map<?,?>)result.get("fields")).get("designNo"));assertNull(result.get("designName"));
    }
    @Test public void mapsNormalizedRectanglesToOriginalPixelsAndFlagsClippedBounds()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"regions\":[{\"x\":100,\"y\":200,\"width\":300,\"height\":400,\"label\":\"正面\",\"kind\":\"FRONT\"},{\"x\":950,\"y\":100,\"width\":100,\"height\":200}] }"),4000,3000,"rawsha");
        List<?> regions=(List<?>)result.get("regions");Map<?,?> first=(Map<?,?>)regions.get(0),second=(Map<?,?>)regions.get(1);
        assertEquals(400,first.get("x"));assertEquals(600,first.get("y"));assertEquals(1200,first.get("width"));assertEquals(1200,first.get("height"));assertEquals(true,second.get("uncertain"));
        assertEquals("rawsha",((Map<?,?>)result.get("image")).get("sha256"));
    }
    @Test public void rejectsWholePageAndMalformedBoxes()throws Exception{
        Map<String,Object> result=OrderImageRecognitionService.sanitize(value("{\"regions\":[{\"x\":0,\"y\":0,\"width\":1000,\"height\":1000},{\"x\":-1,\"y\":3,\"width\":100,\"height\":100}]}"),1000,1000,"hash");
        assertTrue(((List<?>)result.get("regions")).isEmpty());assertFalse(((List<?>)result.get("possibleOmissions")).isEmpty());
    }
    @Test public void consentIsRequiredBeforeAnyDecodeOrNetwork(){
        OrderAccess access=new OrderAccess(null,null){@Override public void permission(String permission){}};
        OrderImageRecognitionService service=new OrderImageRecognitionService(access,null);
        assertThrows(ServiceException.class,()->service.recognize(new MockMultipartFile("file",new byte[]{1}),false));
    }
    @Test public void pngCanonicalizationPreservesSourceBytesAndDimensions()throws Exception{
        ByteArrayOutputStream output=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(8,5,BufferedImage.TYPE_INT_RGB),"png",output);byte[] bytes=output.toByteArray();
        ImageCanonicalizer.ImageData data=ImageCanonicalizer.canonicalize(bytes);assertSame(bytes,data.bytes);assertEquals(8,data.width);assertEquals(5,data.height);
    }
    @Test public void exifSixRotatesDimensionsWithoutChangingStoredSource()throws Exception{
        ByteArrayOutputStream output=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(8,5,BufferedImage.TYPE_INT_RGB),"jpeg",output);byte[] jpeg=output.toByteArray();
        byte[] exif=new byte[]{(byte)255,(byte)225,0,34,'E','x','i','f',0,0,'I','I',42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0};
        ByteArrayOutputStream file=new ByteArrayOutputStream();file.write(jpeg,0,2);file.write(exif);file.write(jpeg,2,jpeg.length-2);byte[] original=file.toByteArray();String hash=OrderFields.sha(original);
        ImageCanonicalizer.ImageData data=ImageCanonicalizer.canonicalize(original);assertEquals(5,data.width);assertEquals(8,data.height);assertEquals(6,data.originalOrientation);assertEquals(hash,OrderFields.sha(original));assertEquals(1,ImageCanonicalizer.orientation(data.bytes));
    }
    @Test public void schemaRequiresRawReviewsAndIndependentRegions(){
        assertTrue(OrderImageRecognitionService.schema().path("properties").has("regions"));assertTrue(OrderImageRecognitionService.schema().path("properties").path("review").path("items").path("properties").has("rawValue"));
    }
}
