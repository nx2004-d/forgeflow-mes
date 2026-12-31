package com.forgeflow.mes.printing;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

import static org.junit.Assert.*;

public class PrintingAllocationParserTest {
    private final PrintingAllocationParser parser = new PrintingAllocationParser();

    @Test public void excelPreservesColorsAndSeparatesProductionInstructions() throws Exception {
        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("分配");
            row(sheet, 0, "派送人员", "日期", "图号", "色号", "备注");
            row(sheet, 1, "丙", "06.29", "991209N02", "black 2c", "戊转丙全部更新");
            row(sheet, 2, "甲", "06.22", "991218N01 991216F02-2432/721/7593/4625");
            row(sheet, 3, "乙", "8.19", "991219G01-271 50%/663 50%");
            row(sheet, 4, "丙", "7.25", "991220E01-不打样直接大货-丙印");
            row(sheet, 5, "丙", "11.7", "991211S01-991227-续订-----没做，用原来网版");
            row(sheet, 6, "甲", "7.28", "991206F01-续订991214F01-下件-7403（减稀）");
            row(sheet, 7, "戊", "8.25", "991215G02-补印4755 60% 991207D01-续订-补印白991207D01-续订-补印246");
            row(sheet, 8, "丁", "8.26", "991217K01-3415 3435");
            row(sheet, 9, "丙", "7.6", "991212S02-A-663 50% 991212S02-B-705");
            row(sheet, 10, "甲", "9.12", "991225G01-天蓝夜光/透明");
            row(sheet, 11, "丁", "7.14", "991213Y01-647(边线)");
            List<PrintingAllocationParser.Row> result = parser.parse("allocation.xlsx", bytes(workbook));
            assertEquals(15, result.size());
            PrintingAllocationParser.Row transferred = result.get(0);
            assertEquals("6-29", transferred.sourceDate);
            assertEquals("06.29", transferred.sourceDateRaw);
            assertEquals("戊", transferred.transferFrom);
            assertEquals("丙", transferred.transferTo);
            assertEquals("丙", transferred.personName);
            assertEquals("REWORK", transferred.type);
            assertEquals(Arrays.asList("black 2c"), transferred.colors);
            assertTrue(transferred.raw.contains("戊转丙全部更新"));
            assertEquals(Arrays.asList("2432", "721", "7593", "4625"), result.get(2).colors);
            assertEquals(Arrays.asList("271 50%", "663 50%"), result.get(3).colors);
            assertTrue(result.get(4).directBulk);
            assertNull(result.get(4).type);
            assertEquals("991227", result.get(5).relatedDesignNo);
            assertNotNull(result.get(5).reviewReason);
            assertEquals("991214F01", result.get(6).relatedDesignNo);
            assertEquals("下件", result.get(6).part);
            assertEquals(Arrays.asList("7403"), result.get(6).colors);
            assertEquals("REPRINT", result.get(7).type);
            assertEquals(Arrays.asList("4755 60%"), result.get(7).colors);
            assertEquals(Arrays.asList("白"), result.get(8).colors);
            assertEquals(Arrays.asList("246"), result.get(9).colors);
            assertEquals(Arrays.asList("3415", "3435"), result.get(10).colors);
            assertEquals("A", result.get(11).productVersion);
            assertEquals("B", result.get(12).productVersion);
            assertEquals(Arrays.asList("天蓝夜光", "透明"), result.get(13).colors);
            assertEquals(Arrays.asList("647"), result.get(14).colors);
            assertEquals("边线", result.get(14).position);
        }
    }

    @Test public void legacyWorkbookUsesMergedContextAndRealDates() throws Exception {
        try (Workbook workbook = new HSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("历史");
            row(sheet, 0, "人员", "日期", "图号", "印刷色号", "批次", "位置");
            Row first = row(sheet, 1, "甲", "", "991216F02", "Warm Gray 6", "2026-A1", "眼白");
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.createDataFormat().getFormat("yyyy-mm-dd"));
            Cell date = first.getCell(1);
            Calendar calendar = Calendar.getInstance();
            calendar.clear();
            calendar.set(2026, Calendar.JUNE, 22);
            date.setCellValue(calendar);
            date.setCellStyle(dateStyle);
            row(sheet, 2, "", "", "991219G01", "White / Black");
            sheet.addMergedRegion(new CellRangeAddress(1, 2, 0, 0));
            sheet.addMergedRegion(new CellRangeAddress(1, 2, 1, 1));
            List<PrintingAllocationParser.Row> result = parser.parse("history.xls", bytes(workbook));
            assertEquals(2, result.size());
            assertEquals("2026-06-22", result.get(0).sourceDate);
            assertEquals("2026-06-22", result.get(1).sourceDate);
            assertEquals("甲", result.get(1).personName);
            assertEquals("2026-A1", result.get(0).batch);
            assertEquals("眼白", result.get(0).position);
            assertEquals(Arrays.asList("Warm Gray 6"), result.get(0).colors);
            assertEquals(Arrays.asList("White", "Black"), result.get(1).colors);
        }
    }

    @Test public void positionBasedPdfKeepsEachOwnerWithTheCorrectRow() throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                pdfText(stream, 130, 701, "991216F02-2432/721/7593/4625");
                pdfText(stream, 180, 680, "991219G01-271 50%/663 50%");
                pdfText(stream, 80, 680, "8.19");
                pdfText(stream, 20, 680, "Bing");
                pdfText(stream, 80, 700, "6.22");
                pdfText(stream, 20, 700, "Alice");
                pdfText(stream, 130, 650, "991209N02-black 2c");
            }
            document.addPage(new PDPage());
            document.save(output);
            List<PrintingAllocationParser.Row> result = parser.parse("allocation.pdf", output.toByteArray());
            assertEquals(4, result.size());
            assertEquals("Alice", result.get(0).personName);
            assertEquals(Arrays.asList("2432", "721", "7593", "4625"), result.get(0).colors);
            assertEquals("Bing", result.get(1).personName);
            assertEquals(Arrays.asList("271 50%", "663 50%"), result.get(1).colors);
            assertNull(result.get(2).personName);
            assertNotNull(result.get(2).reviewReason);
            assertTrue(result.get(3).reviewReason.contains("没有可提取的文字"));
            assertEquals("PDF 第2页", result.get(3).sourceLocation);
        }
    }

    @Test public void ambiguousStructuredRowsRemainReviewable() throws Exception {
        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet();
            row(sheet, 0, "人员", "日期", "图号", "色号");
            row(sheet, 1, "甲", "2.30", "991219G01 991216F02", "721");
            row(sheet, 2, "甲", "6.22", "字有点糊");
            List<PrintingAllocationParser.Row> result = parser.parse("allocation.xlsx", bytes(workbook));
            assertEquals(3, result.size());
            assertNull(result.get(0).sourceDate);
            assertTrue(result.get(0).reviewReason.contains("多个图号"));
            assertTrue(result.get(1).colors.isEmpty());
            assertNull(result.get(2).designNo);
            assertNotNull(result.get(2).reviewReason);
        }
    }

    private static Row row(Sheet sheet, int rowNumber, String... values) {
        Row row = sheet.createRow(rowNumber);
        for (int i = 0; i < values.length; i++) row.createCell(i).setCellValue(values[i]);
        return row;
    }

    private static byte[] bytes(Workbook workbook) throws Exception {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            workbook.write(output);
            return output.toByteArray();
        }
    }

    private static void pdfText(PDPageContentStream stream, float x, float y, String text) throws Exception {
        stream.beginText();
        stream.setFont(PDType1Font.HELVETICA, 12);
        stream.newLineAtOffset(x, y);
        stream.showText(text);
        stream.endText();
    }
}
