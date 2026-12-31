package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.concurrent.Semaphore;

/** Dimensions and EXIF orientation agree with browser imageOrientation=from-image. */
public final class ImageCanonicalizer {
    private static final Semaphore DECODERS=new Semaphore(1);
    private ImageCanonicalizer(){}
    public static final class ImageData {
        public final byte[] bytes;
        public final int width,height,originalOrientation;
        ImageData(byte[] bytes,int width,int height,int orientation){this.bytes=bytes;this.width=width;this.height=height;this.originalOrientation=orientation;}
    }
    public static ImageData canonicalize(byte[] input) {
        if(input==null||input.length==0||input.length>10L*1024*1024)throw new ServiceException("请选择10MB以内的PNG/JPEG原图",400);
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);
            if(!readers.hasNext())throw new ServiceException("图片无法解码，请换用有效PNG/JPEG",400);
            ImageReader reader=readers.next();
            try{
                reader.setInput(stream,true,true);String format=reader.getFormatName().toLowerCase(Locale.ROOT);
                if(!Arrays.asList("jpeg","jpg","png").contains(format))throw new ServiceException("仅支持PNG/JPEG",400);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<=0||height<=0||(long)width*height>40000000L)throw new ServiceException("原图不得超过4000万像素",400);
                int orientation=orientation(input);
                if(orientation==1)return new ImageData(input,width,height,1);
                DECODERS.acquire();
                try{
                    BufferedImage original=reader.read(0);
                    int w=orientation>=5?height:width,h=orientation>=5?width:height;
                    BufferedImage rotated=new BufferedImage(w,h,BufferedImage.TYPE_3BYTE_BGR);
                    Graphics2D graphics=rotated.createGraphics();try{graphics.drawImage(original,orientationTransform(orientation,width,height),null);}finally{graphics.dispose();original.flush();}
                    ByteArrayOutputStream output=new ByteArrayOutputStream();ImageWriter writer=ImageIO.getImageWritersByFormatName("jpeg").next();
                    try(ImageOutputStream encoded=ImageIO.createImageOutputStream(output)){
                        writer.setOutput(encoded);ImageWriteParam options=writer.getDefaultWriteParam();options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);options.setCompressionQuality(.95F);writer.write(null,new IIOImage(rotated,null,null),options);
                    }finally{writer.dispose();rotated.flush();}
                    return new ImageData(output.toByteArray(),w,h,orientation);
                }finally{DECODERS.release();}
            }finally{reader.dispose();}
        }catch(InterruptedException ex){Thread.currentThread().interrupt();throw new ServiceException("图片处理已中断，请保留原文件重试",503);}
        catch(IOException ex){throw new ServiceException("图片读取失败，请保留原文件并人工处理",400);}
    }
    static AffineTransform orientationTransform(int orientation, int width, int height) {
        switch (orientation) {
            case 2: return new AffineTransform(-1,0,0,1,width,0);
            case 3: return new AffineTransform(-1,0,0,-1,width,height);
            case 4: return new AffineTransform(1,0,0,-1,0,height);
            case 5: return new AffineTransform(0,1,1,0,0,0);
            case 6: return new AffineTransform(0,1,-1,0,height,0);
            case 7: return new AffineTransform(0,-1,-1,0,height,width);
            case 8: return new AffineTransform(0,-1,1,0,0,width);
            default: return new AffineTransform();
        }
    }

    static int orientation(byte[] bytes){
        if(bytes.length<4||(bytes[0]&255)!=255||(bytes[1]&255)!=216)return 1;
        int p=2;
        while(p+4<bytes.length){
            if((bytes[p]&255)!=255)break;
            int marker=bytes[p+1]&255;p+=2;
            if(marker==0xda||marker==0xd9)break;
            int length=((bytes[p]&255)<<8)|(bytes[p+1]&255);
            if(length<2||p+length>bytes.length)break;
            if(marker==0xe1&&length>=16&&bytes[p+2]=='E'&&bytes[p+3]=='x'&&bytes[p+4]=='i'&&bytes[p+5]=='f'){
                int start=p+8,end=p+length;boolean little=bytes[start]=='I'&&bytes[start+1]=='I';
                if(!little&&!(bytes[start]=='M'&&bytes[start+1]=='M'))return 1;
                long offset=number(bytes,start+4,4,little);long directory=start+offset;
                if(directory<start||directory+2>end)return 1;
                int count=(int)number(bytes,(int)directory,2,little);
                if(count>4096||directory+2L+12L*count>end)return 1;
                for(int i=0;i<count;i++){
                    int entry=(int)directory+2+12*i;
                    if(number(bytes,entry,2,little)==274&&number(bytes,entry+2,2,little)==3&&number(bytes,entry+4,4,little)==1){
                        int value=(int)number(bytes,entry+8,2,little);return value>=1&&value<=8?value:1;
                    }
                }
            }
            p+=length;
        }
        return 1;
    }
    private static long number(byte[] bytes,int start,int count,boolean little){
        if(start<0||start+count>bytes.length)return -1;
        long value=0;for(int i=0;i<count;i++)value=(value<<8)|(bytes[start+(little?count-1-i:i)]&255);return value;
    }
}
