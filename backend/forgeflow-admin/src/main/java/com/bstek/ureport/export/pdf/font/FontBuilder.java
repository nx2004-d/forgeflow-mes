package com.bstek.ureport.export.pdf.font;

import com.lowagie.text.Font;
import com.lowagie.text.pdf.BaseFont;
import java.io.InputStream;
import org.apache.commons.io.IOUtils;
import org.springframework.core.io.ClassPathResource;

/** UReport 2.2.9 bridge. Measure and print all template font aliases with the same OFL font. */
public final class FontBuilder {
    private static final String FONT = "NotoSansSC-Regular.ttf";
    private static final BaseFont PDF_FONT;
    private static final java.awt.Font AWT_FONT;

    static {
        ClassPathResource resource = new ClassPathResource("reports/fonts/" + FONT);
        try (InputStream in = resource.getInputStream()) {
            PDF_FONT = BaseFont.createFont(FONT, BaseFont.IDENTITY_H, BaseFont.EMBEDDED,
                    false, IOUtils.toByteArray(in), null);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
        try (InputStream in = resource.getInputStream()) {
            AWT_FONT = java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, in);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static Font getFont(String name, int size, boolean bold, boolean italic, boolean underline) {
        int style = (bold ? Font.BOLD : 0) | (italic ? Font.ITALIC : 0) | (underline ? Font.UNDERLINE : 0);
        return new Font(PDF_FONT, size, style);
    }

    public static java.awt.Font getAwtFont(String name, int style, float size) {
        return AWT_FONT.deriveFont(style, size);
    }
}
