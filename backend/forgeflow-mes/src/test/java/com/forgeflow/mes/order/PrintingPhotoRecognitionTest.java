package com.forgeflow.mes.order;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assume.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import javax.imageio.ImageIO;
import org.junit.Test;
import org.springframework.mock.env.MockEnvironment;

public class PrintingPhotoRecognitionTest {
    @Test public void readsDistinctDesignsInPhotoOrder() {
        PrintingPhotoRecognition.Result result = PrintingPhotoRecognition.extract(
            "781203n02-black 2c\n781208F02-2432/721/7593/4625\n７８１２０３Ｎ０２\nS12 – 2106-white b12345A");
        assertEquals("OK", result.status);
        assertEquals(Arrays.asList("781203N02", "781208F02", "S12-2106", "B12345A"), result.designNos);
    }

    @Test public void doesNotInferDesignsFromPercentagesDatesPartsOrPartialCodes() {
        PrintingPhotoRecognition.Result result = PrintingPhotoRecognition.extract(
            "271 50% 663 50% 781204 781204 N02 PREFIX781203N02 781203N02XYZ 781203NO2 S12 一 2106 780231A01");
        assertEquals("NO_MATCH", result.status);
        assertEquals(Collections.emptyList(), result.designNos);
    }

    @Test public void readsSplitKOnlyAtTheLetterOfAnOtherwiseValidDatedDesign() {
        PrintingPhotoRecognition.Result result = PrintingPhotoRecognition.extract(
            "7812051<01-1815 7812051<01-7563 781205K01-7580 7813321<01 PREFIX7812051<01 781205<01");
        assertEquals("OK", result.status);
        assertEquals(Collections.singletonList("781205K01"), result.designNos);
    }

    @Test public void tooManyDifferentDesignsRequiresReviewWithoutPartialList() {
        StringBuilder text = new StringBuilder();
        for (int index = 100; index < 165; index++) text.append("781203N").append(index).append('\n');
        PrintingPhotoRecognition.Result result = PrintingPhotoRecognition.extract(text.toString());
        assertEquals("UNAVAILABLE", result.status);
        assertEquals(Collections.emptyList(), result.designNos);
    }

    @Test public void missingConfigurationAndInvalidPhotoDigestAreUnavailable() {
        PrintingPhotoRecognition recognition = new PrintingPhotoRecognition(new MockEnvironment(), new ObjectMapper());
        byte[] bytes = {1, 2, 3};
        assertEquals("UNAVAILABLE", recognition.analyze(bytes, OrderFields.sha(bytes), "image/png").status);
        assertEquals("UNAVAILABLE", recognition.analyze(bytes, "invalid", "image/png").status);
    }

    @Test public void realWindowsProbeRecognizesSeveralLabelsAndCachesPhoto() throws IOException {
        String script = System.getenv("FORGEFLOW_PRINTING_TEST_OCR_SCRIPT");
        assumeTrue("Requires an explicitly configured local Windows OCR script", script != null && !script.isEmpty());
        PrintingPhotoRecognition recognition = new PrintingPhotoRecognition(
            new MockEnvironment().withProperty("forgeflow.recognition.ocr-script", script), new ObjectMapper());
        byte[] image = fixture();
        String hash = OrderFields.sha(image);
        PrintingPhotoRecognition.Result result = recognition.analyze(image, hash, "image/png");
        assertEquals("OK", result.status);
        assertEquals(Arrays.asList("781203N02", "781208F02", "S12-2106"), result.designNos);
        assertSame(result, recognition.analyze(image, hash, "image/png"));
    }

    private static byte[] fixture() throws IOException {
        BufferedImage photo = new BufferedImage(1500, 540, BufferedImage.TYPE_INT_RGB);
        Graphics2D drawing = photo.createGraphics();
        try {
            drawing.setColor(Color.WHITE);
            drawing.fillRect(0, 0, photo.getWidth(), photo.getHeight());
            drawing.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            drawing.setColor(Color.BLACK);
            drawing.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 65));
            drawing.drawString("781203N02-black 2c", 64, 120);
            drawing.drawString("781208F02-2432 / 721", 64, 270);
            drawing.drawString("S12-2106-white", 64, 420);
        } finally {
            drawing.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try { ImageIO.write(photo, "png", output); }
        finally { photo.flush(); }
        return output.toByteArray();
    }
}
