package com.forgeflow.mes.order.batch;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.AccessDeniedException;

@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@RestControllerAdvice(assignableTypes=BatchProgressController.class)
public class BatchProgressErrors {
    @ExceptionHandler(ServiceException.class) public ResponseEntity<AjaxResult> service(ServiceException e){int code=e.getCode()==null?400:e.getCode();if(code<400||code>599)code=400;return ResponseEntity.status(code).body(AjaxResult.error(code,e.getMessage()));}
    @ExceptionHandler(AccessDeniedException.class) public ResponseEntity<AjaxResult> denied(){return ResponseEntity.status(403).body(AjaxResult.error(403,"没有此操作权限"));}
    @ExceptionHandler(Exception.class) public ResponseEntity<AjaxResult> failure(Exception e){org.slf4j.LoggerFactory.getLogger(BatchProgressErrors.class).warn("Batch progress request failed: {}",e.getClass().getSimpleName());return ResponseEntity.status(500).body(AjaxResult.error(500,"请求结果尚未确认，请保留原请求编号并查询回执"));}
}
