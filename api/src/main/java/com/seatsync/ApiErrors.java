package com.seatsync;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;

class ApiException extends RuntimeException {
    final int status; final String code;
    ApiException(int status,String code,String message) { super(message); this.status=status; this.code=code; }
}
@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(ApiException.class) ResponseEntity<Map<String,Object>> api(ApiException e) { return response(e.status,e.code,e.getMessage()); }
    @ExceptionHandler({MethodArgumentTypeMismatchException.class,HttpMessageNotReadableException.class,MethodArgumentNotValidException.class,org.springframework.web.bind.MissingRequestHeaderException.class})
    ResponseEntity<Map<String,Object>> badRequest(Exception e) { return response(400,"INVALID_REQUEST","The request is invalid or incomplete."); }
    @ExceptionHandler(Exception.class) ResponseEntity<Map<String,Object>> unexpected(Exception e) {
        org.slf4j.LoggerFactory.getLogger(ApiErrors.class).error("Unexpected API error",e);
        return response(500,"INTERNAL_ERROR","The request could not be completed.");
    }
    private ResponseEntity<Map<String,Object>> response(int status,String code,String message) { return ResponseEntity.status(status).body(Map.of("code",code,"message",message,"requestId",UUID.randomUUID().toString())); }
}
