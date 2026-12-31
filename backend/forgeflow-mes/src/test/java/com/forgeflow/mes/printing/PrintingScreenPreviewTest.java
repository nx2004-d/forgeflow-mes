package com.forgeflow.mes.printing;

import static org.junit.Assert.*;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PrintingScreenPreviewTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();

    @Test
    public void parseExactColorAndRefuseCompetingTitles() {
        PrintingScreenPreview.Title black = PrintingScreenPreview.exactTitle("970101N02-black 2c");
        assertEquals("970101N02", black.designNo);
        assertEquals("BLACK 2 C", black.colorKey);
        assertEquals("271 50%", PrintingScreenPreview.exactTitle("970102G01-271 50%").colorKey);
        assertEquals("2432", PrintingScreenPreview.exactTitle("970103F02-2432").colorKey);
        assertNull(PrintingScreenPreview.exactTitle("970103F02-2432/721"));
        assertNull(PrintingScreenPreview.exactTitle("DEMO260104-1-甲"));
        assertNull(PrintingScreenPreview.documentTitle("970103F02-2432\n970103F02-721", null));
        assertNull(PrintingScreenPreview.documentTitle("图样来源 970101N02\n970103F02-2432", null));
        assertNull(PrintingScreenPreview.documentTitle("970101N02-White", black));
    }

    @Test
    public void previewAiVectorWithoutInferringColorAndPreserveOriginal() throws Exception {
        Path input = directory.newFile("DEMO260104-1-甲.ai").toPath();
        writeVector(input, null);
        String before = PrintingData.sha256(Files.readAllBytes(input));
        Path temp = directory.getRoot().toPath();
        PrintingScreenPreview.Metadata metadata = PrintingScreenPreview.inspect(input, input.getFileName().toString(), temp);
        assertEquals("PDF", metadata.kind);
        assertEquals(1, metadata.pages);
        assertNull(metadata.title);

        Path preview = directory.newFile("preview.png").toPath();
        PrintingScreenPreview.render(input, metadata.kind, 1, preview);
        BufferedImage image = ImageIO.read(preview.toFile());
        assertTrue(image.getColorModel().hasAlpha());
        assertEquals(0, image.getRGB(0,0) >>> 24);
        assertEquals(0xff000000, image.getRGB(image.getWidth() / 2, image.getHeight() / 2));
        assertEquals(before, PrintingData.sha256(Files.readAllBytes(input)));
    }

    @Test
    public void readTitleTextAndKeepUnsupportedFormatForOriginalDownload() throws Exception {
        Path input = directory.newFile("DEMO260104-1-甲.pdf").toPath();
        writeVector(input, "970103F02-2432");
        Path temp = directory.getRoot().toPath();
        PrintingScreenPreview.Metadata metadata = PrintingScreenPreview.inspect(input, input.getFileName().toString(), temp);
        assertEquals("970103F02", metadata.title.designNo);
        assertEquals("2432", metadata.title.colorKey);
        assertNull(PrintingScreenPreview.inspect(input, "970103F02-721.pdf", temp).title);

        Path cdr = directory.newFile("970103F02-2432.cdr").toPath();
        Files.write(cdr, new byte[]{1, 2, 3});
        PrintingScreenPreview.Metadata unsupported = PrintingScreenPreview.inspect(cdr, cdr.getFileName().toString(), temp);
        assertEquals("ORIGINAL", unsupported.kind);
        assertEquals(0, unsupported.pages);
        assertNull(unsupported.title);
    }

    private static void writeVector(Path output, String title) throws Exception {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(100, 100));
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.addRect(25, 25, 50, 50);
                content.fill();
                if (title != null) {
                    content.beginText();
                    content.setFont(PDType1Font.HELVETICA, 8);
                    content.newLineAtOffset(1, 90);
                    content.showText(title);
                    content.endText();
                }
            }
            document.save(output.toFile());
        }
    }
}
