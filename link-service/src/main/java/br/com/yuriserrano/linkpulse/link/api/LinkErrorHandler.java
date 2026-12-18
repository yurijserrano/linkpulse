package br.com.yuriserrano.linkpulse.link.api;

import br.com.yuriserrano.linkpulse.link.domain.InvalidDestinationException;
import br.com.yuriserrano.linkpulse.link.service.CodeAllocationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class LinkErrorHandler {

    @ExceptionHandler(InvalidDestinationException.class)
    ProblemDetail invalidDestination() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Provide a valid HTTP or HTTPS destination.");
    }

    @ExceptionHandler(CodeAllocationException.class)
    ProblemDetail allocationFailed() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Could not allocate a short code. Try again later.");
    }
}
