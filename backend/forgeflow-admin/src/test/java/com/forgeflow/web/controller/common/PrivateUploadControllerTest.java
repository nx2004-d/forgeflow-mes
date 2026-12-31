package com.forgeflow.web.controller.common;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class PrivateUploadControllerTest
{
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void genericFilesArePrivateAndLegacyFilesNeedClassification() throws Exception
    {
        Path root = tmp.newFolder("upload").toPath();
        Path owner = Files.createDirectory(root.resolve("user-25"));
        Path image = Files.createFile(owner.resolve("a.png"));
        Path old = Files.createFile(root.resolve("old.jpg"));
        String url = "/profile/upload/user-25/a.png";
        assertEquals(image.toRealPath(), PrivateUploadController.resolve(root, url, 25L));
        assertEquals(image.toRealPath(), PrivateUploadController.resolve(root, url, 1L));
        assertNull(PrivateUploadController.resolve(root, url, null));
        assertNull(PrivateUploadController.resolve(root, url, 2L));
        assertNull(PrivateUploadController.resolve(root, "/profile/upload/old.jpg", 25L));
        assertEquals(old.toRealPath(), PrivateUploadController.resolve(root, "/profile/upload/old.jpg", 1L));
        assertNull(PrivateUploadController.resolve(root, "/profile/upload/user-25/../old.jpg", 25L));
        assertNull(PrivateUploadController.resolve(root, "/profile/avatar/old.jpg", 1L));
    }
}
