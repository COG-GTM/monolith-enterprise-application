package com.mycompany.entapp.snowman.services.commons;

import java.util.Collections;
import java.util.IdentityHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
class ServiceProblemDetails extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ServiceProblemDetails.class);

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpectedException(Exception exception) {
        var visited = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = exception; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof ErrorResponse error) {
                var status = error.getStatusCode();
                return new ResponseEntity<>(ProblemDetail.forStatus(status), error.getHeaders(), status);
            }
            ResponseStatus responseStatus = AnnotatedElementUtils.findMergedAnnotation(
                    cause.getClass(), ResponseStatus.class);
            if (responseStatus != null) {
                return ResponseEntity.status(responseStatus.code()).body(ProblemDetail.forStatus(responseStatus.code()));
            }
        }

        LOG.error("Unhandled request failure ({})", exception.getClass().getName());
        return ResponseEntity.internalServerError()
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred."));
    }
}
