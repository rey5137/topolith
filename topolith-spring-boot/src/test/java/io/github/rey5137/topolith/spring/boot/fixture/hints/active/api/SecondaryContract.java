package io.github.rey5137.topolith.spring.boot.fixture.hints.active.api;

import org.springframework.web.service.annotation.GetExchange;

public interface SecondaryContract {
    @GetExchange("/status")
    String status();
}
