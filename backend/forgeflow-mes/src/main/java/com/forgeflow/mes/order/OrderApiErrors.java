package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** New API uses actual HTTP statuses, without changing legacy clients' code/msg/data contracts. */
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@RestControllerAdvice(assignableTypes={RouteLotController.class,OrderManagementController.class,OrderExecutionController.class,ShippingController.class,
    com.forgeflow.mes.order.execution.SampleController.class,com.forgeflow.mes.order.routing.RouteController.class})
public class OrderApiErrors {
    @ExceptionHandler(ServiceException.class) public ResponseEntity<AjaxResult> service(ServiceException e){int code=e.getCode()==null?400:e.getCode();if(code<400||code>599)code=400;return error(code,e.getMessage());}
    @ExceptionHandler(AccessDeniedException.class) public ResponseEntity<AjaxResult> denied(){return error(403,"没有此操作权限");}
    @ExceptionHandler(MaxUploadSizeExceededException.class) public ResponseEntity<AjaxResult> large(){return error(413,"单张图稿不能超过10MB");}
    @ExceptionHandler({HttpMessageNotReadableException.class,MissingServletRequestParameterException.class,MissingServletRequestPartException.class,MethodArgumentTypeMismatchException.class,ClassCastException.class}) public ResponseEntity<AjaxResult> input(){return error(400,"请求字段格式无效");}
    @ExceptionHandler(Exception.class) public ResponseEntity<AjaxResult> failure(Exception e){org.slf4j.LoggerFactory.getLogger(OrderApiErrors.class).error("Order API failed: {}",e.getClass().getSimpleName());return error(500,"服务未完成请求，请保留原操作编号并重试");}
    private ResponseEntity<AjaxResult> error(int code,String message){return ResponseEntity.status(code).body(AjaxResult.error(code,message));}
}
