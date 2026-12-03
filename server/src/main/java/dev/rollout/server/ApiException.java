package dev.rollout.server;

import java.util.List;
import org.springframework.http.HttpStatus;

/** An error the API reports to the caller as-is: the message and problems are meant to be read by people. */
public final class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final List<String> problems;

    private ApiException(HttpStatus status, String message, List<String> problems) {
        super(message);
        this.status = status;
        this.problems = List.copyOf(problems);
    }

    public static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, message, List.of());
    }

    /** The change cannot be applied to the current state: a stale version, or something still depends on it. */
    public static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, message, List.of());
    }

    public static ApiException invalid(List<String> problems) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid", problems);
    }

    public static ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, message, List.of());
    }

    public HttpStatus status() {
        return status;
    }

    public List<String> problems() {
        return problems;
    }
}
