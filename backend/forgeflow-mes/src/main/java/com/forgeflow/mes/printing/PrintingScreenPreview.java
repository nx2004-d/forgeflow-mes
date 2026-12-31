package com.forgeflow.mes.printing;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

final class PrintingScreenPreview {
    private static final String DESIGN = "\\d{6}[A-Z]\\d{2}[A-Z]{0,3}";
    private static final Pattern DESIGN_TOKEN = Pattern.compile(
        "(?<![A-Z0-9])" + DESIGN + "(?![A-Z0-9])", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE = Pattern.compile(
        "^(" + DESIGN + ")\\s*[-_—–]\\s*(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COLOR = Pattern.compile(
        "^(?:PANTONE\\s+)?(?:"
        + "(?:COOL|WARM)\\s+GR[AE]Y\\s+\\d{1,2}(?:\\s*[CU])?"
        + "|(?:BLACK|WHITE)(?:\\s+\\d{1,2})?(?:\\s*[CU])?"
        + "|(?:RED|BLUE|YELLOW|GREEN|ORANGE|PURPLE|PINK|GR[AE]Y|CYAN|MAGENTA|GOLD|SILVER)"
        + "|\\d{1,5}(?:\\s*[CU])?"
        + "|(?:白色?|黑色?|红色?|蓝色?|黄色?|绿色?|橙色?|紫色?|灰色?|金色?|银色?|夜光(?:色|绿|蓝)?))"
        + "(?:\\s+\\d{1,3}\\s*[%％])?$", Pattern.CASE_INSENSITIVE);
    private static final int PREVIEW_LONG_EDGE = 1800;
    private static final int MAX_PAGES = 200;
    private static final long MAX_RASTER_PIXELS = 48_000_000L;

    static final class Title {
        final String designNo;
        final String colorKey;

        Title(String designNo, String colorKey) {
            this.designNo = designNo;
            this.colorKey = colorKey;
        }
    }

    static final class Metadata {
        final String kind;
        final int pages;
        final Title title;

        Metadata(String kind, int pages, Title title) {
            this.kind = kind;
            this.pages = pages;
            this.title = title;
        }
    }

    private PrintingScreenPreview() {}

    static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean supported(String extension) {
        return "png".equals(extension) || "jpg".equals(extension) || "jpeg".equals(extension)
            || "pdf".equals(extension) || "ai".equals(extension) || "eps".equals(extension)
            || "tif".equals(extension) || "tiff".equals(extension) || "cdr".equals(extension)
            || "psd".equals(extension) || "svg".equals(extension) || "webp".equals(extension)
            || "bmp".equals(extension);
    }

    static Metadata inspect(Path path, String name, Path temporaryDirectory) throws IOException {
        String extension = extension(name);
        Title fileTitle = exactTitle(name.substring(0, name.lastIndexOf('.')));
        if (("pdf".equals(extension) || "ai".equals(extension)) && isPdf(path)) {
            try (PDDocument doc = openPdf(path, temporaryDirectory)) {
                int pages = doc.getNumberOfPages();
                if (doc.isEncrypted() || pages <= 0 || pages > MAX_PAGES) {
                    return new Metadata("ORIGINAL", 0, null);
                }
                if (pages != 1) return new Metadata("PDF", pages, null);
                CappedText writer = new CappedText();
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setSortByPosition(true);
                stripper.writeText(doc, writer);
                Title title = writer.truncated ? null : documentTitle(writer.buffer.toString(), fileTitle);
                return new Metadata("PDF", pages, title);
            } catch (IOException | RuntimeException ex) {
                return new Metadata("ORIGINAL", 0, null);
            }
        }
        if ("png".equals(extension) || "jpg".equals(extension) || "jpeg".equals(extension)
                || "bmp".equals(extension)) {
            try (ImageInputStream input = ImageIO.createImageInputStream(path.toFile())) {
                ImageReader reader = reader(input);
                try {
                    sizeRaster(reader);
                    return new Metadata("RASTER", 1, fileTitle);
                } finally {
                    reader.dispose();
                }
            } catch (IOException | RuntimeException ex) {
                return new Metadata("ORIGINAL", 0, null);
            }
        }
        // These formats remain available as attachments and never enter a browser interpreter.
        return new Metadata("ORIGINAL", 0, null);
    }

    static Title exactTitle(String title) {
        Matcher label = TITLE.matcher(title.trim());
        if (!label.matches()) return null;
        String color = label.group(2).trim();
        if (!COLOR.matcher(color).matches()) return null;
        return new Title(label.group(1).toUpperCase(Locale.ROOT), PrintingData.colorKey(color));
    }

    static Title documentTitle(String text, Title filename) {
        String design = null;
        Matcher designs = DESIGN_TOKEN.matcher(text);
        while (designs.find()) {
            String found = designs.group().toUpperCase(Locale.ROOT);
            if (design != null && !found.equals(design) || filename != null && !found.equals(filename.designNo)) {
                return null;
            }
            design = found;
        }

        Title selected = filename;
        for (String line : text.split("\\R")) {
            Title title = exactTitle(line);
            if (title == null) continue;
            if (selected != null && (!title.designNo.equals(selected.designNo)
                    || !title.colorKey.equals(selected.colorKey))) {
                return null;
            }
            selected = title;
        }
        return selected;
    }

    static void render(Path source, String kind, int page, Path target) throws IOException {
        BufferedImage image = "PDF".equals(kind) ? paintPdf(source, page, target.getParent()) : readRaster(source);
        if (!ImageIO.write(image, "png", target.toFile())) throw new IOException("No PNG encoder");
    }

    private static BufferedImage paintPdf(Path source, int page, Path temporaryDirectory) throws IOException {
        try (PDDocument doc = openPdf(source, temporaryDirectory)) {
            PDRectangle box = doc.getPage(page - 1).getCropBox();
            float largestSide = Math.max(box.getWidth(), box.getHeight());
            if (!Float.isFinite(largestSide) || largestSide <= 0
                    || box.getWidth() <= 0 || box.getHeight() <= 0) {
                throw new IOException("Invalid PDF page area");
            }
            PDFRenderer renderer = new PDFRenderer(doc);
            renderer.setSubsamplingAllowed(true);
            return renderer.renderImage(page - 1, Math.min(4f, PREVIEW_LONG_EDGE / largestSide), ImageType.ARGB);
        }
    }

    private static PDDocument openPdf(Path file, Path temporaryDirectory) throws IOException {
        MemoryUsageSetting memory = MemoryUsageSetting.setupMixed(8L * 1024 * 1024, 192L * 1024 * 1024);
        memory.setTempDir(temporaryDirectory.toFile());
        return PDDocument.load(file.toFile(), memory);
    }

    private static boolean isPdf(Path path) throws IOException {
        byte[] header = new byte[1024];
        int total = 0;
        try (InputStream stream = Files.newInputStream(path)) {
            while (total < header.length) {
                int count = stream.read(header, total, header.length - total);
                if (count < 0) break;
                total += count;
            }
        }
        return new String(header, 0, total, StandardCharsets.US_ASCII).contains("%PDF-");
    }

    private static ImageReader reader(ImageInputStream input) throws IOException {
        if (input == null) throw new IOException("Image input unavailable");
        Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) throw new IOException("Unknown raster format");
        ImageReader reader = readers.next();
        reader.setInput(input, true, true);
        return reader;
    }

    private static int sizeRaster(ImageReader reader) throws IOException {
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (width <= 0 || height <= 0 || (long) width * height > MAX_RASTER_PIXELS) {
            throw new IOException("Raster dimensions exceed limit");
        }
        return Math.max(width, height);
    }

    private static BufferedImage readRaster(Path path) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(path.toFile())) {
            ImageReader reader = reader(input);
            try {
                int largestSide = sizeRaster(reader);
                BufferedImage source = reader.read(0);
                if (largestSide <= PREVIEW_LONG_EDGE) return source;
                double scale = (double) PREVIEW_LONG_EDGE / largestSide;
                BufferedImage result = new BufferedImage(Math.max(1, (int) Math.round(source.getWidth() * scale)),
                    Math.max(1, (int) Math.round(source.getHeight() * scale)), BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = result.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    graphics.drawImage(source, 0, 0, result.getWidth(), result.getHeight(), null);
                } finally {
                    graphics.dispose();
                }
                return result;
            } finally {
                reader.dispose();
            }
        }
    }

    private static final class CappedText extends Writer {
        private final StringBuilder buffer = new StringBuilder();
        private boolean truncated;

        @Override
        public void write(char[] source, int offset, int length) {
            int retained = Math.min(length, 4096 - buffer.length());
            if (retained > 0) buffer.append(source, offset, retained);
            if (retained < length) truncated = true;
        }

        @Override public void flush() {}
        @Override public void close() {}
    }
}
