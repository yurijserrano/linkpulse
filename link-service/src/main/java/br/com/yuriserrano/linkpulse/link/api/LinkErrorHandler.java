package br.com.yuriserrano.linkpulse.link.api;

import java.net.URI;

import br.com.yuriserrano.linkpulse.link.domain.InvalidDestinationException;
import br.com.yuriserrano.linkpulse.link.service.CodeAllocationException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(-1) // Apply the LinkPulse contract before the default MVC advice.
class LinkErrorHandler {

    private final HttpServletRequest request;

    LinkErrorHandler(HttpServletRequest request) {
        this.request = request;
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ProblemDetail invalidPayload() {
        return problem(HttpStatus.BAD_REQUEST,
                "Provide a JSON object with a non-blank url field.");
    }

    @ExceptionHandler(LinkNotFoundException.class)
    ProblemDetail unknownCode() {
        return problem(HttpStatus.NOT_FOUND, "Short link not found.");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> methodNotAllowed(HttpRequestMethodNotSupportedException failure) {
        return ResponseEntity.status(failure.getStatusCode()).headers(failure.getHeaders())
                .body(problem(HttpStatus.METHOD_NOT_ALLOWED, "Method not supported for this resource."));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ProblemDetail> notAcceptable(HttpMediaTypeNotAcceptableException failure) {
        return ResponseEntity.status(failure.getStatusCode()).headers(failure.getHeaders())
                .body(problem(HttpStatus.NOT_ACCEPTABLE, "No acceptable response format."));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> unsupportedMediaType(HttpMediaTypeNotSupportedException failure) {
        return ResponseEntity.status(failure.getStatusCode()).headers(failure.getHeaders())
                .body(problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Provide a JSON request body."));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ProblemDetail persistenceFailure() {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Unable to process the link.");
    }

    @ExceptionHandler(InvalidDestinationException.class)
    ProblemDetail invalidDestination() {
        return problem(HttpStatus.BAD_REQUEST, "Provide a valid HTTP or HTTPS destination.");
    }

    @ExceptionHandler(CodeAllocationException.class)
    ProblemDetail allocationFailed() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE,
                "Could not allocate a short code. Try again later.");
    }

    private ProblemDetail problem(HttpStatus status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("about:blank"));
        problem.setTitle(status.getReasonPhrase());
        problem.setInstance(URI.create(request.getRequestURI()));
        return problem;
    }
}
