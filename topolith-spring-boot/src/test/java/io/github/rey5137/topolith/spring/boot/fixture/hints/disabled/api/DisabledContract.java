package io.github.rey5137.topolith.spring.boot.fixture.hints.disabled.api;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.PostExchange;

public interface DisabledContract {
    @PostExchange("/disabled")
    Reply exchange(@RequestBody Request request) throws Failure;

    record Request(String value) { }

    record Reply(String value) { }

    class Failure extends Exception {
        public Failure(String message) {
            super(message);
        }
    }
}
