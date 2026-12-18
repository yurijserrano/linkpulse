package br.com.yuriserrano.linkpulse.analytics.api;

import java.net.URI;

import br.com.yuriserrano.linkpulse.analytics.domain.InvalidShortCodeException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class AnalyticsErrorHandler {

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
