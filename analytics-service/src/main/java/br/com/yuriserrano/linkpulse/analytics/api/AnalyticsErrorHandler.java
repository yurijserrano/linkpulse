package br.com.yuriserrano.linkpulse.analytics.api;

import java.net.URI;

import br.com.yuriserrano.linkpulse.analytics.domain.InvalidShortCodeException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(-1) // Apply the LinkPulse contract before the default MVC advice.
class AnalyticsErrorHandler {

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> methodNotAllowed(HttpRequestMethodNotSupportedException failure,
                                                  HttpServletRequest request) {
        return ResponseEntity.status(failure.getStatusCode()).headers(failure.getHeaders())
                .body(problem(request, HttpStatus.METHOD_NOT_ALLOWED, "Method not supported for this resource."));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ProblemDetail> notAcceptable(HttpMediaTypeNotAcceptableException failure,
                                               HttpServletRequest request) {
        return ResponseEntity.status(failure.getStatusCode()).headers(failure.getHeaders())
                .body(problem(request, HttpStatus.NOT_ACCEPTABLE, "No acceptable response format."));
    }

    @ExceptionHandler(InvalidShortCodeException.class)
    ProblemDetail invalidCode(HttpServletRequest request) {
        return problem(request, HttpStatus.BAD_REQUEST, "Use exactly eight ASCII letters or digits.");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ProblemDetail persistenceFailure(HttpServletRequest request) {
        return problem(request, HttpStatus.INTERNAL_SERVER_ERROR, "Unable to retrieve analytics.");
    }

    private ProblemDetail problem(HttpServletRequest request, HttpStatus status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("about:blank"));
        problem.setTitle(status.getReasonPhrase());
        problem.setInstance(URI.create(request.getRequestURI()));
        return problem;
    }
}
