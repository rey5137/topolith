package io.github.rey5137.topolith.spring.cloud.gateway;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.TimeoutException;

import io.github.rey5137.topolith.spring.boot.internal.Outcomes;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * The outermost layer of every gateway route (D-152): a target's transport failure reaches the route's filters as the
 * exception, so SCG's {@code Retry} and {@code CircuitBreaker} see it, and only then becomes the client's answer: 504
 * after a connect or read timeout, 502 after any other transport failure, 503 when no service instance is available.
 */
final class TargetFailures implements HandlerFilterFunction<ServerResponse, ServerResponse> {
    static final TargetFailures INSTANCE = new TargetFailures();

    private TargetFailures() {
    }

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next) throws Exception {
        try {
            return next.handle(request);
        } catch (ResourceAccessException e) {
            return ServerResponse.status(timeout(e) ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY).build();
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().startsWith(Outcomes.NO_INSTANCES)) {
                return ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            throw e;
        }
    }

    private static boolean timeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException
                    || cause instanceof TimeoutException) {
                return true;
            }
        }
        return false;
    }
}
