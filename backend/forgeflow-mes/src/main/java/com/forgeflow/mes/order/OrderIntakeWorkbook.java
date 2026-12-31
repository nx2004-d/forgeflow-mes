package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.web.multipart.MultipartFile;
import javax.xml.stream.*;
import java.io.*;
import java.nio.file.*;
import java.nio.channels.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** The existing 10 MB multipart limit remains in force. Assemble at most one private draft per actor. */
final class OrderIntakeWorkbook {
    static final int PART = 8*1024*1024, MAX = 8*PART;
    private Path staging;

    synchronized long store(Path target,long actor,String digest,String sheet,int part,int parts,MultipartFile file) {
        if(parts<1 || parts>8 || part<1 || part>parts || file==null || file.isEmpty() || file.getSize()>PART ||
                (part!=parts && file.getSize()!=PART)) throw OrderFields.bad("工作簿分片无效，每片最多 8MB，整份最多 64MB");
        try {
            if(staging==null) {
                staging=Files.createTempDirectory("forgeflow-intake-");
                staging.toFile().deleteOnExit();
            }
            Path draft=staging.resolve(actor+".part");
            if(part==1) Files.deleteIfExists(draft);
            if(part>1 && (!Files.isRegularFile(draft,LinkOption.NOFOLLOW_LINKS) || Files.size(draft)!=(long)(part-1)*PART))
                throw new ServiceException("工作簿分片不完整，请从第一片重试",409);
            if(part==1) draft.toFile().deleteOnExit();
            try(OutputStream out=Files.newOutputStream(draft,StandardOpenOption.CREATE,StandardOpenOption.APPEND,LinkOption.NOFOLLOW_LINKS);
                InputStream in=file.getInputStream()) {
                byte[] buf=new byte[32768];
                int size=0,n;
                while((n=in.read(buf))!=-1) {
                    size+=n;
                    if(size>PART) throw OrderFields.bad("工作簿分片超限");
                    out.write(buf,0,n);
                }
                if(size!=file.getSize()) throw OrderFields.bad("工作簿分片大小不符");
            }
            if(part!=parts) return 0L;
            try {
                if(!digest.equals(sha256(draft))) throw OrderFields.bad("工作簿摘要不一致，请重新上传完整原件");
                validate(draft,sheet);
                long size=Files.size(draft);
                if(!Files.exists(target,LinkOption.NOFOLLOW_LINKS)) {
                    try { linkOnce(draft,target); }
                    catch(IOException otherVolume) { copyAndPublish(draft,target,digest); }
                }
                if(!Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS) || Files.size(target)!=size || !digest.equals(sha256(target)))
                    throw new ServiceException("工作簿留存校验失败，请联系管理员核对原件",503);
                return size;
            } finally { Files.deleteIfExists(draft); }
        } catch(IOException|UnsupportedOperationException ex) {
            throw new ServiceException("原件未保存，请检查私有目录可写且支持硬链接后重新上传",503);
        }
    }

    // Atomic creation without replacement. The caller checks the winner's bytes even on a retry.
    private static void linkOnce(Path complete,Path target) throws IOException {
        try { Files.createLink(target,complete); }
        catch(FileAlreadyExistsException retry) { /* A concurrent publisher won. */ }
    }

    // A JVM temp directory can be on another volume. Stage only the validated file beside
    // the destination in a private, random directory. Never stream into the final name.
    static void copyAndPublish(Path draft,Path target,String digest) throws IOException {
        Path area=Files.createTempDirectory(target.getParent(),".publish-");
        Path complete=area.resolve("workbook");
        try {
            Files.copy(draft,complete);
            if(!digest.equals(sha256(complete))) throw new IOException("incomplete workbook copy");
            linkOnce(complete,target);
        } finally {
            Files.deleteIfExists(complete);
            Files.deleteIfExists(area);
        }
    }

    static InputStream verifiedOriginal(Path path,long expectedSize,String digest) throws IOException {
        if(expectedSize<1 || expectedSize>MAX || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
            throw new IOException("invalid workbook");
        SeekableByteChannel file=Files.newByteChannel(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
        boolean verified=false;
        try {
            InputStream in=Channels.newInputStream(file);
            if(file.size()!=expectedSize || !digest.equals(sha256(in))) throw new IOException("workbook identity changed");
            file.position(0);
            verified=true;
            return in;
        } finally { if(!verified) file.close(); }
    }

    private static String sha256(Path path) throws IOException {
        try(InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) { return sha256(in); }
    }

    private static String sha256(InputStream in) throws IOException {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] buf=new byte[32768];
            int count;
            while((count=in.read(buf))!=-1) digest.update(buf,0,count);
            StringBuilder hex=new StringBuilder();
            for(byte b:digest.digest()) hex.append(String.format("%02x",b&255));
            return hex.toString();
        } catch(NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }

    static void validate(Path path,String sheet) {
        Set<String> names=new HashSet<>();
        boolean worksheet=false,book=false,types=false;
        try(ZipFile archive=new ZipFile(path.toFile())) {
            if(archive.size()>10000) throw invalid();
            Enumeration<? extends ZipEntry> entries=archive.entries();
            long expanded=0;
            byte[] buffer=new byte[32768];
            while(entries.hasMoreElements()) {
                ZipEntry entry=entries.nextElement();
                String name=entry.getName();
                if(!names.add(name) || name.startsWith("/") || name.contains("../") || name.contains("\\") ||
                        name.toLowerCase(Locale.ROOT).endsWith(".bin") || name.startsWith("xl/externalLinks/")) throw invalid();
                if(name.matches("xl/worksheets/sheet[0-9]+\\.xml")) worksheet=true;
                boolean xml=name.equals("xl/workbook.xml") || name.equals("[Content_Types].xml") || name.endsWith(".rels");
                ByteArrayOutputStream body=xml?new ByteArrayOutputStream():null;
                try(InputStream in=archive.getInputStream(entry)) {
                    int n;
                    while((n=in.read(buffer))!=-1) {
                        expanded+=n;
                        if(expanded>2L*MAX || (xml && body.size()+n>PART)) throw invalid();
                        if(xml) body.write(buffer,0,n);
                    }
                }
                if(xml) {
                    boolean found=inspectXml(body.toByteArray(),name,sheet);
                    if(name.equals("xl/workbook.xml")) book=found;
                    if(name.equals("[Content_Types].xml")) types=found;
                }
            }
            if(!book || !types || !worksheet) throw invalid();
        } catch(IOException|XMLStreamException|IllegalArgumentException ex) { throw invalid(); }
    }

    private static boolean inspectXml(byte[] content,String name,String sheet) throws XMLStreamException {
        XMLInputFactory factory=XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
        XMLStreamReader reader=factory.createXMLStreamReader(new ByteArrayInputStream(content));
        boolean found=false;
        try {
            while(reader.hasNext()) {
                int event=reader.next();
                if(event==XMLStreamConstants.DTD || event==XMLStreamConstants.ENTITY_REFERENCE) throw invalid();
                if(event!=XMLStreamConstants.START_ELEMENT) continue;
                String tag=reader.getLocalName();
                if("External".equalsIgnoreCase(reader.getAttributeValue(null,"TargetMode"))) throw invalid();
                if(name.equals("xl/workbook.xml") && "sheet".equals(tag) && sheet.equals(reader.getAttributeValue(null,"name"))) found=true;
                if(name.equals("[Content_Types].xml") && "Override".equals(tag) && "/xl/workbook.xml".equals(reader.getAttributeValue(null,"PartName")) &&
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml".equals(reader.getAttributeValue(null,"ContentType"))) found=true;
            }
            return found;
        } finally {reader.close();}
    }

    private static ServiceException invalid() {return new ServiceException("请使用含指定工作表、无宏及外部链接的有效 XLSX 原件",415);}
}
