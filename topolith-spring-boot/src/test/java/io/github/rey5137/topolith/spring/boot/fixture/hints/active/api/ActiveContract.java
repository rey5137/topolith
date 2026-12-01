package io.github.rey5137.topolith.spring.boot.fixture.hints.active.api;

import java.util.List;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.PostExchange;

public interface ActiveContract extends GenericContract<ActiveContract.Inherited> {
    @PostExchange("/exchange")
    List<Reply> exchange(@RequestBody List<Request> requests) throws MessageFailure, NoArgFailure;

    record Request(String value) { }

    record Reply(String value) { }

    record Inherited(String value) { }

    class MessageFailure extends Exception {
        private String reason;

        public MessageFailure(String message) {
            super(message);
        }

        public String getReason() {
            return reason;
        }

        public void setReason(String reason) {
            this.reason = reason;
        }
    }

    class NoArgFailure extends Exception {
        public NoArgFailure() { }
    }

    class ImplicitFailure extends RuntimeException {
        public ImplicitFailure(String message) {
            super(message);
        }
    }
}

interface GenericContract<T> {
    @GetExchange("/inherited")
    T inherited();
}
