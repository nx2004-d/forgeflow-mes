package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/** Reads text on the submitted photo with the local Windows OCR worker. */
@Service
public class PrintingPhotoRecognition {
    private static final int MAX_UPLOAD_BYTES = 10 * 1024 * 1024;
    private static final int MAX_OCR_DIMENSION = 3500;
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_DESIGNS = 64;
    private static final int OCR_SECONDS = 16;
    private static final int CACHE_SIZE = 256;
    private static final Pattern DESIGN = Pattern.compile("(?i)(?<![A-Z0-9])(?:"
        + "([0-9]{6})(?:[A-Z]|1<)[0-9]{2,3}|[A-Z][0-9]{2}[ \\t]*[-‐‑–—−][ \\t]*[0-9]{4}|B[0-9]{5}[A-Z]?"
        + ")(?![A-Z0-9])");
    private static final Result UNAVAILABLE = new Result("UNAVAILABLE", Collections.emptyList());

    private final String scriptFile;
    private final ObjectMapper json;
    private final Semaphore processes = new Semaphore(2);
    private final Map<String,Result> completed = new LinkedHashMap<String,Result>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Result> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    public PrintingPhotoRecognition(Environment environment, ObjectMapper json) {
        this.scriptFile = environment.getProperty("forgeflow.recognition.ocr-script", "").trim();
        this.json = json;
    }

    public Result analyze(byte[] bytes, String sha, String mime) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_UPLOAD_BYTES
                || !("image/png".equals(mime) || "image/jpeg".equals(mime)) || !OrderFields.sha(bytes).equals(sha)) {
            return UNAVAILABLE;
        }
        synchronized (completed) {
            Result cached = completed.get(sha);
            if (cached != null) return cached;
        }
        if (!processes.tryAcquire()) return UNAVAILABLE;
        try {
            Result result = recognize(bytes, mime);
            if (result != UNAVAILABLE) {
                synchronized (completed) { completed.put(sha, result); }
            }
            return result;
        } finally {
            processes.release();
        }
    }

    private Result recognize(byte[] bytes, String mime) {
        if (scriptFile.isEmpty() || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
            return UNAVAILABLE;
        }
        Path input = null;
        try {
            Path script = Paths.get(scriptFile);
            if (!script.isAbsolute() || !Files.isRegularFile(script, LinkOption.NOFOLLOW_LINKS)) return UNAVAILABLE;
            ImageCanonicalizer.ImageData image = ImageCanonicalizer.canonicalize(bytes);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(OCR_SECONDS);
            input = Files.createTempFile("forgeflow-printing-photo-", "image/png".equals(mime) ? ".png" : ".jpg");
            writeImage(image, null, input);
            StringBuilder observed = new StringBuilder(readImageText(script, input, deadline));
            // Wide empty spaces between screen blocks can suppress a label in the full-page pass.
            if (Math.max(image.width, image.height) >= 1800 && Math.min(image.width, image.height) >= 600) {
                int tileWidth = (image.width * 58 + 99) / 100;
                int tileHeight = (image.height * 58 + 99) / 100;
                for (int y : new int[] {0, image.height - tileHeight}) {
                    for (int x : new int[] {0, image.width - tileWidth}) {
                        writeImage(image, new Rectangle(x, y, tileWidth, tileHeight), input);
                        observed.append('\n').append(readImageText(script, input, deadline));
                    }
                }
            }
            return extract(observed.toString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return UNAVAILABLE;
        } catch (IOException | ExecutionException | TimeoutException | ServiceException | IllegalArgumentException ex) {
            return UNAVAILABLE;
        } finally {
            if (input != null) {
                try { Files.deleteIfExists(input); }
                catch (IOException ignored) { }
            }
        }
    }

    private String readImageText(Path script, Path input, long deadline)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        if (deadline - System.nanoTime() <= 0) throw new TimeoutException("Local OCR deadline");
        Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
            "-File", script.toString(), "-ImagePath", input.toString()).redirectErrorStream(true).start();
        try {
            process.getOutputStream().close();
            JsonNode data = readJson(run(process, deadline));
            if (data == null || !data.path("text").isTextual()) throw new IOException("Local OCR returned no text field");
            return data.path("text").asText();
        } finally {
            stop(process);
        }
    }

    private static byte[] run(Process process, long deadline)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        try (InputStream stream = process.getInputStream()) {
            FutureTask<byte[]> read = new FutureTask<>(() -> readBounded(stream));
            Thread collector = new Thread(read, "printing-photo-ocr-output");
            collector.setDaemon(true);
            collector.start();
            try {
                byte[] output = read.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (!process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS) || process.exitValue() != 0) {
                    throw new IOException("Local OCR did not finish successfully");
                }
                return output;
            } finally {
                stop(process);
            }
        }
    }

    private static byte[] readBounded(InputStream stream) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            if (response.size() + count > MAX_RESPONSE_BYTES) throw new IOException("Local OCR output exceeded limit");
            response.write(buffer, 0, count);
        }
        return response.toByteArray();
    }

    private JsonNode readJson(byte[] bytes) throws IOException {
        try {
            return json.readTree(bytes);
        } catch (IOException ex) {
            Charset nativeCharset = Charset.defaultCharset();
            if (nativeCharset.equals(StandardCharsets.UTF_8)) throw ex;
            return json.readTree(new String(bytes, nativeCharset).trim());
        }
    }

    private static void writeImage(ImageCanonicalizer.ImageData source, Rectangle region, Path target) throws IOException {
        int longest = region == null ? Math.max(source.width, source.height) : Math.max(region.width, region.height);
        int sample = (longest + MAX_OCR_DIMENSION - 1) / MAX_OCR_DIMENSION;
        if (region == null && sample == 1) {
            Files.write(target, source.bytes);
            return;
        }
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(source.bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException("Local OCR image reader unavailable");
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                ImageReadParam params = reader.getDefaultReadParam();
                if (region != null) params.setSourceRegion(region);
                params.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage image = reader.read(0, params);
                try {
                    if (!ImageIO.write(image, "png", target.toFile())) throw new IOException("PNG writer unavailable");
                } finally {
                    image.flush();
                }
            } finally {
                reader.dispose();
            }
        }
    }

    static Result extract(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        Set<String> tokens = new LinkedHashSet<>();
        Matcher matcher = DESIGN.matcher(normalized);
        while (matcher.find()) {
            if (matcher.group(1) != null && !calendarDate(matcher.group(1))) continue;
            String graph = matcher.group().replaceAll("[ \\t]", "").replaceAll("[‐‑–—−]", "-").toUpperCase(Locale.ROOT);
            // Windows OCR sometimes separates the straight shaft and diagonals of K in AI outline labels.
            if (matcher.group(1) != null && graph.startsWith("1<", 6)) graph = graph.substring(0, 6) + "K" + graph.substring(8);
            tokens.add(graph);
            if (tokens.size() > MAX_DESIGNS) return UNAVAILABLE;
        }
        return new Result(tokens.isEmpty() ? "NO_MATCH" : "OK", new ArrayList<>(tokens));
    }

    private static boolean calendarDate(String value) {
        try {
            LocalDate.of(2000 + Integer.parseInt(value.substring(0, 2)), Integer.parseInt(value.substring(2, 4)),
                Integer.parseInt(value.substring(4, 6)));
            return true;
        } catch (DateTimeException ex) {
            return false;
        }
    }

    private static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        boolean interrupted = Thread.interrupted();
        try { process.destroyForcibly().waitFor(1, TimeUnit.SECONDS); }
        catch (InterruptedException ex) { interrupted = true; }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
    }

    public static final class Result {
        public final String status;
        public final List<String> designNos;

        private Result(String status, List<String> designNos) {
            this.status = status;
            this.designNos = Collections.unmodifiableList(designNos);
        }
    }
}
