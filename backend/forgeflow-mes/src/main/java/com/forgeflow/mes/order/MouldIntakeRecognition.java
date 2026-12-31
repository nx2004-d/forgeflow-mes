package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads printed number candidates locally. Every candidate requires operator confirmation. */
@Service
public class MouldIntakeRecognition {
    private static final long MAX_UPLOAD_SIZE = 10L * 1024 * 1024;
    private static final int MAX_OCR_DIMENSION = 3500;
    private static final int MAX_CANDIDATES = 10;
    private static final Pattern LABELED_NUMBER = Pattern.compile(
        "(?i)(?<![A-Z0-9])(?:订单号|工单号|图号|(?:WORK[ \\t]*ORDER|ORDER|DESIGN)[ \\t]+(?:NO\\.?|NUMBER|ID))"
            + "(?:[ \\t]*[:#][ \\t]*|[ \\t]+)([A-Z0-9][A-Z0-9._/-]{0,63})(?=$|[\\s,;，；。)])"
    );
    private static final Pattern KNOWN_NUMBER = Pattern.compile(
        "(?i)(?<![A-Z0-9])([0-9]{6}[A-Z][0-9]{2}|B[0-9]{5}[A-Z]?)(?![A-Z0-9])"
    );
    private static final Pattern HAS_DIGIT = Pattern.compile("[0-9]");
    private static final Pattern TRAILING_PUNCTUATION = Pattern.compile("[._/-]+$");
    private static final Pattern NAMED_DESIGN = Pattern.compile("^([0-9]{6}[A-Z][0-9]{2})-[A-Z].*");

    private final ObjectMapper json;
    private final String ocrScript;
    private final Semaphore slots = new Semaphore(2);

    public MouldIntakeRecognition(Environment environment, ObjectMapper json) {
        this.json = json;
        ocrScript = environment.getProperty("forgeflow.recognition.ocr-script", "").trim();
    }

    public List<String> recognize(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new ServiceException("请选择刻模照片", 400);
        if (file.getSize() > MAX_UPLOAD_SIZE) throw new ServiceException("照片不能超过10MB", 413);
        if (!slots.tryAcquire()) throw unavailable("本地识别正忙，请重试或手动输入订单号");

        Path photo = null;
        Path output = null;
        Process process = null;
        try {
            Path script = configuredScript();
            ImageCanonicalizer.ImageData image = ImageCanonicalizer.canonicalize(readImage(file));
            photo = Files.createTempFile("forgeflow-mould-photo-", ".png");
            output = Files.createTempFile("forgeflow-mould-ocr-", ".json");
            writeOcrImage(image, photo);
            process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-File", script.toString(), "-ImagePath", photo.toString())
                .redirectOutput(output.toFile()).redirectErrorStream(true).start();
            if (!process.waitFor(16, TimeUnit.SECONDS) || process.exitValue() != 0 || Files.size(output) > 65536) {
                throw unavailable("本地识别未完成，请重试或手动输入订单号");
            }
            String response = new String(Files.readAllBytes(output), Charset.defaultCharset()).trim();
            JsonNode result = json.readTree(response);
            if (result == null || !result.path("text").isTextual()) {
                throw unavailable("本地识别未返回有效结果，请手动输入订单号");
            }
            return extractCandidates(result.path("text").asText());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable("本地识别已中断，请重试或手动输入订单号");
        } catch (IOException ex) {
            throw unavailable("本地识别暂不可用，请手动输入订单号");
        } finally {
            stop(process);
            delete(photo);
            delete(output);
            slots.release();
        }
    }

    private Path configuredScript() {
        if (ocrScript.isEmpty() || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
            throw unavailable("此实例未启用本地照片识别，请手动输入订单号");
        }
        Path script = Paths.get(ocrScript);
        if (!script.isAbsolute() || !Files.isRegularFile(script, LinkOption.NOFOLLOW_LINKS)) {
            throw unavailable("本地识别配置有误，请手动输入订单号");
        }
        return script;
    }

    private static byte[] readImage(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException ex) {
            throw new ServiceException("无法读取照片，请重新选择", 400);
        }
    }

    private static void writeOcrImage(ImageCanonicalizer.ImageData source, Path destination) throws IOException {
        int sample = (Math.max(source.width, source.height) + MAX_OCR_DIMENSION - 1) / MAX_OCR_DIMENSION;
        if (sample == 1) {
            Files.write(destination, source.bytes);
            return;
        }
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(source.bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new ServiceException("无法读取照片，请使用有效的PNG或JPEG", 400);
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                ImageReadParam params = reader.getDefaultReadParam();
                params.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage resized = reader.read(0, params);
                try {
                    if (!ImageIO.write(resized, "png", destination.toFile())) throw new IOException("PNG writer unavailable");
                } finally {
                    resized.flush();
                }
            } finally {
                reader.dispose();
            }
        }
    }

    static List<String> extractCandidates(String text) {
        Set<String> candidates = new LinkedHashSet<>();
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        collect(normalized, LABELED_NUMBER, candidates);
        collect(normalized, KNOWN_NUMBER, candidates);
        return new ArrayList<>(candidates);
    }

    private static void collect(String text, Pattern pattern, Set<String> candidates) {
        Matcher matcher = pattern.matcher(text);
        while (candidates.size() < MAX_CANDIDATES && matcher.find()) {
            String code = TRAILING_PUNCTUATION.matcher(matcher.group(1)).replaceFirst("").toUpperCase(Locale.ROOT);
            code = NAMED_DESIGN.matcher(code).replaceFirst("$1");
            if (HAS_DIGIT.matcher(code).find()) candidates.add(code);
        }
    }

    private static ServiceException unavailable(String message) {
        return new ServiceException(message, 503);
    }

    private static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        boolean interrupted = Thread.interrupted();
        try {
            process.destroyForcibly().waitFor(1, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            interrupted = true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void delete(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            path.toFile().deleteOnExit();
        }
    }
}
