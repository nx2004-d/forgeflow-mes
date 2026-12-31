package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Searches the existing local artwork index for pattern-only regions. */
@Component
public class PrintingPhotoVisualSearch {
    private final ObjectMapper json;
    private final String python, script, config;
    private final Semaphore slot = new Semaphore(1);

    public PrintingPhotoVisualSearch(Environment environment, ObjectMapper json) {
        this.json = json;
        python = setting(environment, "forgeflow.recognition.matcher-python");
        config = setting(environment, "forgeflow.recognition.index-config");
        script = setting(environment, "forgeflow.printing.photo-visual-script");
    }

    public JsonNode analyze(byte[] image, List<String> designScope) {
        if (!availableFile(python) || !availableFile(script) || !availableFile(config) || !slot.tryAcquire()) return unavailable();
        Path input = null, output = null;
        Process process = null;
        try {
            input = Files.createTempFile("forgeflow-print-visual-", ".json");
            output = Files.createTempFile("forgeflow-print-visual-result-", ".json");
            Map<String,Object> request = new LinkedHashMap<>();
            request.put("imageBase64", Base64.getEncoder().encodeToString(image));
            request.put("candidateDesignNos", designScope == null ? Collections.emptyList() : designScope);
            json.writeValue(input.toFile(), request);
            process = new ProcessBuilder(python, "-B", "-X", "utf8", script, "--config", config)
                .redirectInput(input.toFile()).redirectOutput(output.toFile()).redirectErrorStream(true).start();
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0 || Files.size(output) > 64 * 1024) return unavailable();
            JsonNode response = json.readTree(output.toFile());
            if (response == null || !response.path("regions").isArray()) return unavailable();
            String status = response.path("status").asText();
            return "OK".equals(status) || "NO_MATCH".equals(status) ? response : unavailable();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return unavailable();
        } catch (IOException ex) {
            return unavailable();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            remove(input); remove(output);
            slot.release();
        }
    }

    private JsonNode unavailable() { return json.createObjectNode().put("status", "UNAVAILABLE"); }

    private static String setting(Environment environment, String name) { return environment.getProperty(name, "").trim(); }

    private static boolean availableFile(String value) {
        if (value.isEmpty()) return false;
        try {
            Path path = Paths.get(value);
            return path.isAbsolute() && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
        } catch (InvalidPathException ex) { return false; }
    }

    private static void remove(Path path) {
        if (path != null) try { Files.deleteIfExists(path); } catch (IOException ignored) { }
    }
}
