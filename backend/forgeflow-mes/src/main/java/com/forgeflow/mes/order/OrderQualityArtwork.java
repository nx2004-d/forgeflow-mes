package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.io.IOException;
import java.nio.file.Files;
import org.springframework.stereotype.Service;

/** The quality endpoint has verified this actor's live inspection ticket and current artwork binding. */
@Service
public final class OrderQualityArtwork {
    private final OrderArtworkService artwork;
    public OrderQualityArtwork(OrderArtworkService artwork) {this.artwork=artwork;}

    public byte[] read(long order,long id,String expected) {
        OrderArtworkService.Content content=artwork.queueArtwork(order,id,true);
        try {
            byte[] bytes=Files.readAllBytes(content.path);
            if(!OrderFields.sha(bytes).equals(expected))throw new ServiceException("图稿原件与核定摘要不符，请联系开单员",409);
            return bytes;
        } catch(IOException e){throw new ServiceException("图稿原件暂不可读，请核对后重试",503);}
    }
}
