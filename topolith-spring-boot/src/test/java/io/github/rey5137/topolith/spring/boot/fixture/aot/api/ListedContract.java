package io.github.rey5137.topolith.spring.boot.fixture.aot.api;

import org.springframework.web.service.annotation.GetExchange;

public interface ListedContract {
    @GetExchange("/listed")
    String read();
}
