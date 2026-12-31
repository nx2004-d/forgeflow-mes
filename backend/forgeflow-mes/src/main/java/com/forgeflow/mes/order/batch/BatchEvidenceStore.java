package com.forgeflow.mes.order.batch;

import com.forgeflow.common.config.ForgeflowConfig;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.OrderFields;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/** Batch evidence is private and entirely separate from design-artwork attachments. */
@Service
public class BatchEvidenceStore {
    private final String configured;
    public BatchEvidenceStore(Environment environment){configured=environment.getProperty("forgeflow.batch.evidence-dir","");}
    public String save(String uploadId,byte[] bytes,String mime) {
        String key="uploads/"+uploadId+("image/png".equals(mime)?".png":".jpg");
        Path target=path(key);
        try {
            Files.createDirectories(target.getParent());
            if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)) {
                if(!OrderFields.sha(Files.readAllBytes(target)).equals(OrderFields.sha(bytes)))throw new ServiceException("证据文件编号与内容不一致",409);
                return key;
            }
            Path temporary=Files.createTempFile(target.getParent(),".batch-",".part");
            try {
                Files.write(temporary,bytes);
                try{Files.setPosixFilePermissions(temporary,PosixFilePermissions.fromString("rw-------"));}catch(UnsupportedOperationException ignored){}
                try{Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE);}catch(AtomicMoveNotSupportedException ex){Files.move(temporary,target);}
            }finally{Files.deleteIfExists(temporary);}
            return key;
        }catch(IOException ex){throw new ServiceException("证据文件暂存失败，请保留原操作编号重试",503);}
    }
    public byte[] read(String key) {
        try{return Files.readAllBytes(path(key));}catch(IOException ex){throw new ServiceException("工序证据文件暂不可读",503);}
    }
    public Path path(String key) {
        if(key==null||!key.matches("uploads/[0-9a-f-]{36}\\.(jpg|png)"))throw new ServiceException("证据路径无效",400);
        Path root=root(),target=root.resolve(key).normalize();
        if(!target.startsWith(root))throw new ServiceException("证据路径无效",400);
        noLinks(target);return target;
    }
    private Path root() {
        if(configured.isEmpty())throw new ServiceException("请配置独立的私有工序证据目录",503);
        Path root=Paths.get(configured).toAbsolutePath().normalize();
        Path cwd=Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        Path temporary=Paths.get(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();
        String profile=ForgeflowConfig.getProfile();
        if(!Paths.get(configured).isAbsolute()||root.startsWith(cwd)||cwd.startsWith(root)||root.startsWith(temporary))
            throw new ServiceException("证据目录必须独立于源码与临时目录",503);
        if(profile!=null&&!profile.isEmpty()) {
            Path publicRoot=Paths.get(profile).toAbsolutePath().normalize();
            if(root.startsWith(publicRoot)||publicRoot.startsWith(root))throw new ServiceException("工序证据不能存放在公开上传目录",503);
        }
        noLinks(root);
        try{Files.createDirectories(root);}catch(IOException ex){throw new ServiceException("工序证据目录不可用",503);}
        return root;
    }
    private void noLinks(Path path){for(Path parent=path;parent!=null;parent=parent.getParent())if(Files.isSymbolicLink(parent))throw new ServiceException("证据路径不能含符号链接",503);}
}
