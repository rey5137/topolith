package io.github.rey5137.topolith.spring.cloud.gateway.fixture.stock;

import io.github.rey5137.topolith.contract.Audience;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

/** The stock module's asynchronous audience handler, served at {@code /mobile/stock/later}. */
@RestController
@Audience("mobile")
public class StockController {
    @GetMapping("/later")
    public DeferredResult<String> later() {
        DeferredResult<String> result = new DeferredResult<>();
        result.setResult("later");
        return result;
    }
}
