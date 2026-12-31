package com.forgeflow;

import com.bstek.ureport.definition.ReportDefinition;
import com.bstek.ureport.export.ReportRender;
import com.bstek.ureport.export.pdf.PdfProducer;
import com.bstek.ureport.model.Report;
import com.bstek.ureport.parser.ReportParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.Test;
import org.springframework.context.support.ClassPathXmlApplicationContext;

import static org.junit.Assert.assertTrue;

public class UReportPdfTest {
    @Test
    public void exportsChineseTextWithAnEmbeddedFont() throws Exception {
        String xml = "<ureport><cell expand='None' name='A1' col='1' row='1'>"
                + "<simple-value>测试工单123</simple-value>"
                + "<cell-style font-family='宋体' font-size='12' align='center' valign='middle'/>"
                + "</cell><row row-number='1' height='36'/><column col-number='1' width='180'/>"
                + "<paper type='A4' orientation='portrait' paging-mode='fitpage'/></ureport>";
        try (ClassPathXmlApplicationContext context = new ClassPathXmlApplicationContext(
                "ureport-core-context.xml", "ureport-font-context.xml")) {
            ReportDefinition definition = new ReportParser().parse(
                    new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "sample.ureport.xml");
            ReportRender render = context.getBean(ReportRender.class);
            render.rebuildReportDefinition(definition);
            Report report = render.render(definition, new HashMap<>());
            ByteArrayOutputStream pdf = new ByteArrayOutputStream();
            new PdfProducer().produce(report, pdf);
            try (PDDocument document = PDDocument.load(pdf.toByteArray())) {
                assertTrue(new PDFTextStripper().getText(document).contains("测试工单123"));
                org.apache.pdfbox.pdmodel.PDResources resources = document.getPage(0).getResources();
                assertTrue(resources.getFont(resources.getFontNames().iterator().next()).isEmbedded());
            }
        }
    }
}
