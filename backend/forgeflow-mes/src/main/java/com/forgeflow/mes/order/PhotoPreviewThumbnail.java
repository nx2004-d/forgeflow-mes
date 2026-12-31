package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

final class PhotoPreviewThumbnail {
    private static final int MAX_SIDE = 640;
    private static final int MAX_BYTES = 200 * 1024;
    private static final float[] QUALITY_LEVELS = {.82f, .70f, .55f, .40f};
    private static final Map<String, byte[]> CACHE = Collections.synchronizedMap(new LinkedHashMap<String, byte[]>(64, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
            return size() > 64;
        }
    });

    private PhotoPreviewThumbnail() {}

    static ResponseEntity<byte[]> response(byte[] original) {
        byte[] thumbnail = from(original);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).contentLength(thumbnail.length)
            .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff").body(thumbnail);
    }

    static byte[] from(byte[] original) {
        String hash = OrderFields.sha(original);
        byte[] existing = CACHE.get(hash);
        if (existing != null) return existing;

        try {
            BufferedImage image = decode(original);
            try {
                for (float quality : QUALITY_LEVELS) {
                    byte[] candidate = encode(image, quality);
                    if (candidate.length <= MAX_BYTES) {
                        CACHE.put(hash, candidate);
                        return candidate;
                    }
                }
            } finally {
                image.flush();
            }
        } catch (IOException ex) {
            throw new ServiceException("缩略图暂不可用，请下载原图查看", 422);
        }
        throw new ServiceException("缩略图暂不可用，请下载原图查看", 422);
    }

    private static BufferedImage decode(byte[] original) throws IOException {
        try (MemoryCacheImageInputStream stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(original))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("Unsupported photo format");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > 40_000_000) {
                    throw new IOException("Photo dimensions out of bounds");
                }
                int sample = (Math.max(width, height) + MAX_SIDE - 1) / MAX_SIDE;
                ImageReadParam params = reader.getDefaultReadParam();
                params.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage decoded = reader.read(0, params);
                return orient(decoded, ImageCanonicalizer.orientation(original));
            } finally {
                reader.dispose();
            }
        }
    }

    private static BufferedImage orient(BufferedImage image, int orientation) {
        int width = image.getWidth();
        int height = image.getHeight();
        boolean rotated = orientation >= 5;
        BufferedImage rgb = new BufferedImage(rotated ? height : width, rotated ? width : height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rgb.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
            AffineTransform transform = ImageCanonicalizer.orientationTransform(orientation, width, height);
            graphics.drawImage(image, transform, null);
            return rgb;
        } finally {
            graphics.dispose();
            image.flush();
        }
    }

    private static byte[] encode(BufferedImage image, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("JPEG writer unavailable");
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(stream);
            ImageWriteParam params = writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            params.setCompressionQuality(quality);
            writer.write(null, new IIOImage(image, null, null), params);
            stream.flush();
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }
}
