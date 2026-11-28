package io.github.rey5137.topolith.spring.boot.audiencefixture.serving.api;

import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange
public interface ServingContract {
    @GetExchange("/contract")
    String contract();
}
