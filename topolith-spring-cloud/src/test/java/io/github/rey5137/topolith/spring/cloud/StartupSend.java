package io.github.rey5137.topolith.spring.cloud;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.assertj.core.api.Assertions.assertThat;

final class StartupSend {
    private volatile Thread sender;
    final CompletableFuture<Void> result = new CompletableFuture<>();

    void entering() { sender = Thread.currentThread(); }

    void observe(CompletionStage<?> stage) {
        stage.whenComplete((ignored, failure) -> {
            if (failure == null) { result.complete(null); }
            else { result.completeExceptionally(failure); }
        });
    }

    void holdRefresh() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!result.isDone() && !waitingForStartup() && System.nanoTime() < deadline) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
        }
        assertThat(result.isDone() || waitingForStartup()).as("send completed or reached startup wait").isTrue();
        if (result.isCompletedExceptionally()) { result.join(); }
    }

    private boolean waitingForStartup() {
        var worker = sender;
        return worker != null && worker.getState() == Thread.State.TIMED_WAITING
                && Arrays.stream(worker.getStackTrace()).anyMatch(frame -> frame.getMethodName().equals("awaitRunning")
                        && frame.getClassName().equals(
                                TopolithStreamAutoConfiguration.StreamTransport.class.getName()));
    }
}
