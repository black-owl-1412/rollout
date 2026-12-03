package dev.rollout.server.web;

import com.fasterxml.jackson.databind.JsonMappingException;
import dev.rollout.server.ApiException;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Errors as RFC 9457 problem details, with messages written for the person who sent the request. */
@RestControllerAdvice
class Errors {

    @ExceptionHandler(ApiException.class)
    ProblemDetail api(ApiException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
        if (!e.problems().isEmpty()) p.setProperty("problems", e.problems());
        return p;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException e) {
        String detail = "the body is not valid JSON";
        if (e.getMostSpecificCause() instanceof IllegalArgumentException invalid) {
            detail = invalid.getMessage(); // a record's own check, e.g. a rollout plan whose stages do not increase
        } else if (e.getCause() instanceof JsonMappingException mapping
                && !mapping.getPath().isEmpty()) {
            detail = "invalid value at " + path(mapping);
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    }

    private static String path(JsonMappingException e) {
        return e.getPath().stream()
                .map(r -> r.getFieldName() != null ? "." + r.getFieldName() : "[" + r.getIndex() + "]")
                .collect(Collectors.joining())
                .replaceFirst("^\\.", "");
    }
}
