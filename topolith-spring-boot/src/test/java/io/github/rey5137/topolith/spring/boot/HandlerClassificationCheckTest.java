package io.github.rey5137.topolith.spring.boot;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.WebAsyncTask;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** M9.7: the asynchronous return types TL0062 rejects on an internal gateway route (D-157). */
class HandlerClassificationCheckTest {
    @SuppressWarnings("unused")
    static class Handlers {
        DeferredResult<String> deferred() { return null; }
        Callable<String> callable() { return null; }
        CompletionStage<String> stage() { return null; }
        CompletableFuture<String> future() { return null; }
        WebAsyncTask<String> task() { return null; }
        ResponseBodyEmitter emitter() { return null; }
        SseEmitter sse() { return null; }
        StreamingResponseBody streaming() { return null; }
        ResponseEntity<DeferredResult<String>> entityDeferred() { return null; }
        ResponseEntity<StreamingResponseBody> entityStreaming() { return null; }
        String plain() { return null; }
        ResponseEntity<String> entity() { return null; }
        ResponseEntity<?> wildcard() { return null; }
        void nothing() { }
        Object object() { return null; }
    }

    /** A Kotlin class as the compiler emits it: {@code suspend fun get(): String} erases to this signature. */
    @kotlin.Metadata
    static class SuspendingHandlers {
        @SuppressWarnings("unused")
        Object get(kotlin.coroutines.Continuation<? super String> continuation) {
            return null;
        }
    }

    /** Review round 1, finding 5: Spring MVC runs a suspend handler asynchronously. */
    @Test
    void ac_aud_27_a_kotlin_suspend_handler_is_asynchronous() throws Exception {
        Method method = SuspendingHandlers.class.getDeclaredMethod("get", kotlin.coroutines.Continuation.class);
        assertEquals("a Kotlin suspend result", HandlerClassificationCheck.asyncReturn(method,
                getClass().getClassLoader()));
    }

    @Test
    void ac_aud_27_async_returns_are_recognised_alone_and_in_a_response_entity() throws Exception {
        ClassLoader loader = getClass().getClassLoader();
        for (String name : List.of("deferred", "callable", "stage", "future", "task", "emitter", "sse", "streaming",
                "entityDeferred", "entityStreaming")) {
            Method method = Handlers.class.getDeclaredMethod(name);
            String expected = method.getReturnType() == ResponseEntity.class
                    ? (name.equals("entityDeferred") ? DeferredResult.class : StreamingResponseBody.class).getName()
                    : method.getReturnType().getName();
            assertEquals(expected, HandlerClassificationCheck.asyncReturn(method, loader), name);
        }
        for (String name : List.of("plain", "entity", "wildcard", "nothing", "object")) {
            assertNull(HandlerClassificationCheck.asyncReturn(Handlers.class.getDeclaredMethod(name), loader), name);
        }
    }
}
