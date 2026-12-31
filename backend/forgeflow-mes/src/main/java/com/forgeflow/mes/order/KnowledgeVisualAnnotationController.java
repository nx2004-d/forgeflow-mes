package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/mes/visual-annotations")
@PreAuthorize("isAuthenticated()")
public class KnowledgeVisualAnnotationController {
    private final KnowledgeVisualAnnotationService service;
    public KnowledgeVisualAnnotationController(KnowledgeVisualAnnotationService service){this.service=service;}
    @GetMapping public AjaxResult find(@RequestParam String sourceSha256,@RequestParam(defaultValue="") String serialNos){
        List<Long> serials=new ArrayList<>();
        if(!serialNos.trim().isEmpty())for(String value:serialNos.split(",",-1)){
            try {if(!value.trim().matches("[0-9]{1,18}"))throw new NumberFormatException();serials.add(Long.parseLong(value.trim()));}
            catch(NumberFormatException invalid){throw new ServiceException("流水号须为逗号分隔的正整数",400);}
        }
        return AjaxResult.success(service.findConfirmed(sourceSha256,serials));
    }
}
