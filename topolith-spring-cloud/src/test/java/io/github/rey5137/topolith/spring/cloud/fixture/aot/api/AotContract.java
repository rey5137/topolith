package io.github.rey5137.topolith.spring.cloud.fixture.aot.api;

import io.github.rey5137.topolith.contract.Idempotent;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange
public interface AotContract {
    @Idempotent
    @GetExchange("/ping")
    String ping();
}
