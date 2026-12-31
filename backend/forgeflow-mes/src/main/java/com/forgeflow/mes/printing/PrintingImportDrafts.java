package com.forgeflow.mes.printing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.mes.printing.PrintingAllocationParser.Row;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class PrintingImportDrafts {
    private static final long MAX_DRAFT_ID = 1L << 52;
    private final ObjectMapper json;
    private final Path root;

    PrintingImportDrafts(ObjectMapper json, Environment environment) {
        this.json = json;
        Path fallback = Paths.get(System.getProperty("user.home"), ".forgeflow-mes", "private-printing-imports");
        this.root = Paths.get(environment.getProperty("forgeflow.printing.import-draft-dir", fallback.toString())).toAbsolutePath().normalize();
        Path publicUploads = Paths.get(environment.getProperty("forgeflow-mes.profile", fallback.resolveSibling("upload").toString())).toAbsolutePath().normalize();
        if (root.startsWith(publicUploads)) throw new IllegalArgumentException("印刷导入草稿必须保存在附件公开访问目录之外");
    }

    public static class Draft {
        public String filename, hash;
        public long createdBy;
        public List<Row> rows;
    }

    long save(String filename, String hash, long actor, List<Row> rows) {
        long id = draftId(hash);
        Path path = path(id);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            Draft draft = new Draft();
            draft.filename = filename;
            draft.hash = hash;
            draft.createdBy = actor;
            draft.rows = rows;
            try {
                Files.createDirectories(root);
                Path temporary = Files.createTempFile(root, ".draft-", ".tmp");
                try {
                    json.writeValue(temporary.toFile(), draft);
                    try { Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE); }
                    catch (AtomicMoveNotSupportedException ex) { Files.move(temporary, path); }
                } catch (FileAlreadyExistsException sameDraft) {
                    // A concurrent preview wrote the same draft identifier.
                } finally { Files.deleteIfExists(temporary); }
            } catch (IOException ex) { throw PrintingData.error(503, "保存印刷导入草稿失败，请检查草稿目录"); }
        }
        if (!hash.equals(load(id).hash)) throw PrintingData.error(409, "草稿编号冲突，请联系管理员保留源文件");
        return id;
    }

    Draft load(long id) {
        Path path = path(id);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw PrintingData.error(404, "导入草稿不存在，请重新上传");
        try {
            Draft draft = json.readValue(path.toFile(), Draft.class);
            if (draft.hash == null || !draft.hash.matches("[0-9a-f]{64}") || draftId(draft.hash) != id || draft.rows == null) {
                throw new IOException("Invalid draft");
            }
            return draft;
        } catch (IOException ex) { throw PrintingData.error(503, "印刷导入草稿无法读取，请重新核对上传文件"); }
    }

    private Path path(long id) {
        if (id >= 0 || id < -MAX_DRAFT_ID) throw PrintingData.error(404, "导入草稿不存在");
        return root.resolve("import-" + id + ".json");
    }

    private static long draftId(String hash) { return -1L - Long.parseLong(hash.substring(0, 13), 16); }
}
