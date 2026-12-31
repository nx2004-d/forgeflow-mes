package com.forgeflow.web.controller.common;

import com.forgeflow.common.config.ForgeflowConfig;
import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.common.utils.file.FileUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Generic files have no order binding. Only their uploader or the administrator can read them. */
@RestController
public class PrivateUploadController
{
    private static final String PREFIX = Constants.RESOURCE_PREFIX + "/upload/";

    @GetMapping(PREFIX + "**")
    public void direct(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        download(request.getServletPath(), response);
    }

    @GetMapping("/common/download/resource")
    public void download(@RequestParam("resource") String resource, HttpServletResponse response) throws IOException
    {
        response.setHeader("Cache-Control", "private, no-store");
        Path file = resolve(Paths.get(ForgeflowConfig.getUploadPath()), resource, SecurityUtils.getUserId());
        if (file == null)
        {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setHeader("X-Content-Type-Options", "nosniff");
        FileUtils.setAttachmentResponseHeader(response, file.getFileName().toString());
        Files.copy(file, response.getOutputStream());
    }

    static Path resolve(Path root, String resource, Long userId) throws IOException
    {
        if (userId == null || !resource.startsWith(PREFIX) || resource.contains("\\")
                || resource.contains(":") || resource.indexOf('\0') >= 0 || !FileUtils.checkAllowDownload(resource))
        {
            return null;
        }
        // Existing files without an owner remain admin-only pending classification.
        String name = resource.substring(PREFIX.length());
        Path scope = SecurityUtils.isAdmin(userId) ? root : root.resolve("user-" + userId);
        Path candidate = root.resolve(name).normalize();
        if (!candidate.startsWith(scope) || !Files.isRegularFile(candidate))
        {
            return null;
        }
        Path real = candidate.toRealPath();
        return real.equals(root.toRealPath().resolve(root.relativize(candidate))) ? real : null;
    }
}
