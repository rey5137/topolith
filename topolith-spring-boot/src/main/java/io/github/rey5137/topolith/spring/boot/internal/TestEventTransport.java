package io.github.rey5137.topolith.spring.boot.internal;

import io.github.rey5137.topolith.core.Incubating;
import io.github.rey5137.topolith.spring.boot.EventTransport;

/** The test transport's startup guard, shared only with spring-test (D-183). */
@Incubating
public interface TestEventTransport extends EventTransport {
    boolean inTestContext();
}
